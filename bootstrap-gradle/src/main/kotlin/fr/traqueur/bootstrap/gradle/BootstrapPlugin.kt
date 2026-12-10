package fr.traqueur.bootstrap.gradle

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.attributes.AttributeContainer
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.model.ObjectFactory
import org.gradle.api.plugins.JavaApplication
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.jvm.tasks.Jar
import java.util.Properties
import javax.inject.Inject

/**
 * Gradle plugin `fr.traqueur.bootstrap`.
 *
 * - `bootstrap(...)` dependencies are compiled against but not packaged: Gradle resolves their full
 *   transitive closure, and the plugin writes it to a lock file with a SHA-256 per artifact;
 * - `bootstrapJar` builds `<name>-bootstrap.jar`: the launcher and the API at the root (the only
 *   classes the JVM sees), the application under `BOOTSTRAP-INF/classes`, its `implementation`
 *   dependencies under `BOOTSTRAP-INF/lib`;
 * - `runBootstrap` runs that jar; `run` (application plugin) runs the application directly with the
 *   bootstrap dependencies on the class path, for fast development.
 */
abstract class BootstrapPlugin @Inject constructor(
    private val archives: ArchiveOperations,
    private val objects: ObjectFactory,
) : Plugin<Project> {

    override fun apply(project: Project) {
        val extension = project.extensions.create("bootstrap", BootstrapExtension::class.java)
        extension.version.convention(pluginVersion())
        val bootstrap = project.configurations.dependencyScope(BOOTSTRAP)

        project.pluginManager.withPlugin("java") {
            configureJava(project, extension, bootstrap.get())
        }
    }

    private fun configureJava(project: Project, extension: BootstrapExtension, bootstrap: Configuration) {
        val configurations = project.configurations
        val bootstrapDependency = { module: String -> extension.version.map { "$BOOTSTRAP_GROUP:$module:$it" } }

        // Compile (and test) against the bootstrap dependencies and the API, without packaging them.
        val bootstrapApi = configurations.dependencyScope("bootstrapApi") {
            this.dependencies.addLater(bootstrapDependency("bootstrap-api").map { project.dependencies.create(it) })
        }
        configurations.named("compileOnly") { extendsFrom(bootstrap, bootstrapApi.get()) }
        configurations.named("testImplementation") { extendsFrom(bootstrap, bootstrapApi.get()) }

        // Unified runtime graph: application dependencies + bootstrap dependencies, resolved together
        // so that what is embedded and what is downloaded never disagree on versions.
        val bootstrapRuntime = configurations.resolvable("bootstrapRuntimeClasspath") {
            extendsFrom(configurations.getByName("implementation"), configurations.getByName("runtimeOnly"), bootstrap)
            attributes { runtimeJars(objects) }
        }
        val runtimeClasspath = configurations.getByName("runtimeClasspath")
        runtimeClasspath.shouldResolveConsistentlyWith(bootstrapRuntime.get())

        val launcherClasspath = configurations.resolvable("bootstrapLauncherClasspath") {
            this.dependencies.addLater(bootstrapDependency("bootstrap-launcher").map { project.dependencies.create(it) })
            attributes { runtimeJars(objects) }
        }

        val resolvedModules = bootstrapRuntime.flatMap { it.incoming.artifacts.resolvedArtifacts }.map { results ->
            results.mapNotNull { result ->
                val id = result.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
                ResolvedModuleFile(id.group, id.module, id.version, result.file)
            }
        }
        val embedded = runtimeClasspath.incoming.artifacts.resolvedArtifacts.map { results ->
            results.mapNotNull { result ->
                (result.id.componentIdentifier as? ModuleComponentIdentifier)?.let { "${it.group}:${it.module}" }
            }.toSet()
        }

        val explicitRepositories = extension.repositories
        val projectRepositories = project.repositories
        val generate = project.tasks.register("generateBootstrapFiles", GenerateBootstrapFilesTask::class.java) {
            group = "build"
            description = "Generates the bootstrap lock file, indexes and configuration"
            resolvedArtifacts.set(resolvedModules)
            embeddedModules.set(embedded)
            repositories.set(project.provider {
                val explicit = explicitRepositories.get()
                if (explicit.isNotEmpty()) {
                    explicit.map { (name, url) -> DeclaredRepository(name, url) }
                } else {
                    projectRepositories.withType(MavenArtifactRepository::class.java)
                        .filterNot { it.url.scheme == "file" && it.url.path.trimEnd('/').endsWith(".m2/repository") }
                        .map { DeclaredRepository(it.name, it.url.toString()) }
                }
            })
            configuration.set(project.provider {
                buildMap {
                    extension.cacheDir.orNull?.let { put("cache.dir", it) }
                    extension.offline.orNull?.let { put("offline", it.toString()) }
                    extension.connectTimeout.orNull?.let { put("connect.timeout", it.toString()) }
                    extension.requestTimeout.orNull?.let { put("request.timeout", it.toString()) }
                    extension.mirrors.get().forEach { (id, url) -> put("mirror.$id", url) }
                }
            })
            customizers.set(extension.customizers)
            libJars.from(runtimeClasspath)
            outputDirectory.set(project.layout.buildDirectory.dir("generated/bootstrap"))
        }

        project.pluginManager.withPlugin("application") {
            val application = project.extensions.getByType(JavaApplication::class.java)
            extension.mainClass.convention(application.mainClass)
            // Development: run the real main directly, bootstrap dependencies on the class path.
            project.tasks.named("run", JavaExec::class.java) {
                classpath(bootstrapRuntime, launcherClasspath)
            }
        }

        val sourceSets = project.extensions.getByType(SourceSetContainer::class.java)
        val mainClass = extension.mainClass
        val validate = project.tasks.register("validateBootstrap", ValidateBootstrapTask::class.java) {
            group = "verification"
            description = "Checks the main class and the customizers before they are packaged"
            classesDirs.from(sourceSets.getByName("main").output.classesDirs)
            resolvedArtifacts.set(resolvedModules)
            embeddedModules.set(embedded)
            this.mainClass.set(mainClass.orElse(""))
            customizers.set(extension.customizers)
            report.set(project.layout.buildDirectory.file("bootstrap/validation.txt"))
        }
        project.tasks.named("check") { dependsOn(validate) }
        val runtimeVersion = extension.version
        // Local copy: a lambda capturing the plugin instance would not be configuration-cache compatible.
        val archives = this.archives
        val bootstrapJar = project.tasks.register("bootstrapJar", Jar::class.java) {
            group = "build"
            description = "Assembles the application jar with its launcher, embedded libraries and dependency lock"
            archiveClassifier.set("bootstrap")
            duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.EXCLUDE
            dependsOn(validate)

            // Root: launcher + API, the only classes on the JVM class path.
            from(launcherClasspath.flatMap { it.elements }.map { files -> files.map { archives.zipTree(it.asFile) } }) {
                exclude("META-INF/MANIFEST.MF", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/*.EC",
                    "module-info.class", "META-INF/versions/**")
            }
            from(generate.flatMap { it.outputDirectory.dir("root") })
            into("BOOTSTRAP-INF/classes") {
                from(sourceSets.getByName("main").output)
                from(generate.flatMap { it.outputDirectory.dir("app") })
            }
            into("BOOTSTRAP-INF/lib") { from(runtimeClasspath) }

            inputs.property("bootstrapMainClass", mainClass.orElse(""))
            manifest.attributes(
                mapOf(
                    "Main-Class" to LAUNCHER_CLASS,
                    "Bootstrap-Version" to runtimeVersion.get(),
                )
            )
            doFirst {
                val main = mainClass.orNull
                if (main.isNullOrBlank()) {
                    throw GradleException(
                        "No main class: set bootstrap { mainClass = \"...\" } or application { mainClass = \"...\" }"
                    )
                }
                (this as Jar).manifest.attributes(mapOf("Bootstrap-Main-Class" to main))
            }
        }
        project.tasks.named("assemble") { dependsOn(bootstrapJar) }

        project.tasks.register("runBootstrap", JavaExec::class.java) {
            group = "application"
            description = "Runs the bootstrap jar, exactly as in production"
            classpath(bootstrapJar)
            this.mainClass.set(LAUNCHER_CLASS)
            workingDir = project.layout.projectDirectory.asFile
        }
    }

    private fun AttributeContainer.runtimeJars(objects: ObjectFactory) {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements::class.java, LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
        attribute(
            TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE,
            objects.named(TargetJvmEnvironment::class.java, TargetJvmEnvironment.STANDARD_JVM)
        )
    }

    private fun pluginVersion(): String {
        val properties = Properties()
        BootstrapPlugin::class.java.getResourceAsStream("plugin.properties")?.use { properties.load(it) }
        return properties.getProperty("version") ?: throw GradleException("Bootstrap plugin version is missing")
    }

    private companion object {
        const val BOOTSTRAP = "bootstrap"
        const val BOOTSTRAP_GROUP = "fr.traqueur.bootstrap"
        const val LAUNCHER_CLASS = "fr.traqueur.bootstrap.launcher.Launcher"
    }
}
