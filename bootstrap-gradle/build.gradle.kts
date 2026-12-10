import java.util.Locale
import java.util.Properties

plugins {
    `kotlin-dsl`
    `java-gradle-plugin`
    `maven-publish`
}

val parentPropsFile = file("../gradle.properties")
val parentProps = Properties().apply {
    if (parentPropsFile.exists()) {
        parentPropsFile.inputStream().use { load(it) }
    }
}

group = parentProps.getProperty("group")!!
version = parentProps.getProperty("version")!!

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(gradleApi())
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // The tests compile bootstrap-api and bootstrap-launcher from these sources into a local Maven repository.
    val runtimeSources = listOf("../bootstrap-api/src/main/java", "../bootstrap-launcher/src/main/java")
    runtimeSources.forEach { inputs.dir(it).withPathSensitivity(PathSensitivity.RELATIVE) }
    systemProperty("bootstrap.sources", runtimeSources.joinToString(File.pathSeparator) { file(it).absolutePath })
    systemProperty("bootstrap.version", project.version.toString())
    // ./gradlew :bootstrap-gradle:test -PtestGradleVersion=8.13 runs the functional tests on another Gradle version.
    providers.gradleProperty("testGradleVersion").orNull?.let { systemProperty("bootstrap.gradleVersion", it) }
    maxHeapSize = "512m"
}

// The plugin adds bootstrap-api/launcher at its own version: expose it as a resource.
tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("**/plugin.properties") {
        expand("version" to pluginVersion)
    }
}

gradlePlugin {
    plugins {
        create("bootstrapLoader") {
            id = "fr.traqueur.bootstrap"
            implementationClass = "fr.traqueur.bootstrap.gradle.BootstrapPlugin"
            displayName = "Bootstrap"
            description = "Packages an application whose dependencies are downloaded and verified at first launch"
        }
    }
}

publishing {
    var repository = System.getProperty("repository.name", "snapshots").replaceFirstChar { if (it.isLowerCase()) it.titlecase(
        Locale.getDefault()) else it.toString() }
    repositories {
        maven {
            name = "groupez${repository}"
            url = uri("https://repo.groupez.dev/${repository.lowercase()}")
            credentials {
                username = findProperty("${name}Username") as String? ?: System.getenv("MAVEN_USERNAME")
                password = findProperty("${name}Password") as String? ?: System.getenv("MAVEN_PASSWORD")
            }
            authentication {
                create<BasicAuthentication>("basic")
            }
        }
    }
}

afterEvaluate {
    publishing {
        publications {
            // Configure only the main plugin publication, not the marker
            named<MavenPublication>("pluginMaven") {
                groupId = project.group.toString()
                artifactId = project.name.lowercase()
                version = project.version.toString()

                pom {
                    scm {
                        connection = "scm:git:git://github.com/Traqueur-dev/${rootProject.name}.git"
                        developerConnection = "scm:git:ssh://github.com/Traqueur-dev/${rootProject.name}.git"
                        url = "https://github.com/Traqueur-dev/${rootProject.name}/"
                    }
                }
            }
        }
    }
}