package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapException;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 helpers.
 */
final class Sha256 {

    private Sha256() {
    }

    /**
     * @param file the file to hash
     * @return the lower-case hexadecimal SHA-256 of the file
     */
    static String of(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return of(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
    }

    /**
     * @param in the stream to consume (not closed)
     * @return the lower-case hexadecimal SHA-256 of the stream
     * @throws IOException if reading fails
     */
    static String of(InputStream in) throws IOException {
        DigestInputStream digest = new DigestInputStream(in, newDigest());
        digest.transferTo(java.io.OutputStream.nullOutputStream());
        return HexFormat.of().formatHex(digest.getMessageDigest().digest());
    }

    /**
     * @param file     the file
     * @param expected the expected lower-case hexadecimal SHA-256
     * @return {@code true} if the file exists and matches
     */
    static boolean matches(Path file, String expected) {
        return Files.isRegularFile(file) && MessageDigest.isEqual(
                HexFormat.of().parseHex(expected), HexFormat.of().parseHex(of(file)));
    }

    /**
     * Verifies a file, deleting it when it does not match so that the next attempt downloads or
     * extracts it again.
     *
     * @param file        the file
     * @param expected    the expected SHA-256
     * @param description what the file is, for the error message
     * @throws BootstrapException.Integrity if the file does not match
     */
    static void verify(Path file, String expected, String description) {
        String actual = of(file);
        if (!actual.equals(expected)) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {
                // reported below with the file path
            }
            throw new BootstrapException.Integrity(file, "SHA-256 mismatch for " + description + " (" + file
                    + "): expected " + expected + ", got " + actual);
        }
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory on every Java platform", e);
        }
    }
}
