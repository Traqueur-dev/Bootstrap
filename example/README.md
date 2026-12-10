# Discord bot example

A JDA bot packaged with Bootstrap: JDA and SLF4J are compiled against, locked with their SHA-256 and
downloaded on first launch, next to the jar (`bootstrap-cache/`).

```bash
# Development: runs DiscordBot directly, dependencies on the class path
./gradlew :example:run --args="YOUR_TOKEN"

# Production path: builds example/build/libs/example-2.0.0-bootstrap.jar and runs it through the launcher
./gradlew :example:runBootstrap --args="YOUR_TOKEN"
java -jar example/build/libs/example-2.0.0-bootstrap.jar YOUR_TOKEN
```

- `DiscordBot` is a plain application with a `main` method.
- `ExampleCustomizer` shows progress, retries a failed download twice, then exits with status 2.
