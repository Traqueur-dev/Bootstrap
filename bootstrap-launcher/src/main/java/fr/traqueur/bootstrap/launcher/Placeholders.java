package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapException;

import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves {@code ${...}} placeholders in configuration values at startup:
 * <ul>
 *   <li>{@code ${app.dir}}: directory of the application jar;</li>
 *   <li>{@code ${env:NAME}}: environment variable;</li>
 *   <li>{@code ${name}}: any system property, e.g. {@code ${user.home}}.</li>
 * </ul>
 */
final class Placeholders {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");

    private final Path appDir;
    private final Function<String, String> environment;
    private final Function<String, String> systemProperties;

    Placeholders(Path appDir, Map<String, String> environment, Function<String, String> systemProperties) {
        this.appDir = appDir;
        this.environment = environment::get;
        this.systemProperties = systemProperties;
    }

    static Placeholders system(Path appDir) {
        return new Placeholders(appDir, System.getenv(), System::getProperty);
    }

    /**
     * @param value a configuration value
     * @return the value with every placeholder replaced
     * @throws BootstrapException.Setup if a placeholder cannot be resolved
     */
    String resolve(String value) {
        Matcher matcher = PLACEHOLDER.matcher(value);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String replacement;
            if (key.equals("app.dir")) {
                replacement = appDir.toString();
            } else if (key.startsWith("env:")) {
                replacement = environment.apply(key.substring(4));
            } else {
                replacement = systemProperties.apply(key);
            }
            if (replacement == null) {
                throw new BootstrapException.Setup("Cannot resolve ${" + key + "} in '" + value + "'");
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }
}
