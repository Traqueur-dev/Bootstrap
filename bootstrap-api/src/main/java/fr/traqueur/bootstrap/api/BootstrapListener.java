package fr.traqueur.bootstrap.api;

/**
 * Receives bootstrap progress events. All methods are optional and may be called from download
 * threads: implementations must be thread-safe.
 */
public interface BootstrapListener {

    /**
     * Called when the launcher starts to fetch missing artifacts.
     *
     * @param missing number of artifacts that are not in the cache yet
     * @param total   number of artifacts in the lock file
     */
    default void onResolutionStarted(int missing, int total) {
    }

    /**
     * Called when a download starts.
     *
     * @param resource the resource being downloaded
     */
    default void onDownloadStarted(String resource) {
    }

    /**
     * Called while a download progresses.
     *
     * @param progress the progress
     */
    default void onProgress(Progress progress) {
    }

    /**
     * Called when a download completes.
     *
     * @param resource the downloaded resource
     * @param bytes    the number of bytes transferred
     */
    default void onDownloaded(String resource, long bytes) {
    }

    /**
     * Called once every artifact is available and verified, before the application starts.
     */
    default void onReady() {
    }

    /**
     * Download progress of one resource.
     *
     * @param resource    the resource name
     * @param transferred bytes transferred so far
     * @param total       total bytes, or {@code -1} when unknown
     */
    record Progress(String resource, long transferred, long total) {

        /**
         * Returns the progress as a fraction.
         *
         * @return the completed fraction between 0 and 1, or {@code -1} when the total is unknown
         */
        public double fraction() {
            return total > 0 ? Math.min(1.0, (double) transferred / total) : -1;
        }
    }
}
