package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapConfig;
import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.BootstrapListener;
import fr.traqueur.bootstrap.api.Credentials;
import fr.traqueur.bootstrap.api.LockedArtifact;
import fr.traqueur.bootstrap.api.Repository;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Downloads locked artifacts with {@link HttpClient}, the JDK HTTP client.
 *
 * <p>The lock already holds the full transitive closure computed by Gradle at build time, with a
 * SHA-256 per file: there is no dependency graph to resolve here, only exact files to fetch. For each
 * artifact, the repositories of the lock are tried in order (each one replaced by its mirror when one
 * is configured) until one serves the file.</p>
 *
 * <ul>
 *   <li>the file is streamed to a temporary file next to its destination while its SHA-256 is
 *       computed, and only moved into the cache, atomically, when the hash matches: a corrupted or
 *       truncated download never reaches the cache, and several processes can share a cache without
 *       any lock (they write different temporary files and the content of the destination is the same
 *       for all);</li>
 *   <li>{@code 404}/{@code 410}: next repository; {@code 408}, {@code 429}, {@code 5xx} and I/O errors:
 *       retried with an exponential back-off and jitter, honouring {@code Retry-After}, then next
 *       repository; {@code 401}/{@code 403}: next repository;</li>
 *   <li>redirects are followed by hand: only to {@code https}, and the {@code Authorization} header is
 *       dropped when the redirect leaves the origin of the repository (pre-signed storage URLs);</li>
 *   <li>credentials are sent with HTTP Basic authentication, the scheme of every Maven repository
 *       manager (Nexus, Artifactory, Reposilite, GitHub Packages, GitLab...).</li>
 * </ul>
 */
final class Downloader implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger("fr.traqueur.bootstrap");

    /** Maximum number of parallel downloads. */
    static final int PARALLELISM = 8;
    private static final int ATTEMPTS = 5;
    private static final int MAX_REDIRECTS = 5;
    private static final Duration BACKOFF = Duration.ofSeconds(1);
    private static final Duration MAX_DELAY = Duration.ofSeconds(30);
    private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);
    private static final String USER_AGENT = "Bootstrap/" + Objects.requireNonNullElse(
            Downloader.class.getPackage().getImplementationVersion(), "dev") + " (Java " + Runtime.version().feature() + ")";

    private final BootstrapConfig config;
    private final List<Repository> repositories;
    private final BootstrapListener listener;
    private final HttpClient client;
    private final Duration backoff;

    /**
     * @param config       the configuration (timeouts, mirrors, credentials, proxy, cache)
     * @param repositories the repositories of the lock, in priority order
     * @param listener     progress listener
     */
    Downloader(BootstrapConfig config, List<Repository> repositories, BootstrapListener listener) {
        this(config, repositories, listener, defaultClient(config), BACKOFF);
    }

    Downloader(BootstrapConfig config, List<Repository> repositories, BootstrapListener listener,
               HttpClient client, Duration backoff) {
        this.config = config;
        this.repositories = List.copyOf(repositories);
        this.listener = listener;
        this.client = client;
        this.backoff = backoff;
    }

    private static HttpClient defaultClient(BootstrapConfig config) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(config.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER);
        // Without an explicit selector, the client uses the JVM one (https.proxyHost, http.nonProxyHosts...).
        config.proxySelector().ifPresent(builder::proxy);
        return builder.build();
    }

    /**
     * Downloads every artifact into the local repository of the cache.
     *
     * @param artifacts the artifacts to download
     * @return the verified file of every artifact, in the same order
     * @throws BootstrapException.Integrity  if a repository serves a file with a wrong SHA-256
     * @throws BootstrapException.Resolution if some artifacts cannot be downloaded
     */
    Map<LockedArtifact, Path> fetch(List<LockedArtifact> artifacts) {
        Throttle throttle = new Throttle(PARALLELISM, backoff);
        Map<LockedArtifact, Future<Path>> futures = new LinkedHashMap<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (LockedArtifact artifact : artifacts) {
                futures.put(artifact, executor.submit(() -> fetch(artifact, throttle)));
            }
        }

        Map<LockedArtifact, Path> files = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        List<String> reasons = new ArrayList<>();
        BootstrapException.Integrity integrity = null;
        for (Map.Entry<LockedArtifact, Future<Path>> entry : futures.entrySet()) {
            try {
                files.put(entry.getKey(), entry.getValue().get());
            } catch (ExecutionException e) {
                switch (e.getCause()) {
                    case BootstrapException.Integrity error -> integrity = integrity == null ? error : integrity;
                    case NotDownloaded error -> {
                        missing.add(entry.getKey().coordinates());
                        reasons.add(error.getMessage());
                    }
                    case InterruptedException error -> {
                        Thread.currentThread().interrupt();
                        missing.add(entry.getKey().coordinates());
                        reasons.add("interrupted");
                    }
                    case Throwable error -> {
                        missing.add(entry.getKey().coordinates());
                        reasons.add(entry.getKey().coordinates() + ": " + error);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BootstrapException.Resolution(List.of(), "Interrupted while downloading dependencies");
            }
        }
        if (integrity != null) {
            throw integrity;
        }
        if (!missing.isEmpty()) {
            throw new BootstrapException.Resolution(missing, "Cannot download " + missing.size() + " of "
                    + artifacts.size() + " dependencies:\n  " + String.join("\n  ", reasons));
        }
        return files;
    }

    private Path fetch(LockedArtifact artifact, Throttle throttle) throws IOException, InterruptedException, NotDownloaded {
        Path target = config.repositoryDir().resolve(artifact.repositoryPath()).normalize();
        if (!target.startsWith(config.repositoryDir())) {
            throw new BootstrapException.Setup("Invalid artifact path " + artifact.repositoryPath());
        }
        Files.createDirectories(target.getParent());
        List<String> failures = new ArrayList<>();
        for (Repository repository : repositories) {
            URI base = directory(config.mirrors().getOrDefault(repository.id(),
                    config.mirrors().getOrDefault("*", repository.url())));
            URI url = base.resolve(artifact.repositoryPath());
            Credentials credentials = config.credentials().get(repository.id());
            for (int attempt = 1; ; attempt++) {
                throttle.acquire();
                Outcome outcome = null;
                try {
                    outcome = download(url, credentials, target, artifact);
                } finally {
                    throttle.release(outcome);
                }
                if (outcome instanceof Outcome.Done) {
                    LOG.log(System.Logger.Level.DEBUG, "{0} downloaded from {1}", artifact.coordinates(), repository.id());
                    return target;
                }
                if (outcome instanceof Outcome.Retryable(String reason, Duration retryAfter, boolean throttled) && attempt < ATTEMPTS) {
                    Duration delay = delay(attempt, retryAfter);
                    LOG.log(System.Logger.Level.DEBUG, "{0}: {1}, retrying in {2} ms", url, reason, delay.toMillis());
                    Thread.sleep(delay);
                    continue;
                }
                failures.add(repository.id() + " " + switch (outcome) {
                    case Outcome.NotFound notFound -> "not found";
                    case Outcome.Retryable retryable -> retryable.reason();
                    case Outcome.Failed(String reason) -> reason;
                    case Outcome.Done done -> throw new AssertionError();
                });
                break;
            }
        }
        throw new NotDownloaded(artifact.coordinates() + " (" + String.join(", ", failures) + ")");
    }

    private Outcome download(URI url, Credentials credentials, Path target, LockedArtifact artifact)
            throws InterruptedException {
        if ("file".equalsIgnoreCase(url.getScheme())) {
            Path source = Path.of(url);
            if (!Files.isRegularFile(source)) {
                return new Outcome.NotFound();
            }
            try (InputStream in = Files.newInputStream(source)) {
                store(in, Files.size(source), url, target, artifact);
                return new Outcome.Done();
            } catch (IOException e) {
                return new Outcome.Failed(e.toString());
            }
        }

        URI current = url;
        boolean authenticate = credentials != null;
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            HttpRequest.Builder request = HttpRequest.newBuilder(current)
                    .timeout(config.requestTimeout())
                    .header("User-Agent", USER_AGENT)
                    .GET();
            if (authenticate) {
                request.header("Authorization", basic(credentials));
            }
            HttpResponse<InputStream> response;
            try {
                response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                return new Outcome.Retryable(e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : ": " + e.getMessage()), Duration.ZERO, false);
            }
            int status = response.statusCode();
            try (InputStream body = response.body()) {
                if (status == 200) {
                    try {
                        store(body, response.headers().firstValueAsLong("Content-Length").orElse(-1), url, target, artifact);
                        return new Outcome.Done();
                    } catch (IOException e) {
                        return new Outcome.Retryable("download interrupted: " + e.getMessage(), Duration.ZERO, false);
                    }
                }
                if (REDIRECTS.contains(status)) {
                    String location = response.headers().firstValue("Location").orElse(null);
                    if (location == null) {
                        return new Outcome.Failed("HTTP " + status + " without Location");
                    }
                    URI next = current.resolve(location);
                    if (!"https".equalsIgnoreCase(next.getScheme())) {
                        return new Outcome.Failed("refused redirect to " + next.getScheme() + "://" + next.getHost());
                    }
                    authenticate &= sameOrigin(url, next);
                    current = next;
                    continue;
                }
            } catch (IOException e) {
                // Closing the body failed: the response has been handled already.
            }
            return switch (status) {
                case 404, 410 -> new Outcome.NotFound();
                case 401, 403 -> new Outcome.Failed("HTTP " + status
                        + (credentials == null ? " (no credentials configured)" : " (credentials rejected)"));
                case 429, 503 -> new Outcome.Retryable("HTTP " + status, retryAfter(response), true);
                case 408 -> new Outcome.Retryable("HTTP " + status, Duration.ZERO, false);
                default -> status >= 500
                        ? new Outcome.Retryable("HTTP " + status, retryAfter(response), false)
                        : new Outcome.Failed("HTTP " + status);
            };
        }
        return new Outcome.Failed("too many redirects");
    }

    /**
     * Streams a download to a temporary file, checks its SHA-256 and moves it into the cache.
     */
    private void store(InputStream in, long length, URI url, Path target, LockedArtifact artifact) throws IOException {
        String resource = url.toString();
        listener.onDownloadStarted(resource);
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName() + ".", ".part");
        try {
            MessageDigest digest = sha256();
            long transferred = 0;
            try (OutputStream out = Files.newOutputStream(temporary)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    digest.update(buffer, 0, read);
                    transferred += read;
                    listener.onProgress(new BootstrapListener.Progress(resource, transferred, length));
                }
            }
            String actual = HexFormat.of().formatHex(digest.digest());
            if (!MessageDigest.isEqual(actual.getBytes(StandardCharsets.US_ASCII),
                    artifact.sha256().getBytes(StandardCharsets.US_ASCII))) {
                throw new BootstrapException.Integrity(target, "SHA-256 mismatch for " + artifact.coordinates()
                        + " downloaded from " + url + ": expected " + artifact.sha256() + ", got " + actual
                        + " (the file was not stored)");
            }
            move(temporary, target, artifact);
            listener.onDownloaded(resource, transferred);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void move(Path temporary, Path target, LockedArtifact artifact) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            try {
                Files.move(temporary, target);
            } catch (FileAlreadyExistsException exists) {
                requireSame(target, artifact, exists);
            }
        } catch (IOException e) {
            // Windows cannot replace a file another process has open: fine if it is the same file.
            requireSame(target, artifact, e);
        }
    }

    private static void requireSame(Path target, LockedArtifact artifact, IOException error) throws IOException {
        if (!Sha256.matches(target, artifact.sha256())) {
            throw error;
        }
    }

    /** Exponential back-off with jitter, at least {@code Retry-After}, at most {@link #MAX_DELAY}. */
    private Duration delay(int attempt, Duration retryAfter) {
        long base = backoff.toMillis() << (attempt - 1);
        long jittered = base / 2 + java.util.concurrent.ThreadLocalRandom.current().nextLong(base / 2 + 1);
        return Duration.ofMillis(Math.min(MAX_DELAY.toMillis(), Math.max(jittered, retryAfter.toMillis())));
    }

    /** {@code Retry-After} in seconds; the HTTP-date form is ignored. */
    private static Duration retryAfter(HttpResponse<?> response) {
        return response.headers().firstValue("Retry-After")
                .filter(value -> value.strip().matches("\\d{1,5}"))
                .map(value -> Duration.ofSeconds(Long.parseLong(value.strip())))
                .orElse(Duration.ZERO);
    }

    private static URI directory(URI url) {
        String text = url.toString();
        return text.endsWith("/") ? url : URI.create(text + '/');
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost() != null && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    private static int port(URI uri) {
        return uri.getPort() != -1 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static String basic(Credentials credentials) {
        return "Basic " + Base64.getEncoder().encodeToString(
                (credentials.username() + ':' + credentials.password()).getBytes(StandardCharsets.UTF_8));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory on every Java platform", e);
        }
    }

    @Override
    public void close() {
        client.close();
    }

    /** Result of one download attempt from one URL. */
    sealed interface Outcome {
        record Done() implements Outcome {
        }

        record NotFound() implements Outcome {
        }

        record Retryable(String reason, Duration retryAfter, boolean throttled) implements Outcome {
        }

        record Failed(String reason) implements Outcome {
        }
    }

    /**
     * Adaptive limit of concurrent requests (additive increase, multiplicative decrease): a
     * {@code 429}/{@code 503} halves the limit and pauses every worker for a moment, successes raise
     * it again one by one. Repositories that rate-limit bursts (Maven Central behind a CDN, small
     * self-hosted repositories) are then downloaded from at the pace they accept.
     */
    static final class Throttle {

        private final int max;
        private final long pauseMillis;
        private int limit;
        private int active;
        private int successes;
        private long notBefore;

        Throttle(int max, Duration pause) {
            this.max = max;
            this.pauseMillis = pause.toMillis();
            this.limit = max;
        }

        synchronized void acquire() throws InterruptedException {
            while (true) {
                long wait = notBefore - System.currentTimeMillis();
                if (wait > 0) {
                    wait(wait);
                } else if (active >= limit) {
                    wait();
                } else {
                    active++;
                    return;
                }
            }
        }

        synchronized void release(Outcome outcome) {
            active--;
            if (outcome instanceof Outcome.Retryable retryable && retryable.throttled()) {
                limit = Math.max(1, limit / 2);
                successes = 0;
                notBefore = Math.max(notBefore, System.currentTimeMillis()
                        + Math.max(pauseMillis, retryable.retryAfter().toMillis()));
            } else if (outcome instanceof Outcome.Done && limit < max && ++successes >= limit) {
                limit++;
                successes = 0;
            }
            notifyAll();
        }

        synchronized int limit() {
            return limit;
        }
    }

    /** No repository could serve an artifact. */
    private static final class NotDownloaded extends Exception {
        private static final long serialVersionUID = 1L;

        NotDownloaded(String message) {
            super(message, null, false, false);
        }
    }
}
