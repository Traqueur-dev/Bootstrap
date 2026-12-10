package fr.traqueur.bootstrap.resolver;

import fr.traqueur.bootstrap.api.BootstrapListener;
import org.eclipse.aether.transfer.AbstractTransferListener;
import org.eclipse.aether.transfer.TransferEvent;
import org.eclipse.aether.transfer.TransferResource;

/**
 * Forwards Maven Resolver transfer events to the API listener (which lives in the launcher class
 * loader), using only JDK and API types.
 */
final class ListenerBridge extends AbstractTransferListener {

    private final BootstrapListener listener;

    ListenerBridge(BootstrapListener listener) {
        this.listener = listener;
    }

    @Override
    public void transferStarted(TransferEvent event) {
        listener.onDownloadStarted(name(event.getResource()));
    }

    @Override
    public void transferProgressed(TransferEvent event) {
        TransferResource resource = event.getResource();
        listener.onProgress(new BootstrapListener.Progress(name(resource), event.getTransferredBytes(),
                resource.getContentLength()));
    }

    @Override
    public void transferSucceeded(TransferEvent event) {
        listener.onDownloaded(name(event.getResource()), event.getTransferredBytes());
    }

    private static String name(TransferResource resource) {
        return resource.getRepositoryUrl() + resource.getResourceName();
    }
}
