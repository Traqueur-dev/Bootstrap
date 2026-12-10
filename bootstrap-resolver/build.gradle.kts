dependencies {
    // Provided at runtime by the launcher's class loader (parent of the resolver loader):
    // it must not be packaged next to Maven Resolver, so it is compile-only here.
    "compileOnly"(project(":bootstrap-api"))

    val resolverVersion = "2.0.18"
    // supplier-mvn3 wires the full Maven model builder (parent POMs, imported BOMs).
    "implementation"("org.apache.maven.resolver:maven-resolver-supplier-mvn3:$resolverVersion")
    "implementation"("org.apache.maven.resolver:maven-resolver-connector-basic:$resolverVersion")
    "implementation"("org.apache.maven.resolver:maven-resolver-transport-apache:$resolverVersion")
    "implementation"("org.apache.maven.resolver:maven-resolver-transport-file:$resolverVersion")
    // SLF4J provider inside the resolver loader: sends Resolver logs to java.util.logging (the default
    // System.Logger backend, like the launcher) instead of printing "No SLF4J providers were found".
    // Keep it aligned with the slf4j-api version pulled by Maven Resolver.
    "runtimeOnly"("org.slf4j:slf4j-jdk14:2.0.18")
}
