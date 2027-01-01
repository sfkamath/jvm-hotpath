pluginManagement {
    includeBuild("../gradle-plugin")
    repositories {
        val useMavenLocalAgent = providers.environmentVariable("JVM_HOTPATH_USE_MAVEN_LOCAL_AGENT").isPresent
        if (useMavenLocalAgent) {
            mavenLocal {
            content { includeGroup("io.github.sfkamath") }
            }
        }
        gradlePluginPortal()
        mavenCentral()
        if (!useMavenLocalAgent) mavenLocal()
    }
}

rootProject.name = "jvm-hotpath-integration-tests-micronaut-5"
