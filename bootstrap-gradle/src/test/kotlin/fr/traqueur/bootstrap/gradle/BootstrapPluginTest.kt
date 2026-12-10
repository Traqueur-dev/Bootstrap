package fr.traqueur.bootstrap.gradle

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.jar.JarFile

class BootstrapPluginTest {

    @TempDir
    lateinit var project: File

    // ---------------------------------------------------------------- packaging and lock

    @Test
    fun `lock holds the transitive closure of bootstrap dependencies but not embedded ones`() {
        setUpProject()

        build("bootstrapJar")

        val lock = File(project, "build/generated/bootstrap/root/META-INF/bootstrap/dependencies.lock").readLines()
        assertEquals("format 1", lock.first { !it.startsWith("#") })
        assertTrue(lock.any { it.startsWith("repo test file:") }, lock.toString())
        val heavy = TestRepository.jar("com.example", "heavy", "1.0")
        val transitive = TestRepository.jar("com.example", "transitive", "1.0")
        assertEquals(
            listOf(
                "artifact com.example:heavy:jar:1.0 ${TestRepository.sha256(heavy)}",
                "artifact com.example:transitive:jar:1.0 ${TestRepository.sha256(transitive)}",
            ),
            lock.filter { it.startsWith("artifact ") },
        )
    }

    @Test
    fun `bootstrap jar hides the application behind the launcher`() {
        setUpProject()

        build("bootstrapJar")

        JarFile(File(project, "build/libs/app-bootstrap.jar")).use { jar ->
            val attributes = jar.manifest.mainAttributes
            assertEquals("fr.traqueur.bootstrap.launcher.Launcher", attributes.getValue("Main-Class"))
            assertEquals("app.Main", attributes.getValue("Bootstrap-Main-Class"))
            assertEquals(TestRepository.version, attributes.getValue("Bootstrap-Version"))
            assertNotNull(jar.getEntry("fr/traqueur/bootstrap/launcher/Launcher.class"))
            assertNotNull(jar.getEntry("fr/traqueur/bootstrap/api/BootstrapCustomizer.class"))
            assertNotNull(jar.getEntry("BOOTSTRAP-INF/classes/app/Main.class"))
            assertNull(jar.getEntry("app/Main.class"), "application classes are not on the JVM class path")
            assertNotNull(jar.getEntry("BOOTSTRAP-INF/lib/light-1.0.jar"), "implementation dependency embedded")
            assertNull(jar.getEntry("BOOTSTRAP-INF/lib/heavy-1.0.jar"), "bootstrap dependency not embedded")
            assertNull(jar.getEntry("com/example/heavy/Heavy.class"))
            val libIndex = jar.getInputStream(jar.getEntry("META-INF/bootstrap/lib.index")).reader().readText()
            assertTrue(libIndex.contains("jar ${TestRepository.sha256(TestRepository.jar("com.example", "light", "1.0"))} light-1.0.jar"))
        }
    }

    @Test
    fun `built jar downloads its dependencies and starts the application`() {
        setUpProject()
        build("bootstrapJar")
        val cache = File(project, "runtime-cache")

        val output = runJar(File(project, "build/libs/app-bootstrap.jar"), cache, "hello")

        assertTrue(output.contains("app: heavy+deep light [hello]"), output)
        assertTrue(File(cache, "repository/com/example/heavy/1.0/heavy-1.0.jar").isFile)
        assertTrue(File(cache, "repository/com/example/transitive/1.0/transitive-1.0.jar").isFile)
    }

    @Test
    fun `configuration cache is reused`() {
        setUpProject(customizer = VALID_CUSTOMIZER)

        val first = build("bootstrapJar", "--configuration-cache")
        assertTrue(first.output.contains("Configuration cache entry stored"), first.output)

        val second = build("bootstrapJar", "--configuration-cache")
        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":bootstrapJar")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":validateBootstrap")?.outcome)
    }

    @Test
    fun `bootstrap configuration is written to the jar`() {
        setUpProject(extra = """
            bootstrap {
                cacheDir = "\${'$'}{app.dir}/libs"
                connectTimeout = Duration.ofSeconds(7)
                mirror("*", "https://mirror.example.com/maven2/")
            }
        """)

        build("bootstrapJar")

        val config = File(project, "build/generated/bootstrap/root/META-INF/bootstrap/config.properties").readText()
        assertTrue(config.contains("cache.dir=\${app.dir}/libs"), config)
        assertTrue(config.contains("connect.timeout=PT7S"), config)
        assertTrue(config.contains("mirror.*=https\\://mirror.example.com/maven2/") ||
            config.contains("mirror.*=https://mirror.example.com/maven2/"), config)
    }

    @Test
    fun `plain http repositories are rejected`() {
        setUpProject(extraRepositories = """
            maven {
                name = "insecure"
                url = uri("http://repo.example.com/maven2/")
                isAllowInsecureProtocol = true
            }
        """)

        val result = buildAndFail("bootstrapJar")

        assertTrue(result.output.contains("Repository insecure (http://repo.example.com/maven2/) is not https"), result.output)
    }

    @Test
    fun `run task starts the real main with bootstrap dependencies on the class path`() {
        setUpProject()

        val result = build("run", "--args=dev")

        assertTrue(result.output.contains("app: heavy+deep light [dev]"), result.output)
    }

    // ---------------------------------------------------------------- validation: main class

    @Test
    fun `unknown main class fails the build with a suggestion`() {
        setUpProject(mainClass = "Main")

        val result = buildAndFail("bootstrapJar")

        assertTrue(result.output.contains("Main class Main not found in the project classes or its dependencies " +
            "(did you mean app.Main?)"), result.output)
    }

    @Test
    fun `main method must be public static`() {
        setUpProject(mainSource = """
            package app;
            public class Main {
                public void main(String[] args) { }
            }
        """)

        val result = buildAndFail("validateBootstrap")

        assertTrue(result.output.contains("app.Main.main(String[]) must be public static"), result.output)
    }

    @Test
    fun `validation is part of check`() {
        setUpProject(mainClass = "app.Missing")

        val result = buildAndFail("check")

        assertTrue(result.output.contains("Main class app.Missing not found"), result.output)
    }

    // ---------------------------------------------------------------- validation: customizers

    @Test
    fun `valid customizer is registered as a service`() {
        setUpProject(customizer = VALID_CUSTOMIZER)

        build("bootstrapJar")

        JarFile(File(project, "build/libs/app-bootstrap.jar")).use { jar ->
            val services = jar.getEntry("BOOTSTRAP-INF/classes/META-INF/services/fr.traqueur.bootstrap.api.BootstrapCustomizer")
            assertNotNull(services)
            assertEquals("app.Setup", jar.getInputStream(services).reader().readText().trim())
        }
        val output = runJar(File(project, "build/libs/app-bootstrap.jar"), File(project, "runtime-cache"))
        assertTrue(output.contains("customizer before app.Main"), output)
    }

    @Test
    fun `customizer using a bootstrap dependency fails the build`() {
        setUpProject(customizer = """
            package app;
            public class Setup implements fr.traqueur.bootstrap.api.BootstrapCustomizer {
                @Override public void customize(fr.traqueur.bootstrap.api.BootstrapSpec spec) {
                    System.out.println(com.example.heavy.Heavy.name());
                }
            }
        """)

        val result = buildAndFail("bootstrapJar")

        assertTrue(result.output.contains("Customizer app.Setup uses com.example.heavy.Heavy from the bootstrap " +
            "dependency com.example:heavy:1.0, which is not available yet when customizers run"), result.output)
    }

    @Test
    fun `customizer using an implementation dependency fails the build`() {
        setUpProject(customizer = """
            package app;
            public class Setup implements fr.traqueur.bootstrap.api.BootstrapCustomizer {
                @Override public void customize(fr.traqueur.bootstrap.api.BootstrapSpec spec) {
                    System.out.println(com.example.light.Light.name());
                }
            }
        """)

        val result = buildAndFail("bootstrapJar")

        assertTrue(result.output.contains("uses com.example.light.Light from the implementation dependency " +
            "com.example:light:1.0"), result.output)
    }

    @Test
    fun `library reached through another project class is a warning`() {
        setUpProject(
            customizer = """
                package app;
                public class Setup implements fr.traqueur.bootstrap.api.BootstrapCustomizer {
                    @Override public void customize(fr.traqueur.bootstrap.api.BootstrapSpec spec) {
                        if (spec == null) Helper.run();
                    }
                }
            """,
            otherSources = mapOf("app/Helper.java" to """
                package app;
                class Helper {
                    static void run() { System.out.println(com.example.heavy.Heavy.name()); }
                }
            """),
        )

        val result = build("bootstrapJar")

        assertTrue(result.output.contains("Bootstrap: customizer app.Setup can reach com.example.heavy.Heavy from the " +
            "bootstrap dependency com.example:heavy:1.0 through app.Helper"), result.output)
    }

    @Test
    fun `customizer must implement the interface and be instantiable`() {
        setUpProject(
            customizers = listOf("app.NotACustomizer", "app.NoConstructor", "app.Nowhere"),
            otherSources = mapOf(
                "app/NotACustomizer.java" to "package app; public class NotACustomizer { }",
                "app/NoConstructor.java" to """
                    package app;
                    public class NoConstructor implements fr.traqueur.bootstrap.api.BootstrapCustomizer {
                        public NoConstructor(String value) { }
                        @Override public void customize(fr.traqueur.bootstrap.api.BootstrapSpec spec) { }
                    }
                """,
            ),
        )

        val result = buildAndFail("validateBootstrap")

        assertTrue(result.output.contains("Customizer app.NotACustomizer does not implement " +
            "fr.traqueur.bootstrap.api.BootstrapCustomizer"), result.output)
        assertTrue(result.output.contains("Customizer app.NoConstructor needs a public no-argument constructor"), result.output)
        assertTrue(result.output.contains("Customizer app.Nowhere not found in the project classes"), result.output)
    }

    @Test
    fun `customizer with a provider method is accepted`() {
        setUpProject(customizer = """
            package app;
            public class Setup implements fr.traqueur.bootstrap.api.BootstrapCustomizer {
                private Setup() { }
                public static Setup provider() { return new Setup(); }
                @Override public void customize(fr.traqueur.bootstrap.api.BootstrapSpec spec) { }
            }
        """)

        build("validateBootstrap")
    }

    // ---------------------------------------------------------------- helpers

    private fun setUpProject(
        mainClass: String = "app.Main",
        mainSource: String = DEFAULT_MAIN,
        customizer: String? = null,
        customizers: List<String> = if (customizer != null) listOf("app.Setup") else emptyList(),
        otherSources: Map<String, String> = emptyMap(),
        extraRepositories: String = "",
        extra: String = "",
    ) {
        File(project, "settings.gradle.kts").writeText("""rootProject.name = "app"""")
        File(project, "gradle.properties").writeText("org.gradle.jvmargs=-Xmx512m\n")
        File(project, "build.gradle.kts").writeText(
            """
            import java.time.Duration

            plugins {
                application
                id("fr.traqueur.bootstrap")
            }

            repositories {
                maven {
                    name = "test"
                    url = uri("${TestRepository.root.toURI()}")
                }
                $extraRepositories
            }

            dependencies {
                bootstrap("com.example:heavy:1.0")
                implementation("com.example:light:1.0")
            }

            application {
                mainClass = "$mainClass"
            }

            bootstrap {
                ${customizers.joinToString("\n") { "customizer(\"$it\")" }}
            }
            $extra
            """.trimIndent()
        )
        val sources = mutableMapOf("app/Main.java" to mainSource)
        customizer?.let { sources["app/Setup.java"] = it }
        sources += otherSources
        sources.forEach { (path, content) ->
            File(project, "src/main/java/$path").apply { parentFile.mkdirs(); writeText(content.trimIndent()) }
        }
    }

    private fun runner(vararg arguments: String): GradleRunner = GradleRunner.create()
        .withProjectDir(project)
        .withPluginClasspath()
        .withArguments(*arguments, "--stacktrace")
        .forwardOutput()
        .apply { System.getProperty("bootstrap.gradleVersion")?.let { withGradleVersion(it) } }

    private fun build(vararg arguments: String): BuildResult = runner(*arguments).build()

    private fun buildAndFail(vararg arguments: String): BuildResult = runner(*arguments).buildAndFail()

    private fun runJar(jar: File, cache: File, vararg arguments: String): String {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(listOf(java, "-Dbootstrap.cache.dir=${cache.path}", "-jar", jar.path) + arguments)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS))
        assertEquals(0, process.exitValue(), output)
        assertFalse(output.contains("Exception"), output)
        return output
    }

    private companion object {
        val DEFAULT_MAIN = """
            package app;
            public class Main {
                public static void main(String[] args) {
                    System.out.println("app: " + com.example.heavy.Heavy.name() + " " + com.example.light.Light.name()
                            + " " + java.util.Arrays.toString(args));
                }
            }
        """

        val VALID_CUSTOMIZER = """
            package app;
            public class Setup implements fr.traqueur.bootstrap.api.BootstrapCustomizer {
                @Override public void customize(fr.traqueur.bootstrap.api.BootstrapSpec spec) {
                    spec.beforeLaunch(context -> System.out.println("customizer before " + context.mainClassName()));
                }
            }
        """
    }
}
