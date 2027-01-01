import java.util.Properties

plugins {
    `java-gradle-plugin`
    `maven-publish`
    id("com.gradle.plugin-publish") version "2.1.1"
}

val rootProps = Properties()
rootProps.load(file("../gradle.properties").inputStream())

group = "io.github.sfkamath"
val pluginVersion = (  findProperty("pluginVersion") as?String)
    ?: (  rootProps["pluginVersion"] as?String)
    ?: error("pluginVersion not set in gradle.properties or project properties")
version = pluginVersion

repositories {
    val useMavenLocalAgent = providers.environmentVariable("JVM_HOTPATH_USE_MAVEN_LOCAL_AGENT").isPresent
    if (useMavenLocalAgent) {
        mavenLocal {
            content { includeGroup("io.github.sfkamath") }
        }
    }
    mavenCentral()
    if (!useMavenLocalAgent) mavenLocal()
}

dependencies {
    implementation("io.github.sfkamath:jvm-hotpath-agent:${version}")
    testImplementation("org.junit.jupiter:junit-jupiter:${rootProps["junit-jupiter"]}")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

gradlePlugin {
    website = "https://github.com/sfkamath/jvm-hotpath"
    vcsUrl = "https://github.com/sfkamath/jvm-hotpath"

    plugins {
        create("jvmHotpath") {
            id = "io.github.sfkamath.jvm-hotpath"
            implementationClass = "io.github.sfkamath.jvmhotpath.gradle.JvmHotpathPlugin"
            displayName = "JVM Hotpath"
            description = "Real-time line-level execution frequency analysis for JVM"
            tags = listOf("execution-counts", "hotpath", "runtime-analysis", "jvm", "asm", "bytecode", "java-agent")
        }
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

val generatePluginProperties = tasks.register("generatePluginProperties") {
    val outputDir = layout.buildDirectory.dir("generated/resources/plugin-properties")
    val pluginVersionValue = project.version.toString()
    inputs.property("version", pluginVersionValue)
    outputs.dir(outputDir)
    doLast {
        val dir = outputDir.get().asFile
        dir.mkdirs()
        dir.resolve("jvm-hotpath-plugin.properties").writeText("version=${pluginVersionValue}\n")
    }
}

sourceSets.main {
    resources.srcDir(generatePluginProperties)
}
