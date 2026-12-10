package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Extracts jars embedded in the application jar into a content-addressed store
 * ({@code <store>/<sha256>/<file name>}), verifying every file on every start.
 *
 * <p>Safe for several processes sharing the same cache: each one writes to its own temporary file,
 * verifies it, then moves it atomically into place.</p>
 */
final class Extractor {

    private Extractor() {
    }

    /**
     * @param jar    the application jar
     * @param prefix directory of the embedded jars inside {@code jar}, ending with {@code /}
     * @param index  the expected jars and hashes
     * @param store  the content-addressed store
     * @return the extracted files, in index order
     */
    static List<Path> extract(JarFile jar, String prefix, JarIndex index, Path store) {
        List<Path> files = new ArrayList<>(index.entries().size());
        for (JarIndex.Entry entry : index.entries()) {
            Path target = store.resolve(entry.sha256()).resolve(entry.fileName());
            if (!Sha256.matches(target, entry.sha256())) {
                extractOne(jar, prefix + entry.fileName(), entry, target);
            }
            files.add(target);
        }
        return files;
    }

    private static void extractOne(JarFile jar, String name, JarIndex.Entry entry, Path target) {
        JarEntry jarEntry = jar.getJarEntry(name);
        if (jarEntry == null) {
            throw new BootstrapException.Manifest(jar.getName(), 0, "indexed jar is missing: " + name);
        }
        Path temporary = null;
        try {
            Files.createDirectories(target.getParent());
            temporary = Files.createTempFile(target.getParent(), entry.fileName(), ".part");
            try (InputStream in = jar.getInputStream(jarEntry)) {
                Files.copy(in, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            Sha256.verify(temporary, entry.sha256(), name);
            move(temporary, target);
        } catch (IOException e) {
            throw new BootstrapException.Setup("Cannot extract " + name + " to " + target, e);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (FileAlreadyExistsException | java.nio.file.AccessDeniedException e) {
            // Another process won the race (Windows refuses to replace an open file): keep its copy,
            // which is verified again by the caller on the next start.
            if (!Files.isRegularFile(target)) {
                throw e;
            }
        }
    }
}
