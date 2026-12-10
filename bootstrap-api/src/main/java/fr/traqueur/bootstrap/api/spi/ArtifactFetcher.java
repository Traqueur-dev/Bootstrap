package fr.traqueur.bootstrap.api.spi;

import fr.traqueur.bootstrap.api.BootstrapException;

import java.nio.file.Path;
import java.util.List;

/**
 * Downloads the artifacts of a lock file. Implemented by {@code bootstrap-resolver} and loaded in a
 * dedicated class loader that the application never sees.
 *
 * <p>Only JDK and API types may cross this interface. Implementations must translate their own
 * exceptions into {@link BootstrapException} without keeping them as cause, so that the resolver
 * class loader can be garbage-collected once the download is over.</p>
 */
public interface ArtifactFetcher {

    /**
     * Downloads every artifact of the request into {@link FetchRequest#localRepository()}.
     *
     * @param request what to download and how
     * @return the local files, in the same order as {@link FetchRequest#artifacts()}
     * @throws BootstrapException if an artifact cannot be downloaded
     */
    List<Path> fetch(FetchRequest request);
}
