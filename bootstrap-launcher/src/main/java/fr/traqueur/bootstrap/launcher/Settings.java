package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapConfig;
import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.Credentials;
import fr.traqueur.bootstrap.api.Repository;

import java.net.ProxySelector;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mutable, layered configuration. Layers are applied from the lowest to the highest priority:
 * defaults, embedded {@code config.properties}, customizers, external {@code bootstrap.properties},
 * environment variables, {@code -Dbootstrap.*} system properties.
 *
 * <p>Property keys (external file and embedded file; system properties use the same keys with a
 * {@code bootstrap.} prefix):</p>
 * <ul>
 *   <li>{@code cache.dir}: cache directory, relative paths are resolved against the jar directory;</li>
 *   <li>{@code offline}: {@code true}/{@code false};</li>
 *   <li>{@code connect.timeout}, {@code request.timeout}: {@code 500ms}, {@code 10s}, {@code 2m} or ISO-8601;</li>
 *   <li>{@code mirror.<repositoryId>}: mirror URL ({@code mirror.*} for every repository);</li>
 *   <li>{@code repo.<repositoryId>.username}, {@code repo.<repositoryId>.password}: credentials,
 *       refused in the embedded layer.</li>
 * </ul>
 */
final class Settings {

    static final String SYSTEM_PREFIX = "bootstrap.";
    private static final Pattern SHORT_DURATION = Pattern.compile("(\\d+)(ms|s|m|h)");

    private final Path appDir;
    private final Placeholders placeholders;

    private Path cacheDir;
    private boolean offline;
    private Duration connectTimeout = Duration.ofSeconds(10);
    private Duration requestTimeout = Duration.ofMinutes(1);
    private final Map<String, URI> mirrors = new LinkedHashMap<>();
    private final Map<String, Credentials> credentials = new LinkedHashMap<>();
    private ProxySelector proxy;

    Settings(Path appDir, Placeholders placeholders, Map<String, String> environment) {
        this.appDir = appDir;
        this.placeholders = placeholders;
        this.cacheDir = defaultCacheDir(environment);
    }

    /**
     * Platform cache directory: {@code %LOCALAPPDATA%\bootstrap\cache} on Windows,
     * {@code $XDG_CACHE_HOME/bootstrap} or {@code ~/.cache/bootstrap} elsewhere.
     */
    static Path defaultCacheDir(Map<String, String> environment) {
        String localAppData = environment.get("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            return Path.of(localAppData, "bootstrap", "cache").toAbsolutePath();
        }
        String xdg = environment.get("XDG_CACHE_HOME");
        if (xdg != null && !xdg.isBlank()) {
            return Path.of(xdg, "bootstrap").toAbsolutePath();
        }
        return Path.of(System.getProperty("user.home"), ".cache", "bootstrap").toAbsolutePath();
    }

    /**
     * Applies a layer of properties.
     *
     * @param source           layer name, for error messages
     * @param properties       the properties (keys without prefix)
     * @param allowCredentials whether {@code repo.*} keys are accepted in this layer
     */
    void apply(String source, Map<String, String> properties, boolean allowCredentials) {
        Map<String, String> users = new HashMap<>();
        Map<String, String> passwords = new HashMap<>();
        for (Map.Entry<String, String> entry : properties.entrySet()) {
            String key = entry.getKey().strip();
            String value = entry.getValue().strip();
            try {
                switch (key) {
                    case "cache.dir" -> cacheDir(Path.of(placeholders.resolve(value)));
                    case "offline" -> offline = parseBoolean(value);
                    case "connect.timeout" -> connectTimeout = parseDuration(value);
                    case "request.timeout" -> requestTimeout = parseDuration(value);
                    default -> {
                        if (key.startsWith("mirror.")) {
                            mirror(key.substring("mirror.".length()), URI.create(placeholders.resolve(value)));
                        } else if (key.startsWith("repo.") && (key.endsWith(".username") || key.endsWith(".password"))) {
                            if (!allowCredentials) {
                                throw new BootstrapException.Setup("Credentials are not allowed in " + source
                                        + " (" + key + "): use environment variables or bootstrap.properties");
                            }
                            String id = key.substring("repo.".length(), key.lastIndexOf('.'));
                            (key.endsWith(".username") ? users : passwords).put(id, placeholders.resolve(value));
                        } else {
                            throw new IllegalArgumentException("unknown key");
                        }
                    }
                }
            } catch (IllegalArgumentException | DateTimeParseException e) {
                throw new BootstrapException.Setup("Invalid " + source + " entry " + key + "=" + value + ": "
                        + e.getMessage(), e);
            }
        }
        Set<String> ids = new java.util.HashSet<>(users.keySet());
        ids.addAll(passwords.keySet());
        for (String id : ids) {
            if (!users.containsKey(id) || !passwords.containsKey(id)) {
                throw new BootstrapException.Setup(source + ": repo." + id + ".username and repo." + id
                        + ".password must be set together");
            }
            credentials.put(id, new Credentials(users.get(id), passwords.get(id)));
        }
    }

    /**
     * Translates environment variables into a property layer: {@code BOOTSTRAP_CACHE_DIR},
     * {@code BOOTSTRAP_OFFLINE}, {@code BOOTSTRAP_CONNECT_TIMEOUT}, {@code BOOTSTRAP_REQUEST_TIMEOUT},
     * {@code BOOTSTRAP_MIRROR} (all repositories), and for each known repository id
     * {@code BOOTSTRAP_MIRROR_<ID>}, {@code BOOTSTRAP_REPO_<ID>_USERNAME}, {@code BOOTSTRAP_REPO_<ID>_PASSWORD},
     * where {@code <ID>} is the id upper-cased with {@code .} and {@code -} replaced by {@code _}.
     */
    static Map<String, String> environmentLayer(Map<String, String> environment, Set<String> repositoryIds) {
        Map<String, String> layer = new LinkedHashMap<>();
        copy(environment, "BOOTSTRAP_CACHE_DIR", layer, "cache.dir");
        copy(environment, "BOOTSTRAP_OFFLINE", layer, "offline");
        copy(environment, "BOOTSTRAP_CONNECT_TIMEOUT", layer, "connect.timeout");
        copy(environment, "BOOTSTRAP_REQUEST_TIMEOUT", layer, "request.timeout");
        copy(environment, "BOOTSTRAP_MIRROR", layer, "mirror.*");
        for (String id : repositoryIds) {
            String variable = id.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
            copy(environment, "BOOTSTRAP_MIRROR_" + variable, layer, "mirror." + id);
            copy(environment, "BOOTSTRAP_REPO_" + variable + "_USERNAME", layer, "repo." + id + ".username");
            copy(environment, "BOOTSTRAP_REPO_" + variable + "_PASSWORD", layer, "repo." + id + ".password");
        }
        return layer;
    }

    /**
     * Extracts the {@code bootstrap.*} system properties into a property layer.
     */
    static Map<String, String> systemPropertyLayer(Map<String, String> systemProperties) {
        Map<String, String> layer = new LinkedHashMap<>();
        systemProperties.forEach((key, value) -> {
            if (key.startsWith(SYSTEM_PREFIX)) {
                layer.put(key.substring(SYSTEM_PREFIX.length()), value);
            }
        });
        return layer;
    }

    void cacheDir(Path directory) {
        cacheDir = appDir.resolve(directory).toAbsolutePath().normalize();
    }

    void offline(boolean value) {
        offline = value;
    }

    void connectTimeout(Duration timeout) {
        connectTimeout = requirePositive(timeout);
    }

    void requestTimeout(Duration timeout) {
        requestTimeout = requirePositive(timeout);
    }

    void proxy(ProxySelector selector) {
        proxy = selector;
    }

    void mirror(String repositoryId, URI url) {
        mirrors.put(repositoryId, Repository.requireSecure(url));
    }

    void credentials(String repositoryId, Credentials value) {
        credentials.put(repositoryId, value);
    }

    Path appDir() {
        return appDir;
    }

    BootstrapConfig toConfig() {
        return new BootstrapConfig(cacheDir, offline, connectTimeout, requestTimeout, mirrors, credentials, proxy);
    }

    static Duration parseDuration(String value) {
        Matcher matcher = SHORT_DURATION.matcher(value);
        if (matcher.matches()) {
            long amount = Long.parseLong(matcher.group(1));
            return switch (matcher.group(2)) {
                case "ms" -> Duration.ofMillis(amount);
                case "s" -> Duration.ofSeconds(amount);
                case "m" -> Duration.ofMinutes(amount);
                default -> Duration.ofHours(amount);
            };
        }
        return requirePositive(Duration.parse(value));
    }

    private static boolean parseBoolean(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "true", "yes", "1" -> true;
            case "false", "no", "0" -> false;
            default -> throw new IllegalArgumentException("expected true or false");
        };
    }

    private static Duration requirePositive(Duration duration) {
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException("duration must be positive");
        }
        return duration;
    }

    private static void copy(Map<String, String> from, String variable, Map<String, String> to, String key) {
        String value = from.get(variable);
        if (value != null && !value.isBlank()) {
            to.put(key, value);
        }
    }
}
