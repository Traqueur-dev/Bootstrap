package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapListener;

import java.util.List;
import java.util.function.Consumer;

/**
 * Forwards events to every registered listener plus the logging listener; a failing listener is
 * logged and never interrupts the bootstrap.
 */
final class CompositeListener implements BootstrapListener {

    private static final System.Logger LOG = System.getLogger("fr.traqueur.bootstrap");

    private final List<BootstrapListener> listeners;

    CompositeListener(List<BootstrapListener> listeners) {
        this.listeners = List.copyOf(listeners);
    }

    @Override
    public void onResolutionStarted(int missing, int total) {
        LOG.log(System.Logger.Level.INFO, "Fetching {0} of {1} dependencies", missing, total);
        each(l -> l.onResolutionStarted(missing, total));
    }

    @Override
    public void onDownloadStarted(String resource) {
        LOG.log(System.Logger.Level.DEBUG, "Downloading {0}", resource);
        each(l -> l.onDownloadStarted(resource));
    }

    @Override
    public void onProgress(Progress progress) {
        each(l -> l.onProgress(progress));
    }

    @Override
    public void onDownloaded(String resource, long bytes) {
        LOG.log(System.Logger.Level.INFO, "Downloaded {0} ({1} KB)", resource, bytes / 1024);
        each(l -> l.onDownloaded(resource, bytes));
    }

    @Override
    public void onReady() {
        each(BootstrapListener::onReady);
    }

    private void each(Consumer<BootstrapListener> action) {
        for (BootstrapListener listener : listeners) {
            try {
                action.accept(listener);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Bootstrap listener " + listener.getClass().getName() + " failed", e);
            }
        }
    }
}
