package fr.traqueur.bootstrap.api;

import java.util.List;

/**
 * State available to {@link BootstrapSpec#beforeLaunch before-launch hooks}.
 *
 * @param classLoader    the application class loader, with every dependency on it
 * @param mainClassName  the application main class that is about to be invoked
 * @param args           the command-line arguments
 * @param config         the resolved configuration
 */
public record LaunchContext(ClassLoader classLoader, String mainClassName, List<String> args,
                            BootstrapConfig config) {

    /**
     * Defensively copies the arguments.
     */
    public LaunchContext {
        args = List.copyOf(args);
    }
}
