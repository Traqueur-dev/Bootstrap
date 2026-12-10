package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapException;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Strict line-based format of the metadata files: a mandatory {@code format 1} line, then one
 * directive per line, fields separated by whitespace. Blank lines and lines starting with {@code #}
 * are ignored. Values never contain whitespace (Maven coordinates, URLs, hashes, file names), so no
 * escaping is needed.
 */
final class LineFormat {

    static final String VERSION = "1";

    private LineFormat() {
    }

    /**
     * Parses the lines and hands each directive to the handler.
     *
     * @param file    the file name, for error messages
     * @param lines   the content
     * @param handler receives the 1-based line number and the fields of each directive
     */
    static void parse(String file, List<String> lines, BiConsumer<Integer, String[]> handler) {
        boolean versioned = false;
        for (int index = 0; index < lines.size(); index++) {
            int number = index + 1;
            String line = lines.get(index).strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] fields = line.split("\\s+");
            if (!versioned) {
                if (fields.length != 2 || !fields[0].equals("format")) {
                    throw new BootstrapException.Manifest(file, number, "expected 'format " + VERSION + "'");
                }
                if (!fields[1].equals(VERSION)) {
                    throw new BootstrapException.Manifest(file, number, "unsupported format " + fields[1]
                            + ", this launcher reads format " + VERSION + ": rebuild the jar with a matching plugin");
                }
                versioned = true;
                continue;
            }
            try {
                handler.accept(number, fields);
            } catch (IllegalArgumentException e) {
                throw new BootstrapException.Manifest(file, number, e.getMessage());
            }
        }
        if (!versioned) {
            throw new BootstrapException.Manifest(file, 0, "empty file, expected 'format " + VERSION + "'");
        }
    }

    /**
     * Checks the number of fields of a directive.
     *
     * @param fields   the fields, directive name included
     * @param expected the expected count, directive name included
     */
    static void expect(String[] fields, int expected) {
        if (fields.length != expected) {
            throw new IllegalArgumentException("'" + fields[0] + "' expects " + (expected - 1)
                    + " values, got " + (fields.length - 1));
        }
    }

    /**
     * @param text file content
     * @return the lines
     */
    static List<String> lines(String text) {
        return new ArrayList<>(text.lines().toList());
    }
}
