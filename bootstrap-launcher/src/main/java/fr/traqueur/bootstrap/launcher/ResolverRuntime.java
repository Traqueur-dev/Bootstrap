package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.spi.ArtifactFetcher;
import fr.traqueur.bootstrap.api.spi.FetchRequest;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.jar.JarFile;

/**
 * Runs Maven Resolver in a throw-away class loader that is a sibling of the application class loader:
 * neither sees the classes of the other, and the resolver loader is closed (and collectable) as soon
 * as the download is over.
 */
final class ResolverRuntime {

    private static final System.Logger LOG = System.getLogger("fr.traqueur.bootstrap");

    private ResolverRuntime() {
    }

    /**
     * @param jar     the application jar holding {@code BOOTSTRAP-INF/resolver}
     * @param index   the resolver jar index
     * @param store   where embedded jars are extracted
     * @param request what to download
     * @return the downloaded files, in request order
     */
    static List<Path> fetch(JarFile jar, JarIndex index, Path store, FetchRequest request) {
        if (index.entries().isEmpty()) {
            throw new BootstrapException.Setup("Dependencies must be downloaded but this jar contains no resolver ("
                    + BootstrapLayout.RESOLVER_INDEX + " is empty)");
        }
        List<Path> jars = Extractor.extract(jar, BootstrapLayout.RESOLVER_LIB, index, store);
        URL[] urls = jars.stream().map(ResolverRuntime::toUrl).toArray(URL[]::new);

        URLClassLoader loader = new URLClassLoader("bootstrap-resolver", urls, ResolverRuntime.class.getClassLoader());
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            ArtifactFetcher fetcher = ServiceLoader.load(ArtifactFetcher.class, loader)
                    .findFirst()
                    .orElseThrow(() -> new BootstrapException.Setup("No ArtifactFetcher in " + BootstrapLayout.RESOLVER_LIB));
            List<Path> files = fetcher.fetch(request);
            if (files.size() != request.artifacts().size()) {
                throw new BootstrapException.Setup("Resolver returned " + files.size() + " files for "
                        + request.artifacts().size() + " artifacts");
            }
            return List.copyOf(files);
        } finally {
            thread.setContextClassLoader(previous);
            try {
                loader.close();
            } catch (IOException e) {
                LOG.log(System.Logger.Level.DEBUG, "Cannot close resolver class loader", e);
            }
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
