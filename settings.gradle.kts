rootProject.name = "Bootstrap"

// The Gradle plugin is a composite build so the example can apply it directly.
includeBuild("bootstrap-gradle")

include("bootstrap-api")
include("bootstrap-launcher")
include("bootstrap-resolver")
include("example")
