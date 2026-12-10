plugins {
    java
    application
    id("fr.traqueur.bootstrap")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

dependencies {
    // Compiled against, locked with their SHA-256, downloaded on first launch: not in the jar.
    bootstrap("net.dv8tion:JDA:6.1.2")
    bootstrap("org.slf4j:slf4j-simple:2.0.16")
}

application {
    // A plain main method: the plugin points the jar's Main-Class at the launcher
    // and records this class as Bootstrap-Main-Class.
    mainClass = "fr.traqueur.example.DiscordBot"
}

bootstrap {
    customizer("fr.traqueur.example.ExampleCustomizer")
    // Resolved at runtime: the cache sits next to the jar.
    cacheDir = "\${app.dir}/bootstrap-cache"
}

// Inside this repository, use the runtime modules of this build instead of published artifacts.
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        listOf("bootstrap-api", "bootstrap-launcher", "bootstrap-resolver").forEach { module ->
            substitute(module("fr.traqueur.bootstrap:$module")).using(project(":$module"))
        }
    }
}
