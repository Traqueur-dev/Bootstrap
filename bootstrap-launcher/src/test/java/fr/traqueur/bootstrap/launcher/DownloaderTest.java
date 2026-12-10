package fr.traqueur.bootstrap.launcher;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import fr.traqueur.bootstrap.api.BootstrapConfig;
import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.BootstrapListener;
import fr.traqueur.bootstrap.api.Credentials;
import fr.traqueur.bootstrap.api.LockedArtifact;
import fr.traqueur.bootstrap.api.Repository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloaderTest {

    private static final char[] PASSWORD = "changeit".toCharArray();

    private static HttpsServer server;
    private static SSLContext ssl;
    private static String origin;
    /** Response of every path, set by each test. */
    private static final Map<String, Handler> ROUTES = new ConcurrentHashMap<>();
    private static final List<String> REQUESTS = new CopyOnWriteArrayList<>();

    @TempDir
    Path temp;

    private final List<String> events = Collections.synchronizedList(new ArrayList<>());

    @FunctionalInterface
    interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    @BeforeAll
    static void startServer(@TempDir Path keys) throws Exception {
        Path keystore = keys.resolve("server.p12");
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "test", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-storetype", "PKCS12", "-keystore", keystore.toString(),
                "-storepass", new String(PASSWORD), "-keypass", new String(PASSWORD))
                .redirectErrorStream(true).start();
        String output = new String(keytool.getInputStream().readAllBytes());
        assertEquals(0, keytool.waitFor(), output);

        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            store.load(in, PASSWORD);
        }
        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(store, PASSWORD);
        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(store);
        ssl = SSLContext.getInstance("TLS");
        ssl.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);

        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            REQUESTS.add(exchange.getRequestHeaders().getFirst("Host").replaceFirst(":\\d+$", "") + " " + path + " auth="
                    + exchange.getRequestHeaders().getFirst("Authorization"));
            Handler handler = ROUTES.getOrDefault(path, ex -> ex.sendResponseHeaders(404, -1));
            try (exchange) {
                handler.handle(exchange);
            }
        });
        server.start();
        origin = "https://localhost:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    @BeforeEach
    void reset() {
        ROUTES.clear();
        REQUESTS.clear();
    }

    @Test
    void triesRepositoriesInOrderAndStoresTheVerifiedFile() throws IOException {
        byte[] content = "jar content".getBytes(StandardCharsets.UTF_8);
        LockedArtifact artifact = artifact("dep", content);
        serve("/second/" + artifact.repositoryPath(), content);

        Map<LockedArtifact, Path> files = fetch(config(Map.of(), Map.of()),
                List.of(repository("first"), repository("second")), List.of(artifact));

        Path file = files.get(artifact);
        assertEquals(temp.resolve("cache/repository").resolve(artifact.repositoryPath()), file);
        assertArrayEquals(content, Files.readAllBytes(file));
        assertEquals(2, REQUESTS.size(), "404 on the first repository, then the second one");
        assertTrue(events.contains("downloaded " + origin + "/second/" + artifact.repositoryPath() + " " + content.length));
        assertNoTemporaryFile();
    }

    @Test
    void wrongContentIsNeverStored() throws IOException {
        LockedArtifact artifact = artifact("dep", "expected".getBytes(StandardCharsets.UTF_8));
        serve("/first/" + artifact.repositoryPath(), "tampered".getBytes(StandardCharsets.UTF_8));

        BootstrapException.Integrity error = assertThrows(BootstrapException.Integrity.class, () ->
                fetch(config(Map.of(), Map.of()), List.of(repository("first")), List.of(artifact)));

        assertTrue(error.getMessage().contains("com.example:dep:jar:1.0"), error.getMessage());
        assertFalse(Files.exists(error.file()));
        assertNoTemporaryFile();
    }

    @Test
    void transientErrorsAreRetried() {
        byte[] content = "jar".getBytes(StandardCharsets.UTF_8);
        LockedArtifact artifact = artifact("dep", content);
        AtomicInteger calls = new AtomicInteger();
        ROUTES.put("/first/" + artifact.repositoryPath(), exchange -> {
            if (calls.incrementAndGet() < 3) {
                exchange.sendResponseHeaders(503, -1);
            } else {
                send(exchange, content);
            }
        });

        fetch(config(Map.of(), Map.of()), List.of(repository("first")), List.of(artifact));
        assertEquals(3, calls.get());
    }

    @Test
    void rateLimitedRepositoryIsDownloadedAtItsOwnPace() {
        Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
        List<LockedArtifact> artifacts = IntStream.range(0, 12).mapToObj(i -> {
            byte[] content = ("limited " + i).getBytes(StandardCharsets.UTF_8);
            LockedArtifact artifact = artifact("limited" + i, content);
            String path = "/first/" + artifact.repositoryPath();
            ROUTES.put(path, exchange -> {
                // Every artifact is refused twice before it is served.
                if (calls.computeIfAbsent(path, key -> new AtomicInteger()).incrementAndGet() <= 2) {
                    exchange.sendResponseHeaders(429, -1);
                } else {
                    send(exchange, content);
                }
            });
            return artifact;
        }).toList();

        Map<LockedArtifact, Path> files = fetch(config(Map.of(), Map.of()), List.of(repository("first")), artifacts);
        assertEquals(12, files.size());
    }

    @Test
    void throttleHalvesOnRateLimitAndRecoversOnSuccess() throws InterruptedException {
        Downloader.Throttle throttle = new Downloader.Throttle(8, Duration.ZERO);
        throttle.acquire();
        throttle.release(new Downloader.Outcome.Retryable("HTTP 429", Duration.ZERO, true));
        assertEquals(4, throttle.limit());
        throttle.acquire();
        throttle.release(new Downloader.Outcome.Retryable("HTTP 429", Duration.ZERO, true));
        assertEquals(2, throttle.limit());
        for (int i = 0; i < 2; i++) {
            throttle.acquire();
            throttle.release(new Downloader.Outcome.Done());
        }
        assertEquals(3, throttle.limit());
    }

    @Test
    void missingArtifactsAreAllReported() {
        LockedArtifact a = artifact("a", "a".getBytes(StandardCharsets.UTF_8));
        LockedArtifact b = artifact("b", "b".getBytes(StandardCharsets.UTF_8));
        ROUTES.put("/first/" + b.repositoryPath(), exchange -> exchange.sendResponseHeaders(500, -1));

        BootstrapException.Resolution error = assertThrows(BootstrapException.Resolution.class, () ->
                fetch(config(Map.of(), Map.of()), List.of(repository("first")), List.of(a, b)));

        assertEquals(List.of(a.coordinates(), b.coordinates()), error.missing());
        assertTrue(error.getMessage().contains("first not found"), error.getMessage());
        assertTrue(error.getMessage().contains("first HTTP 500"), error.getMessage());
    }

    @Test
    void credentialsAreSentWithBasicAuthentication() {
        byte[] content = "private".getBytes(StandardCharsets.UTF_8);
        LockedArtifact artifact = artifact("dep", content);
        String expected = "Basic " + java.util.Base64.getEncoder().encodeToString("user:secret".getBytes());
        ROUTES.put("/private/" + artifact.repositoryPath(), exchange -> {
            if (expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                send(exchange, content);
            } else {
                exchange.sendResponseHeaders(401, -1);
            }
        });

        BootstrapException.Resolution error = assertThrows(BootstrapException.Resolution.class, () ->
                fetch(config(Map.of(), Map.of()), List.of(repository("private")), List.of(artifact)));
        assertTrue(error.getMessage().contains("HTTP 401 (no credentials configured)"), error.getMessage());

        fetch(config(Map.of(), Map.of("private", new Credentials("user", "secret"))),
                List.of(repository("private")), List.of(artifact));
    }

    @Test
    void credentialsDoNotFollowARedirectToAnotherHost() {
        byte[] content = "stored".getBytes(StandardCharsets.UTF_8);
        LockedArtifact artifact = artifact("dep", content);
        String storage = "https://127.0.0.1:" + server.getAddress().getPort() + "/storage/blob";
        ROUTES.put("/private/" + artifact.repositoryPath(), exchange -> {
            exchange.getResponseHeaders().add("Location", storage);
            exchange.sendResponseHeaders(302, -1);
        });
        serve("/storage/blob", content);

        fetch(config(Map.of(), Map.of("private", new Credentials("user", "secret"))),
                List.of(repository("private")), List.of(artifact));

        assertTrue(REQUESTS.getFirst().endsWith("auth=Basic dXNlcjpzZWNyZXQ="), REQUESTS.toString());
        assertEquals("127.0.0.1 /storage/blob auth=null", REQUESTS.get(1));
    }

    @Test
    void redirectToPlainHttpIsRefused() {
        LockedArtifact artifact = artifact("dep", "x".getBytes(StandardCharsets.UTF_8));
        ROUTES.put("/first/" + artifact.repositoryPath(), exchange -> {
            exchange.getResponseHeaders().add("Location", "http://localhost/evil.jar");
            exchange.sendResponseHeaders(301, -1);
        });

        BootstrapException.Resolution error = assertThrows(BootstrapException.Resolution.class, () ->
                fetch(config(Map.of(), Map.of()), List.of(repository("first")), List.of(artifact)));
        assertTrue(error.getMessage().contains("refused redirect to http://localhost"), error.getMessage());
        assertEquals(1, REQUESTS.size());
    }

    @Test
    void mirrorReplacesTheRepositoryUrl() {
        byte[] content = "mirrored".getBytes(StandardCharsets.UTF_8);
        LockedArtifact artifact = artifact("dep", content);
        serve("/mirror/" + artifact.repositoryPath(), content);

        fetch(config(Map.of("*", URI.create(origin + "/mirror")), Map.of()),
                List.of(new Repository("central", URI.create("https://repo.invalid/maven2/"))), List.of(artifact));
        assertEquals(1, REQUESTS.size());
    }

    @Test
    void fileRepositoriesAreCopied() throws IOException {
        byte[] content = "local".getBytes(StandardCharsets.UTF_8);
        LockedArtifact artifact = artifact("dep", content);
        Path local = temp.resolve("local-repo");
        Files.createDirectories(local.resolve(artifact.repositoryPath()).getParent());
        Files.write(local.resolve(artifact.repositoryPath()), content);

        Map<LockedArtifact, Path> files = fetch(config(Map.of(), Map.of()),
                List.of(new Repository("local", local.toUri())), List.of(artifact));
        assertArrayEquals(content, Files.readAllBytes(files.get(artifact)));
    }

    @Test
    void downloadsInParallel() {
        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        List<LockedArtifact> artifacts = IntStream.range(0, 24).mapToObj(i -> {
            byte[] content = ("artifact " + i).getBytes(StandardCharsets.UTF_8);
            LockedArtifact artifact = artifact("dep" + i, content);
            ROUTES.put("/first/" + artifact.repositoryPath(), exchange -> {
                peak.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
                try {
                    Thread.sleep(50);
                    send(exchange, content);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    concurrent.decrementAndGet();
                }
            });
            return artifact;
        }).toList();

        Map<LockedArtifact, Path> files = fetch(config(Map.of(), Map.of()), List.of(repository("first")), artifacts);

        assertEquals(artifacts, List.copyOf(files.keySet()));
        assertTrue(peak.get() > 1 && peak.get() <= Downloader.PARALLELISM, "peak " + peak.get());
    }

    private Map<LockedArtifact, Path> fetch(BootstrapConfig config, List<Repository> repositories,
                                            List<LockedArtifact> artifacts) {
        HttpClient client = HttpClient.newBuilder()
                .sslContext(ssl)
                .proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        BootstrapListener listener = new BootstrapListener() {
            @Override
            public void onDownloaded(String resource, long bytes) {
                events.add("downloaded " + resource + " " + bytes);
            }
        };
        try (Downloader downloader = new Downloader(config, repositories, listener, client, Duration.ZERO)) {
            return downloader.fetch(artifacts);
        }
    }

    private BootstrapConfig config(Map<String, URI> mirrors, Map<String, Credentials> credentials) {
        return new BootstrapConfig(temp.resolve("cache"), false, Duration.ofSeconds(5), Duration.ofSeconds(5),
                mirrors, credentials, null);
    }

    private static Repository repository(String path) {
        return new Repository(path, URI.create(origin + "/" + path + "/"));
    }

    private static LockedArtifact artifact(String name, byte[] content) {
        try {
            return new LockedArtifact("com.example", name, "jar", "", "1.0",
                    java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void serve(String path, byte[] content) {
        ROUTES.put(path, exchange -> send(exchange, content));
    }

    private static void send(HttpExchange exchange, byte[] content) throws IOException {
        exchange.sendResponseHeaders(200, content.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(content);
        }
    }

    private void assertNoTemporaryFile() throws IOException {
        Path repository = temp.resolve("cache/repository");
        if (Files.exists(repository)) {
            try (Stream<Path> files = Files.walk(repository)) {
                assertNull(files.filter(file -> file.toString().endsWith(".part")).findAny().orElse(null));
            }
        }
    }
}
