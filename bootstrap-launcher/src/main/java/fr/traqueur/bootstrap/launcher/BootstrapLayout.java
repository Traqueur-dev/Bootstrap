package fr.traqueur.bootstrap.launcher;

/**
 * Paths and manifest attributes shared with the Gradle plugin. Changing one of these values is a
 * breaking change of the jar format.
 */
final class BootstrapLayout {

    /** Manifest attribute holding the application main class. */
    static final String MAIN_CLASS_ATTRIBUTE = "Bootstrap-Main-Class";
    /** Manifest attribute holding the version of the plugin that built the jar. */
    static final String VERSION_ATTRIBUTE = "Bootstrap-Version";

    /** Application classes and resources. */
    static final String APP_CLASSES = "BOOTSTRAP-INF/classes/";
    /** Embedded application libraries ({@code implementation} dependencies). */
    static final String APP_LIB = "BOOTSTRAP-INF/lib/";
    /** Maven Resolver and its dependencies. */
    static final String RESOLVER_LIB = "BOOTSTRAP-INF/resolver/";

    /** Locked dynamic dependencies. */
    static final String LOCK_FILE = "META-INF/bootstrap/dependencies.lock";
    /** Configuration written from the {@code bootstrap {}} Gradle extension. */
    static final String CONFIG_FILE = "META-INF/bootstrap/config.properties";
    /** Index of {@link #APP_LIB}. */
    static final String LIB_INDEX = "META-INF/bootstrap/lib.index";
    /** Index of {@link #RESOLVER_LIB}. */
    static final String RESOLVER_INDEX = "META-INF/bootstrap/resolver.index";

    /** Optional operator configuration file, next to the application jar. */
    static final String EXTERNAL_CONFIG = "bootstrap.properties";

    private BootstrapLayout() {
    }
}
