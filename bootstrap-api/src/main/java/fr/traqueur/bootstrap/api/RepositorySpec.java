package fr.traqueur.bootstrap.api;

import java.net.URI;

/**
 * Runtime adjustments of the repositories recorded in the lock file.
 */
public interface RepositorySpec {

    /**
     * Routes every request for a repository to another URL.
     *
     * @param repositoryId the repository id as written in the lock file, or {@code *} for all
     * @param url          the mirror URL ({@code https} or {@code file})
     * @return this spec
     */
    RepositorySpec mirror(String repositoryId, URI url);

    /**
     * Sets the credentials of a repository (or of the mirror that replaces it).
     *
     * @param repositoryId the repository id
     * @param credentials  the credentials
     * @return this spec
     */
    RepositorySpec credentials(String repositoryId, Credentials credentials);
}
