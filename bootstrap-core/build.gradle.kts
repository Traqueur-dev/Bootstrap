import java.util.Locale

plugins {
    java
    `maven-publish`
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
    withSourcesJar()
    withJavadocJar()
}

dependencies {
    // Maven Resolver 2.x pour la résolution des dépendances (y compris transitives).
    val resolverVersion = "2.0.18"
    // supplier-mvn3 → org.apache.maven.repository.internal.MavenRepositorySystemSupplier : le supplier
    // "Maven-aware" qui câble le model-builder complet (lecture des parent POM + import-BOM). C'est LUI
    // qui permet la résolution transitive réelle (les artefacts à version gérée par BOM — Jetty, Jackson…
    // — étaient sinon silencieusement droppés). Il tire api/spi/impl/util + maven-model-builder.
    implementation("org.apache.maven.resolver:maven-resolver-supplier-mvn3:$resolverVersion")
    // Connector + transports pour télécharger (http/https via Apache HttpClient 5, et file://).
    implementation("org.apache.maven.resolver:maven-resolver-connector-basic:$resolverVersion")
    implementation("org.apache.maven.resolver:maven-resolver-transport-apache:$resolverVersion")
    implementation("org.apache.maven.resolver:maven-resolver-transport-file:$resolverVersion")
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

    publications {
        register<MavenPublication>("groupez${repository}") {
            pom {
                groupId = project.group as String?
                name = project.name
                artifactId = name.get().lowercase()
                version = project.version as String?

                scm {
                    connection = "scm:git:git://github.com/Traqueur-dev/${rootProject.name}.git"
                    developerConnection = "scm:git:ssh://github.com/Traqueur-dev/${rootProject.name}.git"
                    url = "https://github.com/Traqueur-dev/${rootProject.name}/"
                }
            }
            from(components["java"])
        }
    }
}