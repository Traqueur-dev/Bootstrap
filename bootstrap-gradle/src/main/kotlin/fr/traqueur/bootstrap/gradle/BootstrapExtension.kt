package fr.traqueur.bootstrap.gradle

import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import java.time.Duration

/**
 * Configuration of the Bootstrap plugin.
 *
 * ```kotlin
 * bootstrap {
 *     mainClass = "com.example.App"              // defaults to application.mainClass
 *     customizer("com.example.MyBootstrap")
 *     cacheDir = "\${app.dir}/libs"              // resolved at runtime
 *     connectTimeout = Duration.ofSeconds(10)
 *     mirror("*", "https://nexus.example.org/repository/maven-public/")
 * }
 * ```
 *
 * Credentials are never configured here: they would end up in the jar. Provide them at runtime with
 * environment variables (`BOOTSTRAP_REPO_<ID>_USERNAME` / `_PASSWORD`), `bootstrap.properties`
 * next to the jar, or a `BootstrapCustomizer`.
 */
abstract class BootstrapExtension {

    /** Application class with a `public static void main(String[])`. Defaults to `application.mainClass`. */
    abstract val mainClass: Property<String>

    /** `BootstrapCustomizer` implementations, written to `META-INF/services` of the application. */
    abstract val customizers: ListProperty<String>

    /** Default cache directory. Placeholders `${app.dir}`, `${env:NAME}` and system properties are resolved at runtime. */
    abstract val cacheDir: Property<String>

    /** Default offline mode. */
    abstract val offline: Property<Boolean>

    /** Default connection timeout. */
    abstract val connectTimeout: Property<Duration>

    /** Default request timeout. */
    abstract val requestTimeout: Property<Duration>

    /** Default mirrors by repository id as written in the lock file (`*` for all repositories). */
    abstract val mirrors: MapProperty<String, String>

    /**
     * Repositories written to the lock file. When empty, the Maven repositories of the project are
     * used (`mavenLocal()` excluded). Set them explicitly when repositories are declared in
     * `settings.gradle.kts` (`dependencyResolutionManagement`), which projects cannot see.
     */
    abstract val repositories: MapProperty<String, String>

    /** Version of the Bootstrap runtime modules. Defaults to the plugin version. */
    abstract val version: Property<String>

    /** Registers a `BootstrapCustomizer` implementation. */
    fun customizer(className: String) {
        customizers.add(className)
    }

    /** Adds a default mirror. */
    fun mirror(repositoryId: String, url: String) {
        mirrors.put(repositoryId, url)
    }

    /** Declares a repository for the lock file explicitly. */
    fun repository(id: String, url: String) {
        repositories.put(id, url)
    }
}
