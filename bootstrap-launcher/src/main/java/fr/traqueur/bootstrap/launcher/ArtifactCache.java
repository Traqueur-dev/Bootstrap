package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.LockedArtifact;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Checks which locked artifacts are already in the local repository with the right SHA-256. When
 * everything is there, the launcher starts without loading Maven Resolver at all (no network, no
 * extraction).
 */
final class ArtifactCache {

    private static final System.Logger LOG = System.getLogger("fr.traqueur.bootstrap");

    private ArtifactCache() {
    }

    /**
     * Result of an inspection.
     *
     * @param present verified artifacts and their file
     * @param missing artifacts to fetch
     */
    record Inspection(Map<LockedArtifact, Path> present, List<LockedArtifact> missing) {
    }

    /**
     * @param repository the local Maven repository
     * @param artifacts  the locked artifacts
     * @return what is present and verified, and what is missing; files that exist with a wrong hash
     * are deleted and reported as missing
     */
    static Inspection inspect(Path repository, List<LockedArtifact> artifacts) {
        Map<LockedArtifact, Path> present = new LinkedHashMap<>();
        List<LockedArtifact> missing = new ArrayList<>();
        for (LockedArtifact artifact : artifacts) {
            Path file = repository.resolve(artifact.repositoryPath());
            if (!Files.isRegularFile(file)) {
                missing.add(artifact);
            } else if (Sha256.matches(file, artifact.sha256())) {
                present.put(artifact, file);
            } else {
                LOG.log(System.Logger.Level.WARNING, "Cached {0} does not match its SHA-256, downloading it again",
                        artifact.coordinates());
                try {
                    Files.delete(file);
                } catch (IOException e) {
                    LOG.log(System.Logger.Level.WARNING, "Cannot delete " + file, e);
                }
                missing.add(artifact);
            }
        }
        return new Inspection(present, missing);
    }
}
