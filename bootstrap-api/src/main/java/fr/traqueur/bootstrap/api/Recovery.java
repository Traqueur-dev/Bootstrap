package fr.traqueur.bootstrap.api;

import java.time.Duration;
import java.util.Objects;

/**
 * What to do when fetching or verifying dependencies fails. The failure handler is called again on
 * every new failure, so a handler that returns {@link Retry} should count its attempts.
 */
public sealed interface Recovery {

    /**
     * Propagates the failure: the application does not start and the exception reaches the JVM.
     */
    record Abort() implements Recovery {
    }

    /**
     * Fetches the missing dependencies again after a delay (transient network failure).
     *
     * @param delay how long to wait before retrying
     */
    record Retry(Duration delay) implements Recovery {
        /**
         * Validates the delay.
         */
        public Retry {
            Objects.requireNonNull(delay, "delay");
            if (delay.isNegative()) {
                throw new IllegalArgumentException("delay must be positive");
            }
        }
    }

    /**
     * Terminates the JVM with a status code, without a stack trace (the handler is expected to have
     * reported the problem, for instance in a dialog).
     *
     * @param status the exit status
     */
    record Exit(int status) implements Recovery {
    }
}
