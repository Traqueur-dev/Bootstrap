package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapConfig;
import fr.traqueur.bootstrap.api.BootstrapCustomizer;
import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.LaunchContext;
import fr.traqueur.bootstrap.api.LockedArtifact;
import fr.traqueur.bootstrap.api.Recovery;
import fr.traqueur.bootstrap.api.Repository;
import fr.traqueur.bootstrap.api.spi.FetchRequest;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * {@code Main-Class} of jars produced by the {@code bootstrapJar} Gradle task.
 *
 * <ol>
 *   <li>reads the lock file, the embedded configuration and the {@code Bootstrap-Main-Class} attribute;</li>
 *   <li>creates the application class loader with {@code BOOTSTRAP-INF/classes} only and runs the
 *       {@link BootstrapCustomizer customizers} found there;</li>
 *   <li>applies the operator layers (external file, environment, system properties);</li>
 *   <li>extracts the embedded libraries, then takes every locked artifact from the cache, or downloads
 *       the missing ones with Maven Resolver in a sibling, throw-away class loader;</li>
 *   <li>verifies every SHA-256, adds the jars to the application class loader, sets the thread context
 *       class loader and invokes the application {@code main} method.</li>
 * </ol>
 *
 * <p>Exceptions thrown by the application are propagated unchanged.</p>
 */
public final class Launcher {

    private static final System.Logger LOG = System.getLogger("fr.traqueur.bootstrap");
    private static final Pattern CLASS_NAME =
            Pattern.compile("[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*(\\.[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*)*");

    private Launcher() {
    }

    /**
     * Entry point of the application jar.
     *
     * @param args the command-line arguments, passed unchanged to the application
     * @throws Throwable whatever the application main method throws
     */
    public static void main(String[] args) throws Throwable {
        run(locateApplicationJar(), args, Environment.current(), List.of());
    }

    /**
     * Process environment, injectable for tests.
     *
     * @param variables        environment variables
     * @param systemProperties system properties
     */
    record Environment(Map<String, String> variables, Map<String, String> systemProperties) {

        Environment {
            variables = Map.copyOf(variables);
            systemProperties = Map.copyOf(systemProperties);
        }

        static Environment current() {
            Map<String, String> properties = new LinkedHashMap<>();
            System.getProperties().forEach((key, value) -> properties.put(String.valueOf(key), String.valueOf(value)));
            return new Environment(System.getenv(), properties);
        }
    }

    /**
     * Runs the whole bootstrap.
     *
     * @param applicationJar     the jar built by {@code bootstrapJar}
     * @param args               the arguments for the application
     * @param environment        environment variables and system properties
     * @param extraCustomizers   customizers applied after the discovered ones (tests)
     * @throws Throwable whatever the application main method throws
     */
    static void run(Path applicationJar, String[] args, Environment environment,
                    List<BootstrapCustomizer> extraCustomizers) throws Throwable {
        Path jarPath = applicationJar.toAbsolutePath().normalize();
        Path appDir = jarPath.getParent();

        ApplicationLoader loader;
        String mainClassName;
        DefaultBootstrapSpec spec;
        BootstrapConfig config;
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            mainClassName = mainClassName(jar);
            DependencyLock lock = DependencyLock.parse(BootstrapLayout.LOCK_FILE,
                    LineFormat.lines(read(jar, BootstrapLayout.LOCK_FILE, true)));
            JarIndex libIndex = index(jar, BootstrapLayout.LIB_INDEX);
            JarIndex resolverIndex = index(jar, BootstrapLayout.RESOLVER_INDEX);

            Placeholders placeholders = new Placeholders(appDir, environment.variables(),
                    environment.systemProperties()::get);
            Settings settings = new Settings(appDir, placeholders, environment.variables());
            settings.apply(BootstrapLayout.CONFIG_FILE, properties(read(jar, BootstrapLayout.CONFIG_FILE, false)), false);

            // Phase 1: application classes only, to find the customizers.
            loader = new ApplicationLoader(jarPath, Launcher.class.getClassLoader());
            spec = new DefaultBootstrapSpec(settings);
            for (BootstrapCustomizer customizer : customizers(loader, extraCustomizers)) {
                customizer.customize(spec);
            }

            // Operator layers always win over the code.
            Path external = appDir.resolve(BootstrapLayout.EXTERNAL_CONFIG);
            if (Files.isRegularFile(external)) {
                settings.apply(external.toString(), properties(Files.readString(external, StandardCharsets.UTF_8)), true);
            }
            Set<String> repositoryIds = lock.repositories().stream().map(Repository::id).collect(Collectors.toSet());
            settings.apply("environment", Settings.environmentLayer(environment.variables(), repositoryIds), true);
            settings.apply("system properties", Settings.systemPropertyLayer(environment.systemProperties()), true);
            config = settings.toConfig();
            LOG.log(System.Logger.Level.DEBUG, "Bootstrap configuration: {0}", config);

            CompositeListener listener = new CompositeListener(spec.listeners());
            Path store = config.cacheDir().resolve("embedded");
            List<Path> classpath = new ArrayList<>(Extractor.extract(jar, BootstrapLayout.APP_LIB, libIndex, store));
            classpath.addAll(resolveWithRecovery(jar, lock, resolverIndex, store, config, spec, listener));

            // Phase 2: everything is verified, the application can see it.
            loader.addAndSeal(classpath);
            listener.onReady();
        }

        Thread.currentThread().setContextClassLoader(loader);
        LaunchContext context = new LaunchContext(loader, mainClassName, List.of(args), config);
        spec.beforeLaunchHooks().forEach(hook -> hook.accept(context));
        MethodHandle main = findMain(loader, mainClassName);
        main.invokeExact(args);
    }

    private static List<Path> resolveWithRecovery(JarFile jar, DependencyLock lock, JarIndex resolverIndex, Path store,
                                                  BootstrapConfig config, DefaultBootstrapSpec spec,
                                                  CompositeListener listener) {
        while (true) {
            try {
                return resolve(jar, lock, resolverIndex, store, config, listener);
            } catch (BootstrapException error) {
                switch (spec.recover(error)) {
                    case Recovery.Abort abort -> throw error;
                    case Recovery.Exit exit -> {
                        LOG.log(System.Logger.Level.ERROR, "Bootstrap failed ({0}), exiting with status {1}",
                                error.getMessage(), exit.status());
                        Runtime.getRuntime().exit(exit.status());
                        throw error;
                    }
                    case Recovery.Retry retry -> {
                        LOG.log(System.Logger.Level.WARNING, "Bootstrap failed ({0}), retrying in {1}",
                                error.getMessage(), retry.delay());
                        try {
                            Thread.sleep(retry.delay());
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw error;
                        }
                    }
                }
            }
        }
    }

    private static List<Path> resolve(JarFile jar, DependencyLock lock, JarIndex resolverIndex, Path store,
                                      BootstrapConfig config, CompositeListener listener) {
        ArtifactCache.Inspection inspection = ArtifactCache.inspect(config.repositoryDir(), lock.artifacts());
        Map<LockedArtifact, Path> files = new LinkedHashMap<>(inspection.present());
        List<LockedArtifact> missing = inspection.missing();
        if (!missing.isEmpty()) {
            List<String> coordinates = missing.stream().map(LockedArtifact::coordinates).toList();
            if (config.offline()) {
                throw new BootstrapException.Resolution(coordinates, "Offline mode: " + missing.size()
                        + " dependencies are not in the cache " + config.repositoryDir() + ": " + coordinates);
            }
            listener.onResolutionStarted(missing.size(), lock.artifacts().size());
            FetchRequest request = new FetchRequest(config.repositoryDir(), false, config.connectTimeout(),
                    config.requestTimeout(), lock.repositories(), config.mirrors(), config.credentials(),
                    config.proxy(), missing, listener);
            List<Path> fetched = ResolverRuntime.fetch(jar, resolverIndex, store, request);
            for (int i = 0; i < missing.size(); i++) {
                LockedArtifact artifact = missing.get(i);
                Sha256.verify(fetched.get(i), artifact.sha256(), artifact.coordinates());
                files.put(artifact, fetched.get(i));
            }
        }
        return lock.artifacts().stream().map(files::get).toList();
    }

    private static List<BootstrapCustomizer> customizers(ClassLoader loader, List<BootstrapCustomizer> extra) {
        try {
            List<BootstrapCustomizer> customizers = new ArrayList<>(ServiceLoader.load(BootstrapCustomizer.class, loader)
                    .stream()
                    .map(ServiceLoader.Provider::get)
                    .toList());
            customizers.addAll(extra);
            customizers.sort(Comparator.comparingInt(BootstrapCustomizer::order));
            return customizers;
        } catch (ServiceConfigurationError e) {
            throw new BootstrapException.Setup("Cannot instantiate a BootstrapCustomizer: " + e.getMessage()
                    + " (customizers may only use the JDK, the Bootstrap API and application classes that do not"
                    + " depend on bootstrap dependencies)", e);
        }
    }

    private static MethodHandle findMain(ClassLoader loader, String mainClassName) {
        Class<?> mainClass;
        try {
            mainClass = Class.forName(mainClassName, false, loader);
        } catch (ClassNotFoundException e) {
            throw new BootstrapException.Setup("Main class " + mainClassName + " not found in "
                    + BootstrapLayout.APP_CLASSES, e);
        }
        if (mainClass.getClassLoader() != loader) {
            LOG.log(System.Logger.Level.WARNING, "{0} was loaded by {1} instead of the application class loader: "
                    + "it cannot see bootstrap dependencies", mainClassName, mainClass.getClassLoader());
        }
        try {
            return MethodHandles.publicLookup().findStatic(mainClass, "main",
                    MethodType.methodType(void.class, String[].class));
        } catch (NoSuchMethodException | IllegalAccessException e) {
            throw new BootstrapException.Setup(mainClassName
                    + " must be public and declare public static void main(String[])", e);
        }
    }

    private static String mainClassName(JarFile jar) throws IOException {
        Manifest manifest = jar.getManifest();
        String name = manifest == null ? null : manifest.getMainAttributes().getValue(BootstrapLayout.MAIN_CLASS_ATTRIBUTE);
        if (name == null || name.isBlank()) {
            throw new BootstrapException.Setup("Missing manifest attribute " + BootstrapLayout.MAIN_CLASS_ATTRIBUTE
                    + ": set bootstrap { mainClass = \"...\" } or application { mainClass = \"...\" }");
        }
        if (!CLASS_NAME.matcher(name.strip()).matches()) {
            throw new BootstrapException.Setup("Invalid " + BootstrapLayout.MAIN_CLASS_ATTRIBUTE + ": " + name);
        }
        return name.strip();
    }

    private static JarIndex index(JarFile jar, String name) throws IOException {
        String content = read(jar, name, false);
        return content == null ? JarIndex.EMPTY : JarIndex.parse(name, LineFormat.lines(content));
    }

    private static String read(JarFile jar, String name, boolean required) throws IOException {
        JarEntry entry = jar.getJarEntry(name);
        if (entry == null) {
            if (required) {
                throw new BootstrapException.Setup(name + " is missing: build the jar with the bootstrapJar task");
            }
            return null;
        }
        try (InputStream in = jar.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, String> properties(String content) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        if (content == null) {
            return result;
        }
        Properties properties = new Properties();
        try (Reader reader = new InputStreamReader(
                new java.io.ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        properties.stringPropertyNames().stream().sorted().forEach(key -> result.put(key, properties.getProperty(key)));
        return result;
    }

    private static Path locateApplicationJar() {
        CodeSource source = Launcher.class.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new BootstrapException.Setup("Cannot locate the application jar");
        }
        try {
            Path path = Path.of(source.getLocation().toURI());
            if (!Files.isRegularFile(path)) {
                throw new BootstrapException.Setup("The launcher must run from a jar built by the bootstrapJar task, not from "
                        + path + " (use the runBootstrap task, or the run task for development)");
            }
            return path;
        } catch (URISyntaxException e) {
            throw new BootstrapException.Setup("Cannot locate the application jar", e);
        }
    }
}
