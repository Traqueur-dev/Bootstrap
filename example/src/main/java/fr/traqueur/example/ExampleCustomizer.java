package fr.traqueur.example;

import fr.traqueur.bootstrap.api.BootstrapCustomizer;
import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.BootstrapListener;
import fr.traqueur.bootstrap.api.BootstrapSpec;
import fr.traqueur.bootstrap.api.Recovery;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs before JDA is downloaded: it may only use the JDK and the Bootstrap API.
 * Registered with {@code bootstrap { customizer("fr.traqueur.example.ExampleCustomizer") }}.
 */
public final class ExampleCustomizer implements BootstrapCustomizer {

    private static final int MAX_ATTEMPTS = 3;

    /**
     * Instantiated by {@link java.util.ServiceLoader}.
     */
    public ExampleCustomizer() {
    }

    @Override
    public void customize(BootstrapSpec spec) {
        AtomicInteger failures = new AtomicInteger();
        spec.connectTimeout(Duration.ofSeconds(5))
                .listener(new BootstrapListener() {
                    @Override
                    public void onResolutionStarted(int missing, int total) {
                        System.out.printf("[Bootstrap] First launch: downloading %d of %d libraries%n", missing, total);
                    }

                    @Override
                    public void onReady() {
                        System.out.println("[Bootstrap] Libraries ready");
                    }
                })
                .beforeLaunch(context -> System.out.println("[Bootstrap] Starting " + context.mainClassName()))
                .onFailure(error -> switch (error) {
                    case BootstrapException.Resolution resolution when failures.incrementAndGet() < MAX_ATTEMPTS ->
                            new Recovery.Retry(Duration.ofSeconds(5));
                    // The corrupted file has been deleted: downloading it again may succeed.
                    case BootstrapException.Integrity integrity when failures.incrementAndGet() < MAX_ATTEMPTS ->
                            new Recovery.Retry(Duration.ZERO);
                    default -> {
                        System.err.println("[Bootstrap] Cannot start: " + error.getMessage());
                        yield new Recovery.Exit(2);
                    }
                });
    }
}
