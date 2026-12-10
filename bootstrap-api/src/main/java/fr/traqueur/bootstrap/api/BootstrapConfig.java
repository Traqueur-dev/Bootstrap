package fr.traqueur.bootstrap.api;

import java.net.ProxySelector;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolved bootstrap configuration.
 *
 * @param cacheDir       absolute directory for downloaded artifacts and extracted jars
 * @param offline        whether remote repositories must never be contacted
 * @param connectTimeout connection timeout
 * @param requestTimeout request timeout
 * @param mirrors        mirror URL by repository id ({@code *} matches every repository)
 * @param credentials    credentials by repository id
 * @param proxy          custom proxy selector, or {@code null} for the JVM settings
 */
public record BootstrapConfig(Path cacheDir,
                              boolean offline,
                              Duration connectTimeout,
                              Duration requestTimeout,
                              Map<String, URI> mirrors,
                              Map<String, Credentials> credentials,
                              ProxySelector proxy) {

    /**
     * Validates and defensively copies the configuration.
     */
    public BootstrapConfig {
        Objects.requireNonNull(cacheDir, "cacheDir");
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        if (!cacheDir.isAbsolute()) {
            throw new IllegalArgumentException("cacheDir must be absolute: " + cacheDir);
        }
        if (connectTimeout.isNegative() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("Timeouts must be positive");
        }
        mirrors = Map.copyOf(mirrors);
        credentials = Map.copyOf(credentials);
    }

    /**
     * Returns the proxy selector set by a customizer.
     *
     * @return the custom proxy selector, if any
     */
    public Optional<ProxySelector> proxySelector() {
        return Optional.ofNullable(proxy);
    }

    /**
     * Returns the directory where downloaded artifacts are stored, with the Maven layout.
     *
     * @return the local Maven repository inside the cache
     */
    public Path repositoryDir() {
        return cacheDir.resolve("repository");
    }
}
