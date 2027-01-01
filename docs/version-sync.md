# Version Sync (Maven ↔ Gradle)

jvm-hotpath is built by both Maven (agent, Maven plugin, integration-test poms) and Gradle
(the Gradle plugin plus the integration-test projects resolved via `includeBuild`). Two
distinct sync problems follow from that:

1. **Plugin version** — must match between the two build systems for local dev.
2. **Dependency versions** — hardcoded (or sourced) in Gradle `.kts` files that duplicate
   Maven `<properties>`.

---

## The hard constraint (why this cannot be unified)

Maven validates every `<version>` (dependencies *and* plugins) at **POM model-build time** —
before any lifecycle phase runs. Properties loaded later (e.g. by `properties-maven-plugin`
at `initialize`) arrive too late. Any `${property}` used in a `<version>` tag must therefore
be defined in the POM's own `<properties>` (or inherited from a parent).

Consequently **Maven cannot read `gradle.properties`**. The reverse is not true: Gradle
reads `gradle.properties` natively. So:

- **`gradle.properties`** is the single source of truth for every Gradle-facing version.
- **`pom.xml` `<properties>`** is Maven's own copy of the shared values, duplicated
  intentionally and labelled `keep in sync with gradle.properties`.
- The duplication is deliberate and unreconcilable at build time; it is mitigated with
  `scripts/check-version-sync.sh` and `scripts/bump-version.sh`.

---

## Problem 1 — Plugin version (Maven `${revision}` ↔ Gradle `pluginVersion`)

| Tool | Where declared |
|------|----------------|
| Maven | `pom.xml` → `<revision>` |
| Gradle | `gradle.properties` → `pluginVersion` |

The Gradle plugin publishes with `pluginVersion`; Maven artifacts publish with the
`-Drevision=<tag>` override. Locally both default to the same value.

`scripts/bump-version.sh <old> <new>` does a text replace of the version string across
`gradle.properties`, `pom.xml`, and `README.md` so both stay in sync with one command.
CI bypasses these local values entirely (Maven: `-Drevision=<tag>`, Gradle:
`-PpluginVersion=<tag>`).

---

## Problem 2 — Dependency versions shared between Maven and Gradle

`gradle.properties` holds every Gradle-facing dependency version:

| gradle.properties | Gradle consumer | Maven counterpart (pom.xml) |
|-------------------|-----------------|-----------------------------|
| `junit-jupiter` | `gradle-plugin/build.gradle.kts` | root `<junit.version>` |
| `micronaut4` | `integration-tests-micronaut/build.gradle.kts` | `<micronaut.version>` (line 4) |
| `nitrite4` | `integration-tests-micronaut/build.gradle.kts` | `<nitrite.version>` (line 4) |
| `jakartaAnnotation4` | `integration-tests-micronaut/build.gradle.kts` | `<jakarta-annotation.version>` (line 4) |
| `micronaut5` | `integration-tests-micronaut-5/build.gradle.kts` | `<micronaut.version>` (line 5) |
| `nitrite5` | `integration-tests-micronaut-5/build.gradle.kts` | `<nitrite.version>` (line 5) |
| `jakartaAnnotation5` | `integration-tests-micronaut-5/build.gradle.kts` | `<jakarta-annotation.version>` (line 5) |
| `springBoot3` | `integration-tests-spring/build.gradle.kts` | `<spring-boot.version>` (spring 3.x) |
| `springBoot4` | `integration-tests-spring-4/build.gradle.kts` | `<spring-boot.version>` (spring 4.x) |

Data-flow model:

- **Dependency coordinates** (`micronaut { version }`, `nitrite`, `jakarta-annotation`,
  `junit-jupiter`) are declared outside any `plugins {}` block, so the `.kts` files read
  them directly from `gradle.properties` via `rootProps`. Editing `gradle.properties` is
  the only touch-point for those.
- **Gradle tool plugins** (`org.springframework.boot`, `io.micronaut.application`,
  `io.spring.dependency-management`) are declared inside `plugins {}` blocks, which Gradle
  resolves with *literal* versions — they cannot reference `gradle.properties`. The
  Spring Boot plugin version is hardcoded in the `.kts` and tracked by `springBoot3` /
  `springBoot4` in `gradle.properties` (which is what the sync-check compares and
  `bump-version.sh` should keep current). The Micronaut and dependency-management plugin
  versions are Gradle-only and have no Maven counterpart — no cross-tool sync needed.

### JUnit is root-managed via `junit-bom`

The root `pom.xml` imports `org.junit:junit-bom:${junit.version}` (`5.14.5`) and that
BOM governs `junit-jupiter` and every other JUnit artifact for the Java 11 modules
(`agent`, `maven-plugin`, `gradle-plugin`). This works because the modules declare
`junit-jupiter` with **no version** in their own `<dependencies>` and pick it up from
the inherited BOM.

> **Pitfall (do not regress):** do *not* also declare `junit-jupiter` as a version-less
> entry in the root `<dependencyManagement>` alongside the `junit-bom` import. An
> explicit entry in the same dependencyManagement **shadows** the BOM's managed version
> for that same GAV, so the children fail with
> `'dependencies.dependency.version' for junit-jupiter ... is missing`. The BOM import
> must be the only JUnit management at the root.

Modules that import their own BOMs directly (spring-boot-dependencies for spring-3/spring-4,
micronaut-platform for micronaut-4/micronaut-5) win by *nearest-wins* and are **not**
downgraded to the root's JUnit — e.g. `integration-tests-spring-4` still resolves JUnit
`6.x` from Spring Boot 4.2.0's BOM even though the root's `junit-bom` is `5.14.5`.

### Reading versions in `.kts` files

The standard pattern (already used by every Gradle module):

```kotlin
val rootProps = Properties()
rootProps.load(file("../gradle.properties").inputStream())
```

then reference a key, e.g. `rootProps["nitrite4"]`.

---

## Keeping it honest

`scripts/check-version-sync.sh` compares the values in `gradle.properties` against the
corresponding Maven `<properties>` and fails (nonzero exit) on any mismatch, so a bump
that only touches one build system is caught. Run it after bumping or before a release.

`scripts/bump-version.sh` updates the plugin version text in both files in one pass.

---

See [Local Development](local-development.md) for how both build systems are published and
consumed locally.
