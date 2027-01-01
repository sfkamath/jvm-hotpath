import java.util.Properties

plugins {
    java
    id("io.micronaut.application") version "4.5.4"
    id("io.github.sfkamath.jvm-hotpath")
}

val rootProps = Properties()
rootProps.load(file("../gradle.properties").inputStream())

group = "io.github.sfkamath"
version = (findProperty("pluginVersion") as? String)
    ?: (rootProps["pluginVersion"] as? String)
    ?: error("pluginVersion not set in gradle.properties")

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

micronaut {
    version = (rootProps["micronaut4"] as? String)
        ?: error("micronaut4 not set in gradle.properties")
    runtime("netty")
}

dependencies {

    implementation("io.github.sfkamath:jvm-hotpath-agent:${version}")
    implementation("org.dizitart:nitrite:${rootProps["nitrite4"]}")
    implementation("io.micronaut:micronaut-http-server-netty")
    implementation("io.micronaut:micronaut-jackson-databind")
    implementation("io.micronaut:micronaut-inject")
    annotationProcessor("io.micronaut:micronaut-inject-java")
    testImplementation("io.micronaut:micronaut-http-client")
    testImplementation("io.micronaut.test:micronaut-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter-api")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testAnnotationProcessor("io.micronaut:micronaut-inject-java")
    implementation("jakarta.annotation:jakarta.annotation-api:${rootProps["jakartaAnnotation4"]}")
}

val nitriteSources = configurations.create("nitriteSources") {
    isTransitive = false
}
dependencies.add(nitriteSources.name, "org.dizitart:nitrite:${rootProps["nitrite4"]}:sources")

val sourcePath = providers.provider {
    listOf(file("src/main/java"), nitriteSources.singleFile)
        .joinToString(File.pathSeparator) { it.absolutePath }
}

jvmHotpath {
    packages.set("io.github.sfkamath.jvmhotpath.sample.micronaut,org.dizitart.no2")
    sourcepath.set(sourcePath)
    output.set(
        layout.buildDirectory.file("site/jvm-hotpath/execution-report.html")
            .map { it.asFile.absolutePath }
    )
    exclusions.set("src/test/resources/hotpath-exclusions.properties")
    instrumentDuringTests.set(true)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.test {
    useJUnitPlatform()
    systemProperty("jvmHotpathTestSourcepath", sourcePath.get())
    systemProperty(
        "jvmHotpathTestReportDirectory",
        layout.buildDirectory.dir("site/jvm-hotpath").get().asFile.absolutePath
    )
}
