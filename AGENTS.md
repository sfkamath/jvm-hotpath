# Agent pointers

Entry points that are not discoverable from the source tree. Everything else, read the code.

## Presenting reports

When presenting generated reports, use the full absolute file path as a `file:///` URL.

## Verifying a change

- `./scripts/test-all-java-versions.sh` — runs the Maven and Gradle test matrix against every JDK
  in `JAVA_VERSIONS` (`scripts/config.sh`). On Java 17 and newer it runs Maven's quality profile,
  builds the Gradle plugin, tests the applicable Gradle fixtures, and compares the Micronaut 4
  project graphs. Use this before claiming a change is verified across the whole matrix.
- `./scripts/local-test.sh` — single-JDK loop for iterating. Flags in
  [docs/local-development.md](docs/local-development.md).
- `./scripts/compare-project-graphs.sh` — asserts the Maven and Gradle dependency graphs agree.
  Invoked by `local-test.sh`; needs `jq`. Background in
  [docs/project-graph.md](docs/project-graph.md).

## Versions

One version string spans `gradle.properties`, the poms and the fixtures.
`./scripts/check-version-sync.sh` fails on drift, `./scripts/bump-version.sh` moves it.
Both in [docs/version-sync.md](docs/version-sync.md).
