package fr.traqueur.bootstrap.api;

/**
 * Hook that adjusts the bootstrap process before dependencies are downloaded.
 *
 * <p>Customizers are discovered with {@link java.util.ServiceLoader} in the application code
 * ({@code BOOTSTRAP-INF/classes}); the Gradle plugin writes the service file from
 * {@code bootstrap { customizer("...") }}. They run in the application class loader, before the
 * dynamic dependencies are added to it: a customizer may only reference the JDK, this API and
 * application classes that do not depend on dynamic dependencies.</p>
 *
 * <p>Values set by customizers can still be overridden by the operator layers (external
 * {@code bootstrap.properties}, environment variables, {@code -Dbootstrap.*} system properties).</p>
 *
 * <pre>{@code
 * public final class MyBootstrap implements BootstrapCustomizer {
 *     @Override
 *     public void customize(BootstrapSpec spec) {
 *         spec.cacheDir(spec.appDir().resolve("libs"))
 *             .repositories(r -> r.mirror("central", URI.create("https://nexus.acme.org/maven-public/")))
 *             .onFailure(error -> error instanceof BootstrapException.Resolution
 *                     ? new Recovery.Retry(Duration.ofSeconds(5))
 *                     : new Recovery.Abort());
 *     }
 * }
 * }</pre>
 */
@FunctionalInterface
public interface BootstrapCustomizer {

    /**
     * Adjusts the bootstrap specification.
     *
     * @param spec the mutable specification
     */
    void customize(BootstrapSpec spec);

    /**
     * Ordering among customizers: lower values run first.
     *
     * @return the order, {@code 0} by default
     */
    default int order() {
        return 0;
    }
}
