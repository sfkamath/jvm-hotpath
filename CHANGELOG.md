# Changelog

## 0.3.0

Changes since 0.2.10.

### Upgrading

- `instrumentTests` is now `instrumentDuringTests`. The old name still works, with a deprecation
  warning.
- `keepAlive` had no effect in recent releases. It now keeps the JVM running after the application
  finishes, defaults to `false` and needs the live server (`port`). See
  [docs/keep-alive.md](docs/keep-alive.md).
- With `append=true`, a source file that changed since an earlier run now stops the report from being
  updated, and an error is logged. Before, only that file's earlier counts were dropped. Delete the
  report directory to start again.
- JDK classes are never instrumented, even when neither `packages` nor `sourcepath` is set.

### Coverage

- The report lists every line that could run, including those in classes that never load, and shows
  how much of each file, folder and project was executed.
- Lines that could not be measured are marked as such and left out of the coverage figures, instead
  of looking as if they never ran. The report gives the reason, and how many of the loaded classes
  were measured.
- New agent option `classpath` names the classes to count when the launcher hides the real
  classpath. Classpaths passed in a jar's manifest, as Surefire does, are read automatically.
- New option `exclusions` adds your own markers for generated classes to skip.

### Report

- Coverage bars, a status bar and a source tree that follows the project's dependencies. The Maven
  and Gradle plugins supply the project graph. See [docs/project-graph.md](docs/project-graph.md).
- New option `html=false` skips the HTML page, for faster start-up and shutdown.

### Live updates

- New option `port` starts a local server that streams changes to an open report. Reports opened
  from disk still update without it.
- Each flush also appends what changed to `execution-report-deltas.jsonl`, for other tools to read.

### Several JVMs, one report

- With `append=true`, JVMs running at the same time can share a report without overwriting each
  other, and the hits of a run that is killed are recovered from its last flush.
- `java -jar jvm-hotpath-agent.jar --from-runs=<report.html>` renders the page afterwards from the
  saved runs.
- New option `deltasOnly=true` suits many parallel JVMs: the list of lines is written once, and each
  JVM then only appends its own records. Start each run with an empty output directory.

### Build plugins

- `mvn jvm-hotpath:help` lists every option with its default, as `hotpathHelp` does for Gradle.
- The Maven plugin handles paths that contain spaces.

### Compatibility and performance

- Java 27 is supported. Every change is tested on Java 11, 17, 21, 25 and 27, with Spring Boot 3 and
  4 and Micronaut 4 and 5.
- Threads that run the same lines no longer compete for one counter per line.

### Fixed

- The JVM could crash at start-up when neither `packages` nor `sourcepath` was set.
- Classes whose class loader cannot see the agent failed at run time. They are now left
  uninstrumented and reported as not measured.
- Spring's `$$SpringCGLIB$$` proxy classes are skipped, like other generated classes.
