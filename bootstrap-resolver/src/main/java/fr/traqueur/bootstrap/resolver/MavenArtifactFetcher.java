package fr.traqueur.bootstrap.resolver;

import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.Credentials;
import fr.traqueur.bootstrap.api.LockedArtifact;
import fr.traqueur.bootstrap.api.Repository;
import fr.traqueur.bootstrap.api.spi.ArtifactFetcher;
import fr.traqueur.bootstrap.api.spi.FetchRequest;
import org.eclipse.aether.ConfigurationProperties;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession.CloseableSession;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.repository.Authentication;
import org.eclipse.aether.repository.AuthenticationSelector;
import org.eclipse.aether.repository.MirrorSelector;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.supplier.SessionBuilderSupplier;
import org.eclipse.aether.util.repository.AuthenticationBuilder;
import org.eclipse.aether.util.repository.DefaultAuthenticationSelector;
import org.eclipse.aether.util.repository.DefaultMirrorSelector;
import org.eclipse.aether.util.repository.JreProxySelector;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * {@link ArtifactFetcher} backed by Maven Resolver 2.x.
 *
 * <p>The lock already holds the full transitive closure computed by Gradle, so this fetcher only
 * downloads exact artifacts ({@code resolveArtifacts}): no dependency graph is collected and no Maven
 * version mediation happens. What Resolver brings is the transport: local repository layout and
 * cross-process locking, mirrors, proxies, authentication, parallel downloads and remote checksums
 * (in {@code fail} mode). The launcher verifies the SHA-256 of every file afterwards.</p>
 */
public final class MavenArtifactFetcher implements ArtifactFetcher {

    private static final RepositoryPolicy RELEASES = new RepositoryPolicy(
            true, RepositoryPolicy.UPDATE_POLICY_NEVER, RepositoryPolicy.CHECKSUM_POLICY_FAIL);
    private static final RepositoryPolicy NO_SNAPSHOTS = new RepositoryPolicy(
            false, RepositoryPolicy.UPDATE_POLICY_NEVER, RepositoryPolicy.CHECKSUM_POLICY_FAIL);

    /**
     * Creates the fetcher (called by {@link java.util.ServiceLoader}).
     */
    public MavenArtifactFetcher() {
    }

    @Override
    public List<Path> fetch(FetchRequest request) {
        RepositorySystem system = new RepositorySystemSupplier().get();
        try (CloseableSession session = new SessionBuilderSupplier(system).get()
                .withLocalRepositoryBaseDirectories(request.localRepository())
                .setOffline(request.offline())
                .setMirrorSelector(mirrors(request.mirrors()))
                .setAuthenticationSelector(authentication(request.credentials()))
                .setProxySelector(request.proxySelector()
                        .<org.eclipse.aether.repository.ProxySelector>map(ProxySelectorAdapter::new)
                        .orElseGet(JreProxySelector::new))
                .setConfigProperty(ConfigurationProperties.CONNECT_TIMEOUT, toMillis(request.connectTimeout()))
                .setConfigProperty(ConfigurationProperties.REQUEST_TIMEOUT, toMillis(request.requestTimeout()))
                // Several instances of the application may share the cache: lock across processes.
                .setConfigProperty("aether.syncContext.named.factory", "file-lock")
                .setConfigProperty("aether.syncContext.named.nameMapper", "file-gav")
                .setTransferListener(new ListenerBridge(request.listener()))
                .build()) {

            List<RemoteRepository> declared = request.repositories().stream()
                    .map(MavenArtifactFetcher::remote)
                    .toList();
            // Applies mirrors, authentication and proxies to the declared repositories.
            List<RemoteRepository> repositories = system.newResolutionRepositories(session, declared);

            List<ArtifactRequest> requests = request.artifacts().stream()
                    .map(artifact -> new ArtifactRequest(artifact(artifact), repositories, null))
                    .toList();
            return system.resolveArtifacts(session, requests).stream()
                    .map(result -> result.getArtifact().getPath())
                    .toList();
        } catch (ArtifactResolutionException e) {
            List<String> missing = e.getResults().stream()
                    .filter(result -> !result.isResolved())
                    .map(result -> result.getRequest().getArtifact().toString())
                    .toList();
            // No cause: the exception references classes of this (throw-away) class loader.
            throw new BootstrapException.Resolution(missing, "Cannot download " + missing + ": " + describe(e));
        } finally {
            system.shutdown();
        }
    }

    private static RemoteRepository remote(Repository repository) {
        return new RemoteRepository.Builder(repository.id(), "default", repository.url().toString())
                .setReleasePolicy(RELEASES)
                .setSnapshotPolicy(NO_SNAPSHOTS)
                .build();
    }

    private static DefaultArtifact artifact(LockedArtifact artifact) {
        return new DefaultArtifact(artifact.groupId(), artifact.artifactId(), artifact.classifier(),
                artifact.extension(), artifact.version());
    }

    private static MirrorSelector mirrors(Map<String, URI> mirrors) {
        DefaultMirrorSelector selector = new DefaultMirrorSelector();
        mirrors.forEach((repositoryId, url) -> selector.add(
                "mirror-" + ("*".equals(repositoryId) ? "all" : repositoryId),
                url.toString(), "default", false, false, repositoryId, "*"));
        return selector;
    }

    private static AuthenticationSelector authentication(Map<String, Credentials> credentials) {
        DefaultAuthenticationSelector selector = new DefaultAuthenticationSelector();
        credentials.forEach((repositoryId, value) -> {
            Authentication authentication = new AuthenticationBuilder()
                    .addUsername(value.username())
                    .addPassword(value.password())
                    .build();
            selector.add(repositoryId, authentication);
            // A mirror replaces the repository id: credentials set for the repository follow it.
            selector.add("mirror-" + ("*".equals(repositoryId) ? "all" : repositoryId), authentication);
        });
        return selector;
    }

    private static int toMillis(java.time.Duration duration) {
        return (int) Math.min(Integer.MAX_VALUE, duration.toMillis());
    }

    private static String describe(ArtifactResolutionException e) {
        StringBuilder message = new StringBuilder();
        for (ArtifactResult result : e.getResults()) {
            for (Exception exception : result.getExceptions()) {
                if (!message.isEmpty()) {
                    message.append("; ");
                }
                message.append(exception.getMessage());
            }
        }
        return message.isEmpty() ? String.valueOf(e.getMessage()) : message.toString();
    }
}
