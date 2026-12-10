package fr.traqueur.bootstrap.api;

import java.net.ProxySelector;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Mutable bootstrap specification handed to {@link BootstrapCustomizer customizers}.
 *
 * <p>Customizers cannot add or remove dependencies: the lock file generated at build time is the
 * only source of truth, so that every artifact stays pinned to its SHA-256.</p>
 */
public interface BootstrapSpec {

    /**
     * Returns the directory of the application jar, against which relative paths are resolved.
     *
     * @return the directory that contains the application jar
     */
    Path appDir();

    /**
     * Returns the configuration built so far, before the operator layers are applied.
     *
     * @return the configuration as resolved so far (defaults, values from the Gradle build,
     * previous customizers)
     */
    BootstrapConfig current();

    /**
     * Sets the cache directory.
     *
     * @param directory where downloaded artifacts and extracted embedded jars are stored
     * @return this spec
     */
    BootstrapSpec cacheDir(Path directory);

    /**
     * Enables or disables offline mode: when enabled, every artifact must already be in the cache.
     *
     * @param offline {@code true} to never contact a remote repository
     * @return this spec
     */
    BootstrapSpec offline(boolean offline);

    /**
     * Sets the connection timeout.
     *
     * @param timeout connection timeout for remote repositories
     * @return this spec
     */
    BootstrapSpec connectTimeout(Duration timeout);

    /**
     * Sets the request timeout: the maximum time to wait for the response headers.
     *
     * @param timeout request (read) timeout for remote repositories
     * @return this spec
     */
    BootstrapSpec requestTimeout(Duration timeout);

    /**
     * Sets the proxy selector used for downloads.
     *
     * @param selector proxy selector used for remote repositories; by default the JVM proxy settings
     *                 ({@code https.proxyHost}, ...) apply
     * @return this spec
     */
    BootstrapSpec proxy(ProxySelector selector);

    /**
     * Adjusts the repositories recorded in the lock file.
     *
     * @param configurer adds mirrors or credentials
     * @return this spec
     */
    BootstrapSpec repositories(Consumer<RepositorySpec> configurer);

    /**
     * Registers a progress listener.
     *
     * @param listener receives progress events; several listeners may be registered
     * @return this spec
     */
    BootstrapSpec listener(BootstrapListener listener);

    /**
     * Registers a hook that runs right before the application starts.
     *
     * @param hook runs once all dependencies are on the application class loader, right before the
     *             application {@code main} method is invoked
     * @return this spec
     */
    BootstrapSpec beforeLaunch(Consumer<LaunchContext> hook);

    /**
     * Sets the failure handler.
     *
     * @param handler decides what to do when downloading or verifying dependencies fails; the last
     *                registered handler wins, the default aborts
     * @return this spec
     */
    BootstrapSpec onFailure(Function<BootstrapException, Recovery> handler);
}
