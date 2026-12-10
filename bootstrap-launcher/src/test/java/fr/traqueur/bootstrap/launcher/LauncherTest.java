package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapCustomizer;
import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.LaunchContext;
import fr.traqueur.bootstrap.api.Recovery;
import fr.traqueur.bootstrap.launcher.fixture.FixtureMain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LauncherTest {

    private static final String MAIN = FixtureMain.class.getName();
    private static final String DEPENDENCY_PATH = "com/example/dep/1.0/dep-1.0.jar";

    @TempDir
    Path temp;

    private Path cache;
    private Path dependencyJar;
    private String dependencySha;
    private Path embeddedLib;

    private ClassLoader originalContextLoader;

    @AfterEach
    void restoreContextLoader() throws IOException {
        Thread.currentThread().setContextClassLoader(originalContextLoader);
        // Release the jars it opened: Windows cannot delete the temporary directory otherwise.
        if (FixtureMain.contextLoader instanceof ApplicationLoader loader) {
            loader.close();
        }
        FixtureMain.contextLoader = null;
    }

    @BeforeEach
    void setUp() throws IOException {
        originalContextLoader = Thread.currentThread().getContextClassLoader();
        cache = temp.resolve("cache");
        dependencyJar = jar(temp.resolve("dep-1.0.jar"), Map.of("dependency.txt", "from dependency".getBytes()), null);
        dependencySha = Sha256.of(dependencyJar);
        embeddedLib = jar(temp.resolve("lib-1.0.jar"), Map.of("lib.txt", "embedded".getBytes()), null);
        FixtureMain.receivedArgs = null;
        FixtureMain.dependencyResource = null;
    }

    @Test
    void startsFromAWarmCacheWithoutAnyResolver() throws Throwable {
        Path cached = cache.resolve("repository").resolve(DEPENDENCY_PATH);
        Files.createDirectories(cached.getParent());
        Files.copy(dependencyJar, cached);
        Path app = applicationJar(dependencySha);

        AtomicReference<LaunchContext> context = new AtomicReference<>();
        AtomicInteger ready = new AtomicInteger();
        BootstrapCustomizer customizer = spec -> spec
                .listener(new fr.traqueur.bootstrap.api.BootstrapListener() {
                    @Override
                    public void onReady() {
                        ready.incrementAndGet();
                    }
                })
                .beforeLaunch(context::set);

        Launcher.run(app, new String[]{"a", "b"}, environment(), List.of(customizer));

        assertEquals(List.of("a", "b"), FixtureMain.receivedArgs);
        assertNotNull(FixtureMain.dependencyResource, "dependency visible through the context class loader");
        assertInstanceOf(ApplicationLoader.class, FixtureMain.contextLoader);
        assertSame(FixtureMain.contextLoader, context.get().classLoader());
        assertNotNull(context.get().classLoader().getResource("lib.txt"), "embedded library on the class path");
        assertEquals(1, ready.get());
        // Embedded libraries are extracted into the content-addressed store.
        assertTrue(Files.isRegularFile(cache.resolve("embedded").resolve(Sha256.of(embeddedLib)).resolve("lib-1.0.jar")));
    }

    @Test
    void offlineWithAMissingDependencyFailsWithTheCoordinates() throws IOException {
        Path app = applicationJar(dependencySha);
        Map<String, String> properties = new LinkedHashMap<>(environment().systemProperties());
        properties.put("bootstrap.offline", "true");

        BootstrapException.Resolution error = assertThrows(BootstrapException.Resolution.class, () ->
                Launcher.run(app, new String[0], new Launcher.Environment(Map.of(), properties), List.of()));
        assertEquals(List.of("com.example:dep:jar:1.0"), error.missing());
    }

    @Test
    void tamperedCacheEntryIsDeletedAndFetchedAgain() throws IOException {
        Path cached = cache.resolve("repository").resolve(DEPENDENCY_PATH);
        Files.createDirectories(cached.getParent());
        Files.writeString(cached, "tampered");
        Path app = applicationJar(dependencySha);
        Map<String, String> properties = new LinkedHashMap<>(environment().systemProperties());
        properties.put("bootstrap.offline", "true");

        assertThrows(BootstrapException.Resolution.class, () ->
                Launcher.run(app, new String[0], new Launcher.Environment(Map.of(), properties), List.of()));
        assertFalse(Files.exists(cached), "tampered file removed");
    }

    @Test
    void failureHandlerCanRetry() throws IOException {
        Path app = applicationJar(dependencySha);
        Map<String, String> properties = new LinkedHashMap<>(environment().systemProperties());
        properties.put("bootstrap.offline", "true");
        AtomicInteger calls = new AtomicInteger();
        BootstrapCustomizer customizer = spec -> spec.onFailure(error -> calls.incrementAndGet() < 3
                ? new Recovery.Retry(java.time.Duration.ZERO)
                : new Recovery.Abort());

        assertThrows(BootstrapException.Resolution.class, () ->
                Launcher.run(app, new String[0], new Launcher.Environment(Map.of(), properties), List.of(customizer)));
        assertEquals(3, calls.get());
    }

    @Test
    void embeddedJarWithAWrongHashIsRejected() throws IOException {
        Path app = applicationJar(dependencySha, "jar " + "0".repeat(64) + " lib-1.0.jar");
        assertThrows(BootstrapException.Integrity.class, () ->
                Launcher.run(app, new String[0], environment(), List.of()));
    }

    @Test
    void missingMainClassAttributeIsReported() throws IOException {
        Path app = jar(temp.resolve("broken.jar"), Map.of(BootstrapLayout.LOCK_FILE, "format 1\n".getBytes()), Map.of());
        BootstrapException.Setup error = assertThrows(BootstrapException.Setup.class, () ->
                Launcher.run(app, new String[0], environment(), List.of()));
        assertTrue(error.getMessage().contains("Bootstrap-Main-Class"));
    }

    private Launcher.Environment environment() {
        return new Launcher.Environment(Map.of(), Map.of(
                "bootstrap.cache.dir", cache.toString(),
                "user.home", temp.toString()));
    }

    private Path applicationJar(String sha) throws IOException {
        return applicationJar(sha, "jar " + Sha256.of(embeddedLib) + " lib-1.0.jar");
    }

    private Path applicationJar(String sha, String libIndexLine) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        String classFile = MAIN.replace('.', '/') + ".class";
        try (InputStream in = FixtureMain.class.getClassLoader().getResourceAsStream(classFile)) {
            entries.put(BootstrapLayout.APP_CLASSES + classFile, in.readAllBytes());
        }
        entries.put(BootstrapLayout.LOCK_FILE, ("""
                format 1
                repo central https://repo.maven.apache.org/maven2/
                artifact com.example:dep:jar:1.0 %s
                """.formatted(sha)).getBytes(StandardCharsets.UTF_8));
        entries.put(BootstrapLayout.LIB_INDEX, ("format 1\n" + libIndexLine + "\n").getBytes(StandardCharsets.UTF_8));
        entries.put(BootstrapLayout.APP_LIB + "lib-1.0.jar", Files.readAllBytes(embeddedLib));
        entries.put(BootstrapLayout.CONFIG_FILE, "connect.timeout=5s\n".getBytes(StandardCharsets.UTF_8));
        return jar(temp.resolve("app-bootstrap.jar"), entries, Map.of(BootstrapLayout.MAIN_CLASS_ATTRIBUTE, MAIN));
    }

    private static Path jar(Path file, Map<String, byte[]> entries, Map<String, String> attributes) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (attributes != null) {
            attributes.forEach((key, value) -> manifest.getMainAttributes().putValue(key, value));
        }
        try (OutputStream out = Files.newOutputStream(file); JarOutputStream jar = new JarOutputStream(out, manifest)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                jar.putNextEntry(new JarEntry(entry.getKey()));
                jar.write(entry.getValue());
                jar.closeEntry();
            }
        }
        return file;
    }
}
