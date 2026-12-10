package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapConfig;
import fr.traqueur.bootstrap.api.BootstrapException;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettingsTest {

    private static final Path APP_DIR = Path.of("/opt/app").toAbsolutePath();

    private static Settings settings(Map<String, String> environment) {
        Placeholders placeholders = new Placeholders(APP_DIR, environment, key -> key.equals("user.home") ? "/home/me" : null);
        return new Settings(APP_DIR, placeholders, environment);
    }

    @Test
    void laterLayersWinAndRelativePathsUseTheJarDirectory() {
        Settings settings = settings(Map.of());
        settings.apply("embedded", Map.of("cache.dir", "libs", "connect.timeout", "3s"), false);
        assertEquals(APP_DIR.resolve("libs"), settings.toConfig().cacheDir());

        settings.apply("system properties", Settings.systemPropertyLayer(
                Map.of("bootstrap.cache.dir", "${user.home}/cache", "bootstrap.offline", "true", "java.version", "21")), true);
        BootstrapConfig config = settings.toConfig();
        assertEquals(Path.of("/home/me/cache").toAbsolutePath(), config.cacheDir());
        assertTrue(config.offline());
        assertEquals(Duration.ofSeconds(3), config.connectTimeout());
    }

    @Test
    void environmentLayerMapsRepositoryIds() {
        Map<String, String> environment = Map.of(
                "BOOTSTRAP_OFFLINE", "yes",
                "BOOTSTRAP_MIRROR", "https://nexus.example.org/maven/",
                "BOOTSTRAP_REPO_MY_REPO_USERNAME", "ci",
                "BOOTSTRAP_REPO_MY_REPO_PASSWORD", "token");
        Map<String, String> layer = Settings.environmentLayer(environment, Set.of("my-repo"));
        Settings settings = settings(environment);
        settings.apply("environment", layer, true);

        BootstrapConfig config = settings.toConfig();
        assertTrue(config.offline());
        assertEquals(URI.create("https://nexus.example.org/maven/"), config.mirrors().get("*"));
        assertEquals("ci", config.credentials().get("my-repo").username());
        assertTrue(config.credentials().get("my-repo").toString().contains("****"));
    }

    @Test
    void credentialsAreRefusedInTheEmbeddedLayer() {
        assertThrows(BootstrapException.Setup.class, () -> settings(Map.of()).apply("embedded",
                Map.of("repo.central.username", "u", "repo.central.password", "p"), false));
    }

    @Test
    void rejectsUnknownKeysInsecureMirrorsAndBadDurations() {
        assertThrows(BootstrapException.Setup.class, () -> settings(Map.of()).apply("file", Map.of("cachedir", "x"), true));
        assertThrows(BootstrapException.Setup.class, () -> settings(Map.of()).apply("file", Map.of("mirror.*", "http://x/"), true));
        assertThrows(BootstrapException.Setup.class, () -> settings(Map.of()).apply("file", Map.of("connect.timeout", "-1s"), true));
    }

    @Test
    void parsesDurations() {
        assertEquals(Duration.ofMillis(500), Settings.parseDuration("500ms"));
        assertEquals(Duration.ofMinutes(2), Settings.parseDuration("2m"));
        assertEquals(Duration.ofSeconds(30), Settings.parseDuration("PT30S"));
    }

    @Test
    void unresolvedPlaceholderFails() {
        assertThrows(BootstrapException.Setup.class, () -> settings(Map.of()).apply("file", Map.of("cache.dir", "${env:NOPE}/x"), true));
    }

    @Test
    void defaultCacheDirFollowsThePlatform() {
        assertEquals(Path.of("C:/Users/me/AppData/Local", "bootstrap", "cache").toAbsolutePath(),
                Settings.defaultCacheDir(Map.of("LOCALAPPDATA", "C:/Users/me/AppData/Local")));
        assertEquals(Path.of("/xdg/bootstrap").toAbsolutePath(), Settings.defaultCacheDir(Map.of("XDG_CACHE_HOME", "/xdg")));
    }
}
