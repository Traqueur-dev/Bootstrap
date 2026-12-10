import java.util.Locale

plugins {
    java
}

allprojects {
    repositories {
        mavenCentral()
    }
}

subprojects {
    group = property("group")!!
    version = property("version")!!
}

// Shared setup for the three published runtime modules.
configure(listOf(project(":bootstrap-api"), project(":bootstrap-launcher"))) {
    apply(plugin = "java-library")
    apply(plugin = "maven-publish")

    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion.set(JavaLanguageVersion.of(21))
        withSourcesJar()
        withJavadocJar()
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release.set(21)
    }

    // Published javadoc: every warning is an error, so that none slips back in.
    tasks.withType<Javadoc>().configureEach {
        (options as StandardJavadocDocletOptions).apply {
            encoding = "UTF-8"
            addBooleanOption("Xwerror", true)
        }
    }

    tasks.named<Jar>("jar") {
        manifest.attributes(
            "Automatic-Module-Name" to "fr.traqueur." + project.name.replace("-", "."),
            "Implementation-Version" to project.version.toString()
        )
    }

    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:5.11.4"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    extensions.configure<PublishingExtension> {
        val repository = System.getProperty("repository.name", "snapshots")
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        repositories {
            maven {
                name = "groupez$repository"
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
        publications {
            register<MavenPublication>("groupez$repository") {
                artifactId = project.name.lowercase()
                from(components["java"])
                pom {
                    name.set(project.name)
                    scm {
                        connection.set("scm:git:git://github.com/Traqueur-dev/${rootProject.name}.git")
                        developerConnection.set("scm:git:ssh://github.com/Traqueur-dev/${rootProject.name}.git")
                        url.set("https://github.com/Traqueur-dev/${rootProject.name}/")
                    }
                }
            }
        }
    }
}

tasks.register("publish") {
    dependsOn(":bootstrap-api:publish", ":bootstrap-launcher:publish")
    dependsOn(gradle.includedBuild("bootstrap-gradle").task(":publish"))
}

// The plugin is an included build: `./gradlew build` also builds and tests it.
tasks.named("check") {
    dependsOn(gradle.includedBuild("bootstrap-gradle").task(":check"))
}
tasks.named("build") {
    dependsOn(gradle.includedBuild("bootstrap-gradle").task(":build"))
}
