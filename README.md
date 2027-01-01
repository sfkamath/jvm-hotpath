<p align="center">
  <img src="agent/src/main/resources/io/github/sfkamath/jvmhotpath/favicon.png" width="200" alt="JVM Hotpath Logo">
</p>

# JVM Hotpath Agent

[![Java CI](https://github.com/sfkamath/jvm-hotpath/actions/workflows/ci.yml/badge.svg)](https://github.com/sfkamath/jvm-hotpath/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.sfkamath/jvm-hotpath-agent.svg?label=Maven%20Central)](https://search.maven.org/search?q=g:%22io.github.sfkamath%22%20AND%20a:%22jvm-hotpath-agent%22)
[![Gradle Plugin Portal](https://img.shields.io/gradle-plugin-portal/v/io.github.sfkamath.jvm-hotpath)](https://plugins.gradle.org/plugin/io.github.sfkamath.jvm-hotpath)
[![Version](https://img.shields.io/github/v/tag/sfkamath/jvm-hotpath)](https://github.com/sfkamath/jvm-hotpath/tags)
[![License](https://img.shields.io/github/license/sfkamath/jvm-hotpath)](LICENSE)

A Java agent that instruments classes at runtime to record and visualize line-level execution counts. It generates an interactive HTML report with a source tree, a global heatmap, coverage for every file and folder, and dark and light modes.


## Features

- **Bytecode Instrumentation**: Automatically injects counting logic into target methods using ASM.
- **Frequency Analysis**: Tracks exactly how many times each line executes, rather than just "if" it was hit.
- **Modern UI**: Interactive report built with Vue.js 3 and PrismJS.
- **Coverage of the Running App**: Shows the share of lines that ran, including classes that never loaded, so unused code stands out next to hot code.
- **Live Updates**: Watch counts increase while the app runs. An open report polls for changes, even from `file://`; set `port` to stream them instead.
- **Global Heatmap**: Consistent coloring across all source files based on the project-wide maximum execution count.
- **Activity Highlighting**: Visual "flash" indicators in the file tree when counts for a specific file increase.
- **Several JVMs, One Report**: Parallel or successive runs can add up in the same report.
- **Standalone Mode**: Regenerate the HTML report from saved JSON data without re-running the application.

## Motivation

JVM Hotpath is **not a replacement for a test coverage tool**. Coverage tools (e.g., JaCoCo, OpenClover, JCov) ask whether your tests executed a line, and can fail a build on the answer. That's critical for quality metrics, but limited for understanding **runtime behavior** and **hot-path analysis**. The report does show coverage, but as context for the counts: which parts of the code a real workload reaches at all.

JVM Hotpath focuses on frequency: "*How many times does this line execute in a real-world workload?*"

See [docs/Motivation.md](docs/Motivation.md) for a more detailed deep-dive into the goals and architectural choices of this project.

IDEs do not expose an easy way to visualize per-line execution as the app runs. JVM Hotpath bridges that gap by instrumenting production-like workloads, streaming live frequency data to a local HTML UI, and surfacing hotspots without needing a separate server or sacrificing compatibility.

## Why Traditional Profilers Miss This

In the era of **vibe coding**, where large amounts of code are introduced or refactored in short bursts (often with the help of LLMs), traditional profiling workflows can feel too heavy. Attaching a commercial profiler, configuring sampling rates, and navigating complex call trees for every small logic change is a significant friction point. 

I found the need for a "low-ceremony" way to verify that new code behaves as expected. When you're moving fast, you don't always need a nanosecond-precise timing breakdown; you need an immediate, visual confirmation that your loops aren't spinning 10,000x more than they should. JVM Hotpath was built to be that lightweight "Logic X-Ray" that stays out of your way until it finds a logic error.

### The Real-World Case Study

This tool was born during a high-velocity "vibe coding" session where I was refactoring a core processing engine. With hundreds of lines changing at once, I needed to know if my architectural "vibes" matched the actual runtime reality. 

Standard profilers missed the following bug because the system didn't *feel* slow yet, but the logic was fundamentally broken:

**The Bug:** A logic check (e.g., `isValid()`) was being called 19 million times in 15 seconds.  
**The Problem:** Each call was ~50 nanoseconds - easy for sampling profilers to under-sample.  
**The Impact:** Algorithmic complexity (O(N) instead of O(1)) was killing performance.

Standard profilers showed the method as "not hot" because the CPU wasn't stuck there. But 19 million calls × 50ns = 950ms of wasted time hidden in plain sight.

### How Current Tools Fall Short

| Tool Type | What It Shows | What It Misses |
|-----------|---------------|----------------|
| **Sampling Profilers**<br/>(VisualVM, JFR) | CPU-intensive methods | Fast methods called millions of times |
| **Commercial Profilers**<br/>(JProfiler, YourKit) | Deep timing and call tracing | Always-on convenience (heavier workflow, and instrumentation/tracing can add noticeable overhead) |
| **APM Tools**<br/>(Datadog, New Relic) | Request/span-level metrics | Line-level logic errors |

### The Key Insight: Frequency ≠ Duration

Java profilers focus on **where the CPU is hot** (timing).  
This tool shows **how many times code runs** (frequency).

In modern Java:
- JIT compilation makes methods fast
- The bottleneck is often algorithmic (O(N) vs O(1))
- Logic errors create millions of unnecessary calls
- Sampling profilers are statistical: they do not provide exact invocation counts, and very short "fast but frequent" work can be under-sampled

**Example:**
```
Sampler says: "Line 96 uses 2.3% CPU time"
Hotpath says: "Line 96: executed 19,147,293 times"
```

One is a performance metric. The other is a logic error screaming at you.

### What This Tool Does Differently

✅ **Zero timing overhead** - Just counts, no nanosecond measurements  
✅ **Counts every execution** - No sampling, no missing fast methods  
✅ **Simple output** - JSON/HTML, not a heavy GUI  
✅ **LLM-friendly** - Pipe the report to Claude/GPT for analysis  
✅ **Logic-focused** - Finds algorithmic problems, not just CPU hotspots  

**It's a "Logic X-Ray" not a "CPU Thermometer".**

![JVM Hotpath Gson Demo](https://github.com/user-attachments/assets/cc89451b-a41f-491e-a1f6-8e87328979c0)

When you see "Line 42: executed 19 million times" in a 15-second run, you don't need to measure nanoseconds. You need to fix your algorithm.

## Requirements

- **Java:** 11 or higher (tested in CI on 11, 17, 21, 25, and 27)
- **Build Tool:** Maven 3.6+ or Gradle 7.0+

The agent is compiled to Java 11 bytecode for maximum compatibility. Java 27 is supported with ASM 9.11+.

## Quick Start

### Gradle Plugin (Recommended for Gradle Users)

Add the plugin to your build:

Kotlin DSL (`build.gradle.kts`):

```kotlin
plugins {
    java
    id("io.github.sfkamath.jvm-hotpath") version "0.3.0"
}

jvmHotpath {
    packages.set("com.example")
    flushInterval.set(5)
}
```

Groovy DSL (`build.gradle`):

```groovy
plugins {
    id 'java'
    id 'io.github.sfkamath.jvm-hotpath' version '0.3.0'
}

jvmHotpath {
    packages.set('com.example')
    flushInterval.set(5)
}
```

Then run your application:

```bash
./gradlew run
```

Report output: `build/site/jvm-hotpath/execution-report.html`

### Maven Plugin (Recommended for Maven Users)

Add this `instrument` profile to your `pom.xml`:

```xml
<profile>
    <id>instrument</id>
    <build>
        <plugins>
            <plugin>
                <groupId>io.github.sfkamath</groupId>
                <artifactId>jvm-hotpath-maven-plugin</artifactId>
                <version>0.3.0</version>
                <executions>
                    <execution>
                        <goals>
                            <goal>prepare-agent</goal>
                        </goals>
                    </execution>
                </executions>
                <configuration>
                    <flushInterval>5</flushInterval>
                </configuration>
            </plugin>
            <plugin>
                <groupId>org.codehaus.mojo</groupId>
                <artifactId>exec-maven-plugin</artifactId>
                <version>3.5.0</version>
                <configuration>
                    <executable>java</executable>
                    <commandlineArgs>${jvmHotpathAgentArg} -classpath %classpath ${exec.mainClass}</commandlineArgs>
                </configuration>
            </plugin>
        </plugins>
    </build>
</profile>
```

Run your app:

```bash
mvn -Pinstrument jvm-hotpath:prepare-agent exec:exec
```

> **Note:** `exec:exec` requires a main class. Provide it via `-Dexec.mainClass=...`, or configure `mainClass`/`exec.mainClass` in your `pom.xml`.

Report output: `target/site/jvm-hotpath/execution-report.html`

### Direct `-javaagent` (Alternative)

Run the app with `-javaagent` to instrument without the Maven plugin. For more details, see [Manual `-javaagent` Workflow](#manual-javaagent-workflow).

## Workflows

Choose either the Gradle plugin, Maven plugin, or manual `-javaagent` workflow.

### Gradle Plugin Workflow

Apply the plugin as shown in Quick Start. The plugin automatically:
- Attaches the agent to all `JavaExec` tasks (including `run`, `bootRun`, etc.)
- Collects source paths from the `main` source set across all subprojects
- Seeds `packages` with your project's `groupId`

By default the agent is attached to application runs only. To also measure your main code while the tests run, set `instrumentDuringTests` to `true`.

Common Gradle plugin usage:

Kotlin DSL:

```kotlin
jvmHotpath {
    packages.set("com.example,com.other.module")
    exclude.set("com.example.generated")
    flushInterval.set(5)
    output.set(layout.buildDirectory.file("site/jvm-hotpath/execution-report.html").get().asFile.path)
    sourcepath.set("module-a/src/main/java:module-a/target/generated-sources")
    verbose.set(true)
    append.set(true)
    instrumentDuringTests.set(true)
    skip.set(false)
}
```

Groovy DSL:

```groovy
jvmHotpath {
    packages.set('com.example,com.other.module')
    exclude.set('com.example.generated')
    flushInterval.set(5)
    output.set("${layout.buildDirectory.get()}/site/jvm-hotpath/execution-report.html")
    sourcepath.set('module-a/src/main/java:module-a/target/generated-sources')
    verbose.set(true)
    append.set(true)
    instrumentDuringTests.set(true)
    skip.set(false)
}
```

<a id="jmh-integration"></a>
### JMH Integration (Gradle)

JMH spawns isolated forked JVMs for each benchmark iteration. The jvm-hotpath plugin does not auto-configure these forks — you need to inject the agent manually into the `jmh` task's `jvmArgsAppend`.

> **Note:** If your JMH setup uses an ASM version too old for your JDK, the plugin will warn at configuration time. See [Resolving the ASM version conflict](#resolving-the-asm-version-conflict) below.

**Step 1 — Inject the agent into JMH forks**

Add the following to your `build.gradle` (Groovy DSL). The agent JAR is available via the `jvmHotpathAgent` configuration that the plugin creates:

```groovy
afterEvaluate {
    def agentJar = configurations.jvmHotpathAgent.files
        .find { it.name.startsWith('jvm-hotpath-agent') && it.name.endsWith('.jar') }
        .absolutePath
    def args = [
        "packages=com.example",
        "sourcepath=src/main/java",
        "append=true",
        "flushInterval=1",
        "output=${layout.buildDirectory.get().asFile.absolutePath}/jvm-hotpath/execution-report.html"
    ].join(',')
    tasks.named("jmh").configure {
        jvmArgsAppend = ["-javaagent:${agentJar}=${args}"]
    }
}
```

Two settings are critical for JMH forks:
- **`append=true`** — each fork appends its counts to the same file rather than overwriting it
- **`flushInterval=1`** — flushes data to disk every second, ensuring counts survive when the fork is killed after each iteration

<a id="resolving-the-asm-version-conflict"></a>
**Step 2 — Resolve the ASM version conflict**

JMH bundles its own (older) copy of ASM. When the jvm-hotpath agent attempts to instrument Java 17+ bytecode inside a fork, it picks up JMH's ASM and crashes with `Unsupported class file major version`. Fix this by forcing a newer ASM version into the `jmh` dependency configuration:

```groovy
dependencies {
    jmh 'org.ow2.asm:asm:9.11.1'
    jmh 'org.ow2.asm:asm-tree:9.11.1'
    jmh 'org.ow2.asm:asm-analysis:9.11.1'
    jmh 'org.ow2.asm:asm-commons:9.11.1'
    jmh 'org.ow2.asm:asm-util:9.11.1'
}
```

**Step 3 — Analyse the results**

Because JMH runs many iterations across many forks, the HTML report can be large. Use the `jq` query from [CLI Analysis with jq](#cli-analysis-with-jq) to find the hottest lines directly from the terminal.

### Maven Plugin Workflow

Use the `instrument` profile from Quick Start.
This workflow requires `exec:exec` to have a main class (via `-Dexec.mainClass=...` or config).

For `exec:exec`, `prepare-agent` resolves `exec.mainClass` in this order:
1. `-Dexec.mainClass`
2. `jvm-hotpath.mainClass`
3. `main.class`
4. `mainClass`
5. `start-class`
6. `spring-boot.run.main-class`

If no main class can be resolved, `prepare-agent` fails fast. This validation is skipped for non-`exec` runs (for example test-only runs).

Common Maven plugin extensions:

#### Instrument Tests

By default, tests are not instrumented. To include tests (Surefire/Failsafe), set:

```bash
mvn -Djvm-hotpath.instrumentDuringTests=true ...
```

When tests are not instrumented, the plugin sets the agent string into `jvmHotpathAgentArg` instead of `argLine`.

#### Add More Packages or Source Roots

Use this when your run spans multiple modules or generated sources:

```xml
<configuration>
    <packages>com.example,com.other.module</packages>
    <sourcepath>
        module-a/src/main/java:module-a/target/generated-sources:module-b/src/main/java
    </sourcepath>
</configuration>
```

Or as a one-off CLI override:

```bash
mvn -Pinstrument jvm-hotpath:prepare-agent exec:exec \
  -Djvm-hotpath.packages=com.example,com.other.module \
  -Djvm-hotpath.sourcepath=module-a/src/main/java:module-a/target/generated-sources:module-b/src/main/java
```

Use `:` on macOS/Linux and `;` on Windows for `sourcepath`.

#### Include Dependency Sources

Use `<includes>` in `pom.xml` for repeatable team/project config:

```xml
<configuration>
    <packages>com.legacy.utils</packages>
    <includes>
        <include>
            <groupId>com.example</groupId>
            <artifactId>shared-library</artifactId>
            <packageName>com.example.shared</packageName>
        </include>
    </includes>
</configuration>
```

Use CLI override only for one-off local runs:

```bash
mvn -Pinstrument jvm-hotpath:prepare-agent exec:exec \
  -Djvm-hotpath.packages=com.example.shared \
  -Djvm-hotpath.sourcepath=$HOME/.m2/repository/com/example/shared-library/1.0.0/shared-library-1.0.0-sources.jar
```

`sourcepath` accepts directories and source archives (`.jar`/`.zip`). If you provide archives manually, match source and runtime versions.

#### Additive Mode (Accumulation)

By default, every run overwrites the previous report. Use `append` to accumulate counts across multiple JVM runs. This is useful for complex applications where multiple distinct user journeys, batch jobs, or manual workloads need to be combined to see the full hot-path picture.

```xml
<configuration>
    <append>true</append>
</configuration>
```

JVMs running at the same time can share the report too. Each one keeps its own counts in
`execution-report-runs/`, and every flush adds them up.

**When the source changes:** line numbers may have shifted, so counts from before and after an edit
are never added together. If a source file differs from the one an earlier run measured, the agent
logs `Source drift while appending` and stops updating the report. Your application is not affected.
Delete the report directory to start a new total. Runs with other `packages`, `exclude` or classpath
settings cannot be combined either.

For many parallel JVMs, such as a large test suite, `deltasOnly=true` avoids the merging: the list of
lines is written once and each JVM only appends its own records. It writes no HTML page.

<a id="manual-javaagent-workflow"></a>
### Manual `-javaagent` Workflow

Download the agent from Maven Central:

```bash
wget https://repo1.maven.org/maven2/io/github/sfkamath/jvm-hotpath-agent/0.3.0/jvm-hotpath-agent-0.3.0.jar
export PATH_TO_AGENT_JAR="$PWD/jvm-hotpath-agent-0.3.0.jar"
```

Or build locally:

```bash
mvn clean package -DskipTests
export PATH_TO_AGENT_JAR="$PWD/agent/target/jvm-hotpath-agent-0.3.0.jar"
```

Run with single-source config:

```bash
java -javaagent:${PATH_TO_AGENT_JAR}=packages=com.example,sourcepath=src/main/java,flushInterval=5,output=target/site/jvm-hotpath/execution-report.html -jar your-app.jar
```

To keep a short-lived application JVM available for live inspection, opt in and start the server:

```bash
java -javaagent:${PATH_TO_AGENT_JAR}=packages=com.example,sourcepath=src/main/java,port=0,keepAlive=true -jar your-app.jar
```

The agent writes the ephemeral server port to `.hotpath-port`. Stop the JVM with Ctrl-C or SIGTERM.
Without `port=`, `keepAlive=true` is ignored with a warning.

Report output: `target/site/jvm-hotpath/execution-report.html`

Run with multi-source config:

```bash
AGENT_ARGS="packages=com.example,com.other.module,flushInterval=5,output=target/site/jvm-hotpath/execution-report.html,sourcepath=module-a/src/main/java:module-a/target/generated-sources:module-b/src/main/java"
java -javaagent:${PATH_TO_AGENT_JAR}="${AGENT_ARGS}" -jar your-app.jar
```

Use `:` on macOS/Linux and `;` on Windows for `sourcepath`.

### Configuration Options

Smart defaults (plugin workflow):

- `packages`: starts with your project `groupId`
- `sourcepath`: starts with compile source roots (typically `src/main/java`)
- `output`: defaults to `site/jvm-hotpath/execution-report.html` under `target/` (Maven) or `build/` (Gradle)
- `flushInterval`: defaults to `0` (set to `5` for live updates)

### Coverage denominator and `classpath`

The report divides executed lines by the *instrumentable* lines of every class on the classpath,
scanned from the classfiles before anything loads. That is what lets a dependency class nothing
calls report `0%` instead of vanishing from the report altogether — the question a library-reach
report exists to answer.

The scan reads `java.class.path` by default, including the entries a jar's manifest lists, which is
where Surefire puts them. Some launchers do not put the real classpath there at all:
a Gradle test worker's `java.class.path` is the worker bootstrap, and the test classpath is handed
to a child classloader. Classes then load and execute normally but have nothing to divide by, so
whole dependency modules report executed lines with no percentage. Pass the classpath explicitly:

```
-javaagent:jvm-hotpath-agent.jar=packages=com.example,sourcepath=src/main/java,classpath=/libs/a.jar:/libs/b.jar
```

Inventorying is a passive `LineNumberTable` read and never a transform, so it is safe for
`classpath` to be wider than what you instrument. In a multi-module build, passing the union of
every suite's runtime classpath makes the denominator describe the library surface rather than
whichever suite happened to run.

When several JVMs append to one report (`append=true`), each one seeds its inventory from the
existing report as well as from its own classpath, so a module only one suite carries keeps its
denominator in the merged result.

Use the table below as the full reference. `mvn jvm-hotpath:help` and `./gradlew hotpathHelp` print the
same options in the terminal.

<!-- hotpath-options:start -->
| Option | Scope | Agent arg | Maven property / element | Default | Description |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `packages` | Agent + Plugin | `packages=` | `jvm-hotpath.packages` / `<packages>` | all classes; plugins: the project's own group, plus any configured | Packages to instrument (prefix match). |
| `exclude` | Agent + Plugin | `exclude=` | `jvm-hotpath.exclude` / `<exclude>` | none | Packages to leave out of instrumentation. |
| `output` | Agent + Plugin | `output=` | `jvm-hotpath.output` / `<output>` | target/site/jvm-hotpath/execution-report.html | Report path. |
| `sourcepath` | Agent + Plugin | `sourcepath=` | `jvm-hotpath.sourcepath` / `<sourcepath>` | none; plugins: the project's source roots, plus any configured | Source roots (directories, .jar or .zip), path-separator delimited. |
| `classpath` | Agent only | `classpath=` | n/a | the JVM's java.class.path | Classpath the coverage denominator is built from. Pass it when the launcher hides the real one. |
| `exclusions` | Agent + Plugin | `exclusions=` | `jvm-hotpath.exclusions` / `<exclusions>` | none | Properties file whose generatedMarkers list adds class-name markers of generated classes to skip, on top of the bundled ones. |
| `projectGraph` | Agent only | `projectGraph=` | n/a | none | Project graph file to embed in the report. The plugins set it themselves. |
| `flushInterval` | Agent + Plugin | `flushInterval=` | `jvm-hotpath.flushInterval` / `<flushInterval>` | 0 | Regenerate the report every N seconds. |
| `append` | Agent + Plugin | `append=` | `jvm-hotpath.append` / `<append>` | false | true: accumulate counts across JVM runs. false: each run starts a fresh report and delta stream. |
| `deltasOnly` | Agent + Plugin | `deltasOnly=` | `jvm-hotpath.deltasOnly` / `<deltasOnly>` | false | true: write the output's zero-count base snapshot (the line inventory) once, shared only by JVMs whose source fingerprints match, then append only each JVM's records: START, LIVE deltas, FINAL at shutdown. No per-JVM contributions, merges, snapshot rewrites or page, so parallel JVMs share one output and contend only for the journal append. Start each run with an empty output directory. |
| `keepAlive` | Agent + Plugin | `keepAlive=` | `jvm-hotpath.keepAlive` / `<keepAlive>` | false; plugins: false | Keep the JVM alive after the application finishes, to watch it idle through the live report server. Requires port=; ignored with a warning otherwise. Stop with Ctrl-C/SIGTERM. See docs/keep-alive.md. |
| `html` | Agent + Plugin | `html=` | `jvm-hotpath.html` / `<html>` | true | false: skip the HTML page. The JSON, JSONP and delta files are still written, and the HTML can be rendered after the run with --from-runs=<report.html>. |
| `port` | Agent + Plugin | `port=` | `jvm-hotpath.port` / `<port>` | -1 | Live-report server port; -1 starts none. |
| `verbose` | Agent + Plugin | `verbose=` | `jvm-hotpath.verbose` / `<verbose>` | false | Extra instrumentation and flush logging. |
| `instrumentDuringTests` | Plugin only | n/a | `jvm-hotpath.instrumentDuringTests` / `<instrumentDuringTests>` | false | Also attach the agent while the tests run (Surefire/Failsafe, Gradle test tasks), not only on application runs. Your main code is measured either way. Replaces instrumentTests, which is still read, with a deprecation warning. |
| `mainClass` | Plugin only | n/a | `jvm-hotpath.mainClass` / `<mainClass>` | inferred | Main class hint for exec-maven-plugin; inferred from common properties when unset. |
| `includes` | Plugin only | n/a | `<includes>` | none | Dependencies whose sources are resolved onto the sourcepath and optionally instrumented. |
| `propertyName` | Plugin only | n/a | `jvm-hotpath.propertyName` / `<propertyName>` | argLine | Maven property that receives the -javaagent string. Without instrumentDuringTests, argLine is replaced by jvmHotpathAgentArg. |
| `skip` | Plugin only | n/a | `jvm-hotpath.skip` / `<skip>` | false | Skip the plugin entirely. |
<!-- hotpath-options:end -->

## Report and Output

### Viewing the Report

1.  Open the generated `target/site/jvm-hotpath/execution-report.html` file in any modern web browser.
2.  If `flushInterval` is set, an open report picks up new counts by polling the sibling `execution-report.js` file.
3.  **No Web Server Required**: That works even when the file is opened directly from disk (`file://` protocol). To stream changes as they are flushed, also set `port` (`port=0` picks a free one). The server only listens on this machine.
4.  If you open the report from disk and nothing renders, hard-refresh once (the `report-app.js` bundle is copied alongside the report and may be cached).

### Reading the Report

The tree lists two columns per row. **Hits** is the execution count. **Cov** is executed lines over
instrumented lines, and has three states that mean different things:

| Cell | Meaning |
| :--- | :--- |
| `42%` | That share of the class's instrumentable lines executed. |
| `x` | The package was excluded from instrumentation by the profiled build (`exclude=`). |
| `-` | No instrumented-line inventory for the file - **unknown**, which is not the same as unused. |

Colour is one ramp used twice, inverted for coverage, so red always means "look here": on **Hits**
red is the hottest line, on **Cov** red is the least-used code. The legend labels both, which is
why its two axes run in opposite directions. In the gutter, a filled swatch is an execution count
and an outlined `0` is a line that was instrumented and never ran - deliberately off the ramp,
since zero is not a low frequency. A line with no marker was never instrumented at all. A `—` marks
a line that was not measured: its class loaded without counters, because its class loader cannot see
the agent or its bytecode could not be rewritten. Those lines are listed in `unmeasuredLineNumbers`,
with the cause in `unmeasuredReason`, and left out of the coverage figures. `classLoads` counts the
classes in scope that loaded and how many of them were measured.

The status bar carries the run's headline figure - executed over instrumented lines for the whole
run, plus how many files could be measured at all - alongside when the data was generated and
which packages were excluded. That figure describes the run: it does not move when the `All files`
toggle changes the view, and it is not re-based by diff mode, which reports separately on the
right.

### Report Artifacts

The agent produces both human-readable and machine-readable output in the report directory:

#### Primary Outputs
- **`execution-report.html`**: The interactive web UI for developers. Self-contained with the initial data snapshot.
- **`execution-report.json`**: Pure JSON data for machine consumption (CI pipelines, LLM analysis, etc.).
- **`execution-report-deltas.jsonl`**: One JSON record per flush, with only what changed since the last one.

#### Supporting Assets
- **`execution-report.js`**: A JSONP wrapper used by the HTML report for live updates without a web server.
- **`report-app.js`**: The bundled Vue.js runtime used by the HTML UI.
- **`execution-project-graph.json`**: How your projects depend on each other, written by the Maven and Gradle plugins. See [docs/project-graph.md](docs/project-graph.md).
- **`execution-report-runs/`**: Each JVM's own counts, with `append=true`.

The main fields of the JSON report:

```json
{
  "generatedAt": 1700000000000,
  "files": [
    {
      "path": "com/example/Foo.java",
      "project": "my-module",
      "counts": { "12": 3, "13": 47293 },
      "instrumentedLines": 3,
      "coveredLines": 2,
      "instrumentedLineNumbers": [12, 13, 15],
      "content": "..."
    }
  ]
}
```

See `docs/jsonp-live-updates.md` for implementation details and gotchas.

### Standalone Report Generation

If you have a saved `execution-report.json` file and want to regenerate the HTML UI (e.g., after updating the template or changing themes):

```bash
java -jar ${PATH_TO_AGENT_JAR} --data=target/site/jvm-hotpath/execution-report.json --output=target/site/jvm-hotpath/new-report.html
```

With `append=true` and `html=false`, the page is left out while the JVMs run. Render it once they finish:

```bash
java -jar ${PATH_TO_AGENT_JAR} --from-runs=target/site/jvm-hotpath/execution-report.html
```

<a id="cli-analysis-with-jq"></a>
### CLI Analysis with jq

The `execution-report.json` is machine-readable and works well with `jq` for instant terminal-based analysis — useful when the HTML report is large (e.g. after a JMH run with many benchmark forks) or when you want to script hotspot detection in CI.

**Top 20 hottest lines across all files:**

```bash
jq '[.files[] | select((.counts | length) > 0) | {path: .path, counts: .counts | to_entries} | .counts[] as $c | {file: .path, line: $c.key|tonumber, hits: $c.value}] | sort_by(.hits) | reverse | .[0:20]' path/to/execution-report.json
```

Example output:

```json
[
  { "file": "com/example/OrderService.java", "line": 42, "hits": 19147293 },
  { "file": "com/example/OrderService.java", "line": 43, "hits": 19147293 },
  ...
]
```

**How the query works:**

| Step | Expression | Purpose |
|------|-----------|---------|
| 1 | `.files[] \| select((.counts \| length) > 0)` | Skips files with no recorded executions |
| 2 | `{path: .path, counts: .counts \| to_entries}` | Converts the `{"lineNumber": hitCount}` map into a `[{key, value}]` array |
| 3 | `.counts[] as $c \| {file: .path, line: $c.key\|tonumber, hits: $c.value}` | Flattens to one object per line |
| 4 | `sort_by(.hits) \| reverse` | Hottest lines first |
| 5 | `.[0:20]` | Top 20 only |

> **Tip:** Run `./gradlew hotpathHelp` to print this query with your project's report path.

## Development

- **Development JDK:** Java 21 or later
- **Bytecode Target:** Java 11 (for maximum runtime compatibility)
- **Instrumentation Engine:** ASM 9.11.1 (supports Java 27 bytecode)
- **CI Testing Matrix:** Covers Java 11, 17, 21, 25 and 27.

To build the agent JAR (shaded with all dependencies):

```bash
mvn clean package -DskipTests
```

The resulting JAR will be at `agent/target/jvm-hotpath-agent-${revision}.jar`.

> **Frontend build:** The report UI lives in `agent/report-ui/` and is bundled via Vite. `mvn clean package` runs `frontend-maven-plugin` to execute `pnpm install --frozen-lockfile`/`pnpm run build` through Corepack inside that folder before packaging, producing a browser-safe `report-app.js` (IIFE bundle). When iterating on the UI you can run `corepack pnpm install --frozen-lockfile && corepack pnpm run build` manually from `agent/report-ui/` to refresh the bundled asset.



## Internal Safety Mechanisms

- **Source-Based Filtering**: With `sourcepath` set, only classes whose `.java` file is found there are instrumented. This leaves out third-party dependencies and test frameworks without manual configuration.
- **Built-In Exclusions**: JDK classes and the agent's own classes are never instrumented. Neither are classes generated by Micronaut and Spring (e.g., `$Definition`, `$$SpringCGLIB$$`); add your own markers with `exclusions`.
- **Keep-alive (opt-in)**: Set `keepAlive=true` with `port=<n>` to keep the JVM and live report server available after the application finishes. It defaults to `false` and parks silently until shutdown.
- **Robustness**: Instrumentation is wrapped in `Throwable` blocks to prevent bytecode errors from crashing the application.

## Contributing

We built this because we needed it. If you need it too, let's make it better together.

- 🐛 Found a bug? [Open an issue](https://github.com/sfkamath/jvm-hotpath/issues)
- 💡 Have an idea? [Start a discussion](https://github.com/sfkamath/jvm-hotpath/discussions)
- 🔧 Want to contribute? [Submit a PR](https://github.com/sfkamath/jvm-hotpath/pulls)

## License

[MIT License](LICENSE) - Free to use, modify, and distribute.
