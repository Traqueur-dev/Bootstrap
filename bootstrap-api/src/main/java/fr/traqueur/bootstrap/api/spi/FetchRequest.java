package fr.traqueur.bootstrap.api.spi;

import fr.traqueur.bootstrap.api.BootstrapListener;
import fr.traqueur.bootstrap.api.Credentials;
import fr.traqueur.bootstrap.api.LockedArtifact;
import fr.traqueur.bootstrap.api.Repository;

import java.net.ProxySelector;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Input of {@link ArtifactFetcher#fetch(FetchRequest)}.
 *
 * @param localRepository the local Maven repository (inside the cache directory)
 * @param offline         whether remote repositories must not be contacted
 * @param connectTimeout  connection timeout
 * @param requestTimeout  request timeout
 * @param repositories    remote repositories, in priority order
 * @param mirrors         mirror URL by repository id ({@code *} matches all)
 * @param credentials     credentials by repository id
 * @param proxy           custom proxy selector, or {@code null} for the JVM settings
 * @param artifacts       artifacts to download, with exact coordinates
 * @param listener        progress listener
 */
public record FetchRequest(Path localRepository,
                           boolean offline,
                           Duration connectTimeout,
                           Duration requestTimeout,
                           List<Repository> repositories,
                           Map<String, URI> mirrors,
                           Map<String, Credentials> credentials,
                           ProxySelector proxy,
                           List<LockedArtifact> artifacts,
                           BootstrapListener listener) {

    /**
     * Validates and defensively copies the request.
     */
    public FetchRequest {
        Objects.requireNonNull(localRepository, "localRepository");
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        Objects.requireNonNull(listener, "listener");
        repositories = List.copyOf(repositories);
        mirrors = Map.copyOf(mirrors);
        credentials = Map.copyOf(credentials);
        artifacts = List.copyOf(artifacts);
    }

    /**
     * @return the custom proxy selector, if any
     */
    public Optional<ProxySelector> proxySelector() {
        return Optional.ofNullable(proxy);
    }
}
