package fr.traqueur.bootstrap.api;

import java.net.URI;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A remote Maven repository recorded in the lock file.
 *
 * @param id  a stable identifier
 * @param url the repository URL: {@code https} or {@code file}, without embedded credentials
 */
public record Repository(String id, URI url) {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._\\-]*");
    private static final Set<String> SCHEMES = Set.of("https", "file");

    /**
     * Validates the repository.
     */
    public Repository {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(url, "url");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid repository id: " + id);
        }
        requireSecure(url);
    }

    /**
     * Rejects URLs that would allow tampering or leak secrets.
     *
     * @param url the URL to check
     * @return the URL
     * @throws IllegalArgumentException if the scheme is not {@code https}/{@code file} or the URL
     *                                  contains user information
     */
    public static URI requireSecure(URI url) {
        if (url.getScheme() == null || !SCHEMES.contains(url.getScheme().toLowerCase())) {
            throw new IllegalArgumentException("Only https and file repositories are allowed: " + url);
        }
        if (url.getUserInfo() != null) {
            throw new IllegalArgumentException("Repository URL must not contain credentials: "
                    + url.getScheme() + "://" + url.getHost());
        }
        return url;
    }
}
