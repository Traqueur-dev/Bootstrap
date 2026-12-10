dependencies {
    // JDK + API only: anything else here would leak into the application class path.
    "api"(project(":bootstrap-api"))
}
