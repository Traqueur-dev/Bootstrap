package fr.traqueur.bootstrap.gradle

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * A local Maven repository for the functional tests, built once per test JVM:
 *
 * - `fr.traqueur.bootstrap:bootstrap-api` and `bootstrap-launcher`, compiled from the sources of
 *   this repository at the version of the plugin under test;
 * - `com.example:heavy:1.0` (a `bootstrap` dependency) which depends on `com.example:transitive:1.0`;
 * - `com.example:light:1.0`, used as an `implementation` dependency.
 *
 * No network access is needed.
 */
object TestRepository {

    val version: String = System.getProperty("bootstrap.version")

    val root: File by lazy { build() }

    fun jar(group: String, module: String, version: String): File =
        File(root, "${group.replace('.', '/')}/$module/$version/$module-$version.jar")

    fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun build(): File {
        val repository = Files.createTempDirectory("bootstrap-test-repo").toFile()
        val work = Files.createTempDirectory("bootstrap-test-build").toFile()
        val (apiSources, launcherSources) = System.getProperty("bootstrap.sources").split(File.pathSeparator).map(::File)

        val api = compile(work, "api", javaFiles(apiSources), emptyList())
        publish(repository, "fr.traqueur.bootstrap", "bootstrap-api", version, api)
        val launcher = compile(work, "launcher", javaFiles(launcherSources), listOf(api))
        publish(repository, "fr.traqueur.bootstrap", "bootstrap-launcher", version, launcher,
            dependencies = listOf("fr.traqueur.bootstrap:bootstrap-api:$version"))

        val transitive = compile(work, "transitive", sources(work, "transitive", mapOf(
            "com/example/transitive/Deep.java" to """
                package com.example.transitive;
                public final class Deep { public static String name() { return "deep"; } }
            """)), emptyList())
        publish(repository, "com.example", "transitive", "1.0", transitive)

        val heavy = compile(work, "heavy", sources(work, "heavy", mapOf(
            "com/example/heavy/Heavy.java" to """
                package com.example.heavy;
                public final class Heavy {
                    public static String name() { return "heavy+" + com.example.transitive.Deep.name(); }
                }
            """)), listOf(transitive))
        publish(repository, "com.example", "heavy", "1.0", heavy, dependencies = listOf("com.example:transitive:1.0"))

        val light = compile(work, "light", sources(work, "light", mapOf(
            "com/example/light/Light.java" to """
                package com.example.light;
                public final class Light { public static String name() { return "light"; } }
            """)), emptyList())
        publish(repository, "com.example", "light", "1.0", light)

        work.deleteRecursively()
        return repository
    }

    private fun javaFiles(dir: File) = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".java") }.toList()

    private fun sources(work: File, name: String, files: Map<String, String>): List<File> =
        files.map { (path, content) ->
            File(work, "$name-src/$path").apply { parentFile.mkdirs(); writeText(content.trimIndent()) }
        }

    /** Compiles to a directory, returns it. */
    private fun compile(work: File, name: String, sources: List<File>, classpath: List<File>): File {
        val output = File(work, "$name-classes").apply { mkdirs() }
        val compiler = ToolProvider.getSystemJavaCompiler() ?: error("A JDK is required to run these tests")
        val arguments = listOf("--release", "21", "-nowarn", "-d", output.path) +
            (if (classpath.isEmpty()) emptyList() else listOf("-cp", classpath.joinToString(File.pathSeparator))) +
            sources.map { it.path }
        val status = compiler.run(null, null, System.err, *arguments.toTypedArray())
        check(status == 0) { "Compilation of $name failed" }
        return output
    }

    private fun publish(
        repository: File,
        group: String,
        module: String,
        version: String,
        classes: File,
        dependencies: List<String> = emptyList(),
    ) {
        val jar = File(repository, "${group.replace('.', '/')}/$module/$version/$module-$version.jar")
        jar.parentFile.mkdirs()
        JarOutputStream(jar.outputStream()).use { out ->
            classes.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { file ->
                out.putNextEntry(JarEntry(file.relativeTo(classes).invariantSeparatorsPath))
                file.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        val dependencyXml = dependencies.joinToString("") { coordinates ->
            val (g, a, v) = coordinates.split(':')
            "<dependency><groupId>$g</groupId><artifactId>$a</artifactId><version>$v</version></dependency>"
        }
        File(jar.parentFile, "$module-$version.pom").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>$group</groupId>
              <artifactId>$module</artifactId>
              <version>$version</version>
              <dependencies>$dependencyXml</dependencies>
            </project>
            """.trimIndent()
        )
    }
}
