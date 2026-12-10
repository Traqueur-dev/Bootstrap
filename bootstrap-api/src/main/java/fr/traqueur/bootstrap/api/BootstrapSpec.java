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
     * @return the directory that contains the application jar
     */
    Path appDir();

    /**
     * @return the configuration as resolved so far (defaults, values from the Gradle build,
     * previous customizers)
     */
    BootstrapConfig current();

    /**
     * @param directory where downloaded artifacts and extracted embedded jars are stored
     * @return this spec
     */
    BootstrapSpec cacheDir(Path directory);

    /**
     * @param offline {@code true} to never contact a remote repository
     * @return this spec
     */
    BootstrapSpec offline(boolean offline);

    /**
     * @param timeout connection timeout for remote repositories
     * @return this spec
     */
    BootstrapSpec connectTimeout(Duration timeout);

    /**
     * @param timeout request (read) timeout for remote repositories
     * @return this spec
     */
    BootstrapSpec requestTimeout(Duration timeout);

    /**
     * @param selector proxy selector used for remote repositories; by default the JVM proxy settings
     *                 ({@code https.proxyHost}, ...) apply
     * @return this spec
     */
    BootstrapSpec proxy(ProxySelector selector);

    /**
     * @param configurer adds mirrors or credentials
     * @return this spec
     */
    BootstrapSpec repositories(Consumer<RepositorySpec> configurer);

    /**
     * @param listener receives progress events; several listeners may be registered
     * @return this spec
     */
    BootstrapSpec listener(BootstrapListener listener);

    /**
     * @param hook runs once all dependencies are on the application class loader, right before the
     *             application {@code main} method is invoked
     * @return this spec
     */
    BootstrapSpec beforeLaunch(Consumer<LaunchContext> hook);

    /**
     * @param handler decides what to do when downloading or verifying dependencies fails; the last
     *                registered handler wins, the default aborts
     * @return this spec
     */
    BootstrapSpec onFailure(Function<BootstrapException, Recovery> handler);
}
