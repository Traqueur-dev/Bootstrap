package fr.traqueur.bootstrap.api;

import java.util.Objects;

/**
 * Username and password (or token) for a repository. Never written to the application jar.
 *
 * @param username the user name
 * @param password the password or token
 */
public record Credentials(String username, String password) {

    /**
     * Validates the credentials.
     */
    public Credentials {
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(password, "password");
    }

    /**
     * Reads credentials from environment variables.
     *
     * @param usernameVariable name of the variable holding the user name
     * @param passwordVariable name of the variable holding the password or token
     * @return the credentials
     * @throws BootstrapException.Setup if a variable is not set
     */
    public static Credentials fromEnv(String usernameVariable, String passwordVariable) {
        String user = System.getenv(usernameVariable);
        String password = System.getenv(passwordVariable);
        if (user == null || password == null) {
            throw new BootstrapException.Setup("Environment variables " + usernameVariable + " and "
                    + passwordVariable + " must both be set");
        }
        return new Credentials(user, password);
    }

    @Override
    public String toString() {
        return "Credentials[username=" + username + ", password=****]";
    }
}
