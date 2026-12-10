package fr.traqueur.bootstrap.gradle

import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import java.io.File

/** A module artifact resolved by Gradle, candidate for the lock file. */
class ResolvedModuleFile(
    @get:Input val group: String,
    @get:Input val module: String,
    @get:Input val version: String,
    @get:InputFile @get:PathSensitive(PathSensitivity.NAME_ONLY) val file: File,
) {
    /** `group:module` */
    @get:Input
    val moduleKey: String get() = "$group:$module"
}

/** A Maven repository declared in the build. */
class DeclaredRepository(
    @get:Input val name: String,
    @get:Input val url: String,
)
