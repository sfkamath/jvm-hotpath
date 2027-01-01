# Local Development Guide

## Publishing locally for testing

The project has two separate build systems: Maven (for the agent, Maven plugin, and integration tests) and Gradle (for the Gradle plugin). Testing a local build requires both to be published to `~/.m2`.

## One-command local validation

Run the JDK compatibility matrix with `./scripts/test-all-java-versions.sh`. The JUnit matrix
forks the Hotpath Maven reactor on each configured JDK using Apache Maven Executor. On Java 17
and newer it builds the Gradle plugin and runs both Spring Boot fixtures and the Micronaut 4
fixture with the agent from that row's private Maven repository. On Java 25 and newer it also
runs the Micronaut 5 Gradle fixture. The Gradle-enabled rows need `jq` to compare Micronaut 4's
Maven and Gradle project graphs. Pass `--verbose` for full Maven output.

Run one row with `./mvnw -f test-matrix/pom.xml test`. It uses the current JDK and Maven by
default. Set `-Dmatrix.java.homes` to a comma-separated list of JDK home paths or
`-Dmatrix.maven.home` to test a different Maven installation. CI runs the same test with the
quality profile enabled on Java 21 and Gradle enabled on Java 17, 21, 25, and 27.

For the Maven agent, Maven plugin, integration reports, and report UI, use:

```bash
./scripts/local-test.sh --skip-gradle
```

With no version argument, the script reads `<revision>` from `pom.xml` and uses the corresponding `-SNAPSHOT` version. It runs the quality build, regenerates the integration reports through the Maven plugin, runs the UI end-to-end tests, and installs the agent and Maven plugin into `~/.m2`. Skipping the Gradle build also skips the cross-build project-graph comparison. Pass a version argument to build and install that version. Add `--set-version` to also update the source files.

See [Project graph and source tree](project-graph.md) for the report graph format and how the UI
uses build-tool dependency metadata while remaining limited to configured source roots.

To validate that Maven and Gradle emit the same source-scoped graph for the repository’s real
Micronaut fixture, run:

```bash
./scripts/local-test.sh
```

The full test first checks Maven/Gradle version synchronization, then infers the snapshot version
from `<revision>`, runs both integration builds, and compares the application/dependency nodes
and visible edges. The fixture includes the configured
Nitrite sources, so the check verifies a real application-to-dependency edge rather than a
synthetic graph. The comparison script is Bash-based and uses `jq` to read the reports. Use
`--skip-project-graph` only when a reduced run is required.

### Step 1 — Install the agent to mavenLocal

The Gradle plugin depends on the agent JAR, so install it first:

```bash
mvn install -pl agent -am -DskipTests -Drevision=0.3.0-SNAPSHOT
```

The `-Drevision` flag overrides the version at the command line without editing `pom.xml`. Use a `-SNAPSHOT` suffix to disambiguate local builds from released versions.

### Step 2 — Publish the Gradle plugin to mavenLocal

```bash
cd gradle-plugin && ../gradlew publishToMavenLocal --no-daemon -PpluginVersion=0.3.0-SNAPSHOT
```

`-PpluginVersion` overrides the version in `gradle.properties` without editing that file.

This publishes two artifacts (see [What is the marker artifact?](#what-is-the-marker-artifact) below):

- `io.github.sfkamath:jvm-hotpath-gradle-plugin:X.Y.Z` — the plugin JAR
- `io.github.sfkamath.jvm-hotpath:io.github.sfkamath.jvm-hotpath.gradle.plugin:X.Y.Z` — the marker POM

### Verify both are present

```bash
ls ~/.m2/repository/io/github/sfkamath/jvm-hotpath-gradle-plugin/X.Y.Z/
ls ~/.m2/repository/io/github/sfkamath/jvm-hotpath/io.github.sfkamath.jvm-hotpath.gradle.plugin/X.Y.Z/
```

### Step 3 — Install the full Maven build (optional)

To also install the Maven plugin:

```bash
mvn clean install -pl maven-plugin -am -DskipTests -Drevision=0.3.0-SNAPSHOT
```

---

## Fast feedback loop for report-ui changes

`mvn clean verify -Pquality` on the whole reactor (~70s+) is too slow to iterate against when a
change is isolated to `agent/report-ui/src/main.ts` or `report-template.html`. Use:

```bash
./scripts/fastLoop.sh
```

It rebuilds the UI bundle, regenerates real Spring/Micronaut report fixtures through the agent's
actual shutdown path (not a hand-rolled stand-in), and runs the Playwright tests tagged
`@fastLoop` against them — seconds, not the full reactor build. Tag a new test with
`{ tag: '@fastLoop' }` to add it to the loop; `--all-e2e` runs the full report-ui suite instead.

### Inspecting a report

A report opened over `file://` in the Claude desktop browser pane never mounts Vue and shows raw
`{{ … }}` template text. Serve the report directory over HTTP instead:

```bash
python3 -m http.server 4181 -d integration-tests-micronaut-5/target/site/jvm-hotpath
```

---

## What is the marker artifact?

When a Gradle build applies a plugin by ID — e.g. `id("io.github.sfkamath.jvm-hotpath")` — Gradle needs to resolve that string to a real JAR. It does this by looking for a **marker POM** at a well-known Maven coordinate derived from the plugin ID:

```
<pluginId>:<pluginId>.gradle.plugin:<version>
```

For this project:

```
io.github.sfkamath.jvm-hotpath:io.github.sfkamath.jvm-hotpath.gradle.plugin:0.3.0
```

That POM contains nothing except a single `<dependency>` pointing at the real implementation JAR (`io.github.sfkamath:jvm-hotpath-gradle-plugin:0.3.0`). Gradle follows that pointer to download the actual plugin code.

The marker is automatically generated and published by Gradle's `java-gradle-plugin` plugin. It is **only** written to the repository when you run a publish task (`publishToMavenLocal`, `publishPlugins`, etc.) — running `build` or `jar` alone does not create it.

If the marker is missing, applying the plugin fails with:

```
Plugin [id: 'io.github.sfkamath.jvm-hotpath', version: '0.3.0'] was not found
```

even though the plugin JAR is present in `~/.m2`. This is the most common local testing pitfall.
