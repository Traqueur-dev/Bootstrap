package fr.traqueur.bootstrap.launcher;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Index of the jars embedded under a directory of the application jar, with their SHA-256.
 *
 * <pre>
 * format 1
 * jar 9f2c...e1 maven-resolver-api-2.0.18.jar
 * </pre>
 *
 * @param entries the indexed jars
 */
record JarIndex(List<Entry> entries) {

    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._+\\-]*\\.jar");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /** An empty index. */
    static final JarIndex EMPTY = new JarIndex(List.of());

    JarIndex {
        entries = List.copyOf(entries);
    }

    /**
     * An embedded jar.
     *
     * @param sha256   expected SHA-256
     * @param fileName file name, without directory
     */
    record Entry(String sha256, String fileName) {
        Entry {
            if (!SHA256.matcher(sha256).matches()) {
                throw new IllegalArgumentException("invalid SHA-256 " + sha256);
            }
            if (!FILE_NAME.matcher(fileName).matches()) {
                throw new IllegalArgumentException("invalid jar file name " + fileName);
            }
        }
    }

    /**
     * @param file  the file name, for error messages
     * @param lines the content
     * @return the parsed index
     */
    static JarIndex parse(String file, List<String> lines) {
        List<Entry> entries = new ArrayList<>();
        Set<String> names = new HashSet<>();
        LineFormat.parse(file, lines, (number, fields) -> {
            if (!fields[0].equals("jar")) {
                throw new IllegalArgumentException("unknown directive '" + fields[0] + "'");
            }
            LineFormat.expect(fields, 3);
            Entry entry = new Entry(fields[1], fields[2]);
            if (!names.add(entry.fileName())) {
                throw new IllegalArgumentException("duplicate jar " + entry.fileName());
            }
            entries.add(entry);
        });
        return new JarIndex(entries);
    }
}
