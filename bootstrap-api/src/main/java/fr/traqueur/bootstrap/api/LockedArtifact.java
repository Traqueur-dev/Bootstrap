package fr.traqueur.bootstrap.api;

import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An artifact of the dependency lock: exact coordinates and expected SHA-256.
 *
 * @param groupId    the group id
 * @param artifactId the artifact id
 * @param extension  the file extension, usually {@code jar}
 * @param classifier the classifier, or an empty string
 * @param version    the exact version
 * @param sha256     the expected SHA-256, lower-case hexadecimal
 */
public record LockedArtifact(String groupId,
                             String artifactId,
                             String extension,
                             String classifier,
                             String version,
                             String sha256) {

    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._\\-+]*");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /**
     * Validates every segment, which also prevents path traversal in the local repository.
     */
    public LockedArtifact {
        requireSegment(groupId, "groupId");
        requireSegment(artifactId, "artifactId");
        requireSegment(extension, "extension");
        Objects.requireNonNull(classifier, "classifier");
        if (!classifier.isEmpty()) {
            requireSegment(classifier, "classifier");
        }
        requireSegment(version, "version");
        Objects.requireNonNull(sha256, "sha256");
        if (!SHA256.matcher(sha256).matches()) {
            throw new IllegalArgumentException("Invalid SHA-256 for " + artifactId + ": " + sha256);
        }
    }

    /**
     * Parses {@code groupId:artifactId:extension[:classifier]:version}.
     *
     * @param coordinates the coordinates
     * @param sha256      the expected SHA-256
     * @return the artifact
     */
    public static LockedArtifact parse(String coordinates, String sha256) {
        String[] parts = coordinates.split(":", -1);
        return switch (parts.length) {
            case 4 -> new LockedArtifact(parts[0], parts[1], parts[2], "", parts[3], sha256);
            case 5 -> new LockedArtifact(parts[0], parts[1], parts[2], parts[3], parts[4], sha256);
            default -> throw new IllegalArgumentException(
                    "Expected groupId:artifactId:extension[:classifier]:version, got " + coordinates);
        };
    }

    /**
     * Returns the coordinates, as written in the lock file.
     *
     * @return {@code groupId:artifactId:extension[:classifier]:version}
     */
    public String coordinates() {
        return groupId + ':' + artifactId + ':' + extension + (classifier.isEmpty() ? "" : ':' + classifier)
                + ':' + version;
    }

    /**
     * Returns where the file lives in a Maven repository.
     *
     * @return the path of the file relative to a Maven repository root, with {@code /} separators
     */
    public String repositoryPath() {
        return groupId.replace('.', '/') + '/' + artifactId + '/' + version + '/' + artifactId + '-' + version
                + (classifier.isEmpty() ? "" : '-' + classifier) + '.' + extension;
    }

    /**
     * Returns the expected SHA-256.
     *
     * @return the expected digest as bytes
     */
    public byte[] sha256Bytes() {
        return HexFormat.of().parseHex(sha256);
    }

    private static void requireSegment(String value, String name) {
        Objects.requireNonNull(value, name);
        if (!SEGMENT.matcher(value).matches() || value.contains("..")) {
            throw new IllegalArgumentException("Invalid " + name + ": " + value);
        }
    }
}
