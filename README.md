# Bootstrap

Ship a small jar, download its dependencies on first launch, verify every byte.

Bootstrap is a Gradle plugin and a tiny launcher (Java 21+). You declare heavy dependencies with
`bootstrap(...)`; Gradle resolves their full transitive closure at build time and writes it to a
lock file with a SHA-256 per artifact. At runtime the launcher downloads what is missing with
Maven Resolver, checks every hash, and calls your ordinary `main` method. No Java agent, no
process restart, no class name in your code.

## Requirements

- Java 21 or newer at build time and at runtime.
- Gradle 8.4 or newer (the plugin uses configuration roles; tested with Gradle 8.13 and the
  configuration cache).

## Quick start

```kotlin
// build.gradle.kts
plugins {
    java
    application
    id("fr.traqueur.bootstrap") version "2.0.0"
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("com.google.code.gson:gson:2.11.0")   // embedded in the jar
    bootstrap("net.dv8tion:JDA:6.1.2")                     // downloaded on first launch
}

application {
    mainClass = "com.example.App"   // a plain public static void main(String[])
}
```

```java
public final class App {
    public static void main(String[] args) throws Exception {
        JDA jda = JDABuilder.createDefault(args[0]).build();   // JDA types used directly
    }
}
```

```bash
./gradlew bootstrapJar                       # build/libs/<name>-<version>-bootstrap.jar
java -jar build/libs/app-1.0-bootstrap.jar TOKEN
```

## How it works

```
app-bootstrap.jar
├─ META-INF/MANIFEST.MF            Main-Class: fr.traqueur.bootstrap.launcher.Launcher
│                                  Bootstrap-Main-Class: com.example.App
├─ fr/traqueur/bootstrap/**        launcher + API (JDK only): the only classes the JVM sees
├─ META-INF/bootstrap/
│   ├─ dependencies.lock           repositories + locked artifacts with SHA-256
│   ├─ config.properties           defaults from bootstrap { }
│   ├─ lib.index                   SHA-256 of BOOTSTRAP-INF/lib/*.jar
│   └─ resolver.index              SHA-256 of BOOTSTRAP-INF/resolver/*.jar
├─ BOOTSTRAP-INF/classes/**        your application, invisible to the JVM class path
├─ BOOTSTRAP-INF/lib/*.jar         your implementation dependencies
└─ BOOTSTRAP-INF/resolver/*.jar    Maven Resolver, used only when something must be downloaded
```

At startup the launcher:

1. reads the lock file, the embedded configuration and `Bootstrap-Main-Class`;
2. creates the application class loader with `BOOTSTRAP-INF/classes` only and runs your
   `BootstrapCustomizer`s;
3. applies the operator configuration (file next to the jar, environment, `-D` flags);
4. extracts and verifies the embedded libraries;
5. checks the cache: if every locked artifact is there with the right SHA-256, it goes straight to
   step 7, without loading Maven Resolver and without any network access;
6. otherwise extracts Maven Resolver into its own class loader, a sibling of the application loader
   that never shares classes with it, downloads the missing artifacts, verifies them and closes
   the resolver loader;
7. adds every jar to the application class loader, sets the thread context class loader and
   invokes your `main` method.

Because your classes are never on the JVM class path, they are loaded once, by one class loader:
no `ClassCastException` between copies, no child-first tricks, and your application keeps a normal
`main` method.

## Jar size

Measured on this repository (version 2.0.0), sizes as written on disk:

| Application | Classic fat jar | Bootstrap jar | Downloaded on first launch |
|---|---|---|---|
| [`example/`](example/): Discord bot, JDA 6.1.2 + slf4j-simple (22 artifacts) | 19.0 MB | 3.8 MB | 19.1 MB |
| Larger app: JDA, Hibernate ORM 6.6, PostgreSQL driver, HikariCP, Guava, Caffeine, Jackson, Logback (48 artifacts) | 44.1 MB | 3.8 MB | 44.6 MB |

What is inside the Bootstrap jar:

| Part | Size |
|---|---|
| Maven Resolver and its dependencies (`BOOTSTRAP-INF/resolver`) | 3.6 MB |
| Launcher + API (root) | 56 KB |
| Application classes, metadata | your code + a few KB |

The Bootstrap jar size is almost constant: about 3.7 MB plus your own code and `implementation`
dependencies, however many `bootstrap(...)` dependencies you declare. Maven Resolver accounts for
nearly all of it.

Startup, larger app above, same machine:

| Run | Time |
|---|---|
| First launch (48 downloads, depends on the network) | 22 s |
| Next launches (cache verified, no network) | 0.34 s |
| Same app on a plain class path, without Bootstrap | 0.08 s |

The overhead of a warm start is mostly the SHA-256 of every cached jar (44 MB here), checked on
each start.

Jars stay intact in the cache, unlike a fat jar that merges them: per-jar manifests, signatures
and service files keep working (in the merged fat jar of the larger app, Hibernate can no longer
read its own version from its manifest).

## Gradle configuration

```kotlin
bootstrap {
    mainClass = "com.example.App"              // default: application.mainClass
    customizer("com.example.MyBootstrap")      // registered in META-INF/services
    cacheDir = "\${app.dir}/libs"              // placeholders resolved at runtime
    connectTimeout = Duration.ofSeconds(10)
    requestTimeout = Duration.ofMinutes(1)
    offline = false
    mirror("*", "https://nexus.example.org/repository/maven-public/")

    // Only when repositories are declared in settings.gradle.kts (projects cannot see them):
    repository("central", "https://repo.maven.apache.org/maven2/")
}
```

| Task | What it does |
|---|---|
| `bootstrapJar` | builds `<name>-<version>-bootstrap.jar` (runs on `assemble`) |
| `runBootstrap` | runs that jar through the launcher, exactly as in production |
| `run` | development: runs your `main` directly, bootstrap dependencies on the class path |
| `generateBootstrapFiles` | writes the lock file, indexes and configuration |

`bootstrap(...)` dependencies are on the compile and test class paths. They are resolved together
with your `implementation` dependencies, so embedded and downloaded jars never disagree on versions;
whatever is already embedded is not downloaded. Only `https` and `file` repositories are accepted,
and `mavenLocal()` is never written to the lock file.

## Runtime configuration

Layers, from the highest priority to the lowest:

| Priority | Source | Example |
|---|---|---|
| 1 | system properties | `-Dbootstrap.cache.dir=/data/cache` |
| 2 | environment | `BOOTSTRAP_CACHE_DIR`, `BOOTSTRAP_OFFLINE`, `BOOTSTRAP_REPO_CENTRAL_PASSWORD` |
| 3 | `bootstrap.properties` next to the jar | `cache.dir=/data/cache` |
| 4 | `BootstrapCustomizer`s | `spec.cacheDir(...)` |
| 5 | `bootstrap { }` in the build | `cacheDir = "\${app.dir}/libs"` |
| 6 | defaults | `~/.cache/bootstrap` (`%LOCALAPPDATA%\bootstrap\cache` on Windows), 10 s / 1 min |

| Key (`bootstrap.properties`; `-Dbootstrap.<key>`) | Environment | Meaning |
|---|---|---|
| `cache.dir` | `BOOTSTRAP_CACHE_DIR` | cache directory; relative paths are resolved against the jar directory |
| `offline` | `BOOTSTRAP_OFFLINE` | never contact a repository |
| `connect.timeout`, `request.timeout` | `BOOTSTRAP_CONNECT_TIMEOUT`, `BOOTSTRAP_REQUEST_TIMEOUT` | `500ms`, `10s`, `2m` or ISO-8601 |
| `mirror.<id>`, `mirror.*` | `BOOTSTRAP_MIRROR_<ID>`, `BOOTSTRAP_MIRROR` | mirror URL for one or all repositories |
| `repo.<id>.username`, `repo.<id>.password` | `BOOTSTRAP_REPO_<ID>_USERNAME`, `BOOTSTRAP_REPO_<ID>_PASSWORD` | credentials |

Placeholders: `${app.dir}`, `${env:NAME}`, `${any.system.property}` such as `${user.home}`.
`<ID>` is the repository id upper-cased, with `.` and `-` replaced by `_`. Repository ids are
printed by `generateBootstrapFiles`: `central` for Maven Central, the repository name when you set
one (`maven { name = "nexus"; url = ... }`), the host name otherwise.

Credentials are refused in the build configuration: they would end up in the jar.

## Customizers

A `BootstrapCustomizer` runs before anything is downloaded, in the application class loader. Use
it for a splash screen, a mirror chosen per environment, credentials from a vault, a corporate
proxy, or a retry policy.

```java
public final class MyBootstrap implements BootstrapCustomizer {
    @Override
    public void customize(BootstrapSpec spec) {
        AtomicInteger failures = new AtomicInteger();
        spec.cacheDir(spec.appDir().resolve("libs"))
            .repositories(r -> r
                .mirror("central", URI.create("https://nexus.example.org/repository/maven-public/"))
                .credentials("central", Credentials.fromEnv("NEXUS_USER", "NEXUS_TOKEN")))
            .listener(new BootstrapListener() {
                @Override public void onProgress(Progress p) { splash.progress(p.fraction()); }
                @Override public void onReady() { splash.close(); }
            })
            .beforeLaunch(context -> System.setProperty("app.cache", context.config().cacheDir().toString()))
            .onFailure(error -> switch (error) {
                case BootstrapException.Resolution r when failures.incrementAndGet() < 3 ->
                        new Recovery.Retry(Duration.ofSeconds(5));
                default -> new Recovery.Exit(2);
            });
    }
}
```

Rules:

- a customizer may only use the JDK, the Bootstrap API and application classes that do not depend
  on `bootstrap(...)` dependencies or embedded libraries: they are not on the class path yet;
- customizers cannot add dependencies: the lock file is the only source, so that every artifact
  stays pinned to its SHA-256;
- the operator layers (file, environment, `-D`) override customizers;
- several customizers run in `order()` order (lower first).

## Security

- Every downloaded jar is checked against the SHA-256 that Gradle resolved at build time, at
  download and on every start; a mismatching cached file is deleted and fetched again.
- Embedded jars (`lib`, `resolver`) are verified the same way before being used.
- Remote checksums are enforced by Maven Resolver (`fail` policy); snapshots are disabled.
- Only `https` and `file` repositories; URLs with credentials are rejected at build and at runtime.
- Coordinates and file names are validated, which prevents path traversal in the cache.
- For the strongest guarantee, enable [Gradle dependency verification](https://docs.gradle.org/current/userguide/dependency_verification.html):
  the hashes written to the lock file are then the ones Gradle verified.

## Cache

```
<cache.dir>/
├─ repository/                 Maven layout: downloaded artifacts (shared by every app using this cache)
└─ embedded/<sha256>/<name>    jars extracted from BOOTSTRAP-INF/lib and BOOTSTRAP-INF/resolver
```

Several processes can share a cache: downloads use cross-process file locks and extractions are
written to a temporary file, verified, then moved atomically. Deleting the cache is always safe:
it is rebuilt on the next launch. To pre-fill it for an offline machine, run the application once
with the same `cache.dir` on a connected machine and copy the directory.

## Logging

The launcher logs through `System.Logger` (logger `fr.traqueur.bootstrap`), so by default through
`java.util.logging`: one INFO line per download, warnings for retries and corrupted files. Maven
Resolver logs go to the same place. To change the level, use a `logging.properties`
(`-Djava.util.logging.config.file=...`) or install a `System.LoggerFinder`. Use a
`BootstrapListener` for your own progress display.

## Modules

| Module | Content | Dependencies |
|---|---|---|
| `bootstrap-api` | `BootstrapCustomizer`, `BootstrapSpec`, `BootstrapListener`, `BootstrapException`, `Recovery`, SPI | JDK |
| `bootstrap-launcher` | `Launcher`, class loaders, configuration, lock, verification | JDK + api |
| `bootstrap-resolver` | `ArtifactFetcher` on Maven Resolver 2.x | Maven Resolver |
| `bootstrap-gradle` | the `fr.traqueur.bootstrap` plugin | Gradle API |

## Limits

- The `-bootstrap` jar is an application, not a library (the regular `jar` is still produced).
- Tools that scan `java.class.path` do not see the application classes.
- The application is not a JPMS module; multi-release classes in `BOOTSTRAP-INF/classes` are not
  supported.
- `bootstrap(...)` accepts external modules only; their files must follow the Maven naming
  `artifactId-version[-classifier].extension`.

## Migrating from 1.x

| 1.x | 2.0 |
|---|---|
| `implementation(project(":bootstrap-core"))` | nothing: the plugin adds the API as `compileOnly` |
| `BootstrapLoader.bootstrap(args, "com.example.App")` | `application { mainClass = "com.example.App" }` and a normal `main` |
| `BootstrapApplication.start(args)` | `public static void main(String[] args)` |
| `BootstrapEntrypoint` / `LoaderContext` | `BootstrapCustomizer` (`beforeLaunch`, `listener`, `onFailure`) |
| `-Dbootstraploader.cache.dir`, `BOOTSTRAP_LOADER_CACHE_DIR` | `-Dbootstrap.cache.dir`, `BOOTSTRAP_CACHE_DIR` |
| `jar` task with a fat jar | `bootstrapJar` |

See [`example/`](example/) for a Discord bot.

## Building from source

```bash
./gradlew build                      # modules, tests, example
./gradlew :example:runBootstrap      # runs the example through the launcher
./gradlew publishToMavenLocal        # bootstrap-api, -launcher, -resolver in ~/.m2
```

The plugin is an included build (`bootstrap-gradle/`); the example substitutes the published
runtime modules with the projects of this build.
