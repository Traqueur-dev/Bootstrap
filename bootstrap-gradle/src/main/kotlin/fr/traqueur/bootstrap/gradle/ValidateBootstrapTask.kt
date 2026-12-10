package fr.traqueur.bootstrap.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/**
 * Checks at build time what the launcher would otherwise only discover at startup:
 *
 * - the main class exists, is public and declares `public static void main(String[])`;
 * - every customizer is a public, concrete class of the project implementing `BootstrapCustomizer`,
 *   with a public no-argument constructor or a public static `provider()` method;
 * - no customizer uses a library: customizers run before the libraries are on the class path
 *   (`bootstrap(...)` dependencies are not downloaded yet, `implementation` ones not extracted yet).
 *   A direct reference from a customizer class is an error; a reference through another class of the
 *   project is reported as a warning, since it only fails if that code path runs.
 *
 * Classes are read as bytes: no user code runs during the build.
 */
@CacheableTask
abstract class ValidateBootstrapTask : DefaultTask() {

    /** Output of the main source set: what goes to `BOOTSTRAP-INF/classes`. */
    @get:Classpath
    abstract val classesDirs: ConfigurableFileCollection

    /** Every module of the unified runtime graph. */
    @get:Nested
    abstract val resolvedArtifacts: ListProperty<ResolvedModuleFile>

    /** `group:module` of the modules embedded in `BOOTSTRAP-INF/lib`. */
    @get:Input
    abstract val embeddedModules: SetProperty<String>

    @get:Input
    abstract val mainClass: Property<String>

    @get:Input
    abstract val customizers: ListProperty<String>

    /** Written when the validation passes, so that the task is up to date afterwards. */
    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun validate() {
        val embedded = embeddedModules.get()
        val roots = classesDirs.files.map { ClassPath.Root(it, "project") } +
            resolvedArtifacts.get().map { artifact ->
                val kind = if (artifact.moduleKey in embedded) "implementation" else "bootstrap"
                ClassPath.Root(artifact.file, "$kind dependency ${artifact.moduleKey}:${artifact.version}")
            }
        val errors = ArrayList<String>()
        val warnings = ArrayList<String>()
        ClassPath(roots).use { classPath ->
            validateMainClass(classPath, errors)
            customizers.get().forEach { validateCustomizer(it, classPath, errors, warnings) }
        }

        warnings.forEach { logger.warn("Bootstrap: $it") }
        if (errors.isNotEmpty()) {
            throw GradleException(
                "Bootstrap validation failed:\n" + errors.joinToString("\n") { "  - $it" }
            )
        }
        report.get().asFile.writeText(
            "main ${mainClass.get()}\n" + customizers.get().joinToString("") { "customizer $it\n" } +
                warnings.joinToString("") { "warning $it\n" }
        )
    }

    private fun validateMainClass(classPath: ClassPath, errors: MutableList<String>) {
        val name = mainClass.orNull?.trim().orEmpty()
        if (name.isEmpty()) {
            errors += "No main class: set bootstrap { mainClass = \"...\" } or application { mainClass = \"...\" }"
            return
        }
        if (!JAVA_NAME.matches(name)) {
            errors += "Main class '$name' is not a valid class name"
            return
        }
        val entry = classPath.find(internal(name))
        if (entry == null) {
            errors += "Main class $name not found in the project classes or its dependencies" + suggestion(name)
            return
        }
        val info = entry.info
        val main = info.method("main", "([Ljava/lang/String;)V")
        when {
            !info.isPublic -> errors += "Main class $name must be public"
            main == null -> errors += "Main class $name has no main(String[]) method" +
                if (info.method("main", "()V") != null) " (instance and no-argument main methods are not supported)" else ""
            !main.isPublic || !main.isStatic -> errors += "$name.main(String[]) must be public static"
        }
    }

    private fun validateCustomizer(
        name: String,
        classPath: ClassPath,
        errors: MutableList<String>,
        warnings: MutableList<String>,
    ) {
        if (!JAVA_NAME.matches(name)) {
            errors += "Customizer '$name' is not a valid class name"
            return
        }
        val entry = classPath.find(internal(name))
        if (entry == null) {
            errors += "Customizer $name not found in the project classes" + suggestion(name)
            return
        }
        if (entry.root.description != "project") {
            errors += "Customizer $name comes from the ${entry.root.description}: customizers run before libraries " +
                "are on the class path, so they must be classes of the project itself"
            return
        }
        val info = entry.info
        when {
            info.isInterface || info.isAbstract -> errors += "Customizer $name must be a concrete class"
            !info.isPublic -> errors += "Customizer $name must be public"
            !implementsCustomizer(info, classPath) -> errors += "Customizer $name does not implement $CUSTOMIZER_NAME"
            !hasProvider(info) -> errors += "Customizer $name needs a public no-argument constructor " +
                "(or a public static provider() method); a nested class must be static"
        }
        checkLibraryReferences(info, classPath, errors, warnings)
    }

    /**
     * Walks the classes of the project reachable from the customizer and reports references to
     * library classes.
     */
    private fun checkLibraryReferences(
        customizer: ClassInfo,
        classPath: ClassPath,
        errors: MutableList<String>,
        warnings: MutableList<String>,
    ) {
        val customizerName = binary(customizer.name)
        val visited = HashSet<String>()
        val queue = ArrayDeque<Pair<ClassInfo, List<String>>>()
        queue += customizer to listOf(customizerName)
        visited += customizer.name
        val reported = HashSet<String>()
        while (queue.isNotEmpty()) {
            val (info, path) = queue.removeFirst()
            for (reference in info.references.sorted()) {
                if (!visited.add(reference) || reference.startsWith(API_PACKAGE)) continue
                val entry = classPath.find(reference) ?: continue // JDK, or not on the runtime class path
                if (entry.root.description == "project") {
                    queue += entry.info to path + binary(reference)
                    continue
                }
                val module = entry.root.description
                if (!reported.add("${path.first()} $module")) continue
                val chain = (path + binary(reference)).joinToString(" -> ")
                if (path.size == 1) {
                    errors += "Customizer $customizerName uses ${binary(reference)} from the $module, which is not " +
                        "available yet when customizers run. Customizers may only use the JDK, the Bootstrap API and " +
                        "classes of the project that do not use libraries ($chain)"
                } else {
                    warnings += "customizer $customizerName can reach ${binary(reference)} from the $module through " +
                        "${binary(path.last())}; it fails at startup if this code runs before the launch ($chain)"
                }
            }
        }
    }

    private fun implementsCustomizer(info: ClassInfo, classPath: ClassPath): Boolean {
        val pending = ArrayDeque(listOf(info))
        val seen = HashSet<String>()
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (!seen.add(current.name)) continue
            if (CUSTOMIZER in current.interfaces) return true
            (current.interfaces + listOfNotNull(current.superName))
                .mapNotNull { classPath.find(it)?.info }
                .forEach { pending += it }
        }
        return false
    }

    private fun hasProvider(info: ClassInfo): Boolean {
        val constructor = info.method("<init>", "()V")
        if (constructor != null && constructor.isPublic) return true
        return info.methods.any { it.name == "provider" && it.isPublic && it.isStatic && it.descriptor.startsWith("()L") }
    }

    /** "Did you mean" from the project classes with the same simple name. */
    private fun suggestion(name: String): String {
        val simple = name.substringAfterLast('.').substringAfterLast('$')
        val candidates = classesDirs.files.filter { it.isDirectory }.flatMap { dir ->
            dir.walkTopDown()
                .filter { it.isFile && it.name == "$simple.class" }
                .map { it.relativeTo(dir).invariantSeparatorsPath.removeSuffix(".class").replace('/', '.') }
                .toList()
        }
        return if (candidates.isEmpty()) "" else " (did you mean ${candidates.joinToString(" or ")}?)"
    }

    private companion object {
        const val CUSTOMIZER = "fr/traqueur/bootstrap/api/BootstrapCustomizer"
        const val CUSTOMIZER_NAME = "fr.traqueur.bootstrap.api.BootstrapCustomizer"
        const val API_PACKAGE = "fr/traqueur/bootstrap/api/"
        val JAVA_NAME = Regex("[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*(\\.[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*)*")

        fun internal(binaryName: String) = binaryName.trim().replace('.', '/')
        fun binary(internalName: String) = internalName.replace('/', '.')
    }
}
