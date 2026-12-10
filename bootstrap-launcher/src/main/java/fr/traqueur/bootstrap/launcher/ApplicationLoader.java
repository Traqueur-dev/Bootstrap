package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapException;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;

/**
 * Class loader of the application. Plain parent-first delegation is enough: the parent (JVM system
 * class loader) only holds the launcher and the API, because everything else lives under
 * {@code BOOTSTRAP-INF/}, which the JVM never reads.
 *
 * <p>Built in two phases: first with the application classes only, to discover customizers before
 * anything is downloaded; then the embedded libraries and the verified dependencies are added and
 * the loader is sealed.</p>
 */
final class ApplicationLoader extends URLClassLoader {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    private volatile boolean sealed;

    /**
     * @param applicationJar the application jar
     * @param parent         the launcher class loader
     */
    ApplicationLoader(Path applicationJar, ClassLoader parent) {
        super("bootstrap-app", new URL[]{classesUrl(applicationJar)}, parent);
    }

    /**
     * Adds jars, then forbids any further addition.
     *
     * @param jars the jars to add
     */
    synchronized void addAndSeal(List<Path> jars) {
        if (sealed) {
            throw new IllegalStateException("Application class loader is already sealed");
        }
        for (Path jar : jars) {
            addURL(toUrl(jar));
        }
        sealed = true;
    }

    private static URL classesUrl(Path applicationJar) {
        try {
            return URI.create("jar:" + applicationJar.toUri() + "!/" + BootstrapLayout.APP_CLASSES).toURL();
        } catch (MalformedURLException e) {
            throw new BootstrapException.Setup("Invalid application jar path " + applicationJar, e);
        }
    }

    private static URL toUrl(Path path) {
        try {
            return path.toUri().toURL();
        } catch (MalformedURLException e) {
            throw new BootstrapException.Setup("Invalid path " + path, e);
        }
    }
}
