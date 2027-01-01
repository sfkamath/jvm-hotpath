import java.util.Properties

plugins {
    java
    // Spring Boot Gradle plugin version tracks Maven's spring-boot-dependencies BOM
    // (integration-tests-spring/pom.xml <spring-boot.version>). Referenced via gradle.properties
    // springBoot3 by scripts/check-version-sync.sh. Cannot be read from gradle.properties inside
    // a plugins{} block, so it is hardcoded — keep in sync.
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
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

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    testImplementation("io.github.sfkamath:jvm-hotpath-agent:${version}")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

jvmHotpath {
    packages.set("io.github.sfkamath.jvmhotpath.sample")
    flushInterval.set(0)
    output.set(
        layout.buildDirectory.file("site/jvm-hotpath/execution-report.html")
            .map { it.asFile.absolutePath }
    )
    exclusions.set("src/test/resources/hotpath-exclusions.properties")
    instrumentDuringTests.set(true)
}

tasks.test {
    useJUnitPlatform()
    systemProperty(
        "jvmHotpathTestReportDirectory",
        layout.buildDirectory.dir("site/jvm-hotpath").get().asFile.absolutePath
    )
}
