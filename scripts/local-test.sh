#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR/.."
source "$SCRIPT_DIR/versions.sh"
source "$SCRIPT_DIR/config.sh"

usage() {
  cat <<EOF
Usage: $0 [options] [<version>]

Build, install locally, and test the full jvm-hotpath project.

If <version> is omitted, it reads the current <revision> from pom.xml
and appends "-SNAPSHOT".

Options:
  --set-version   Also update source files (pom.xml, gradle.properties, README.md)
                  via bump-version.sh before building.
  --skip-quality  Skip the Maven quality profile.
  --skip-gradle   Skip Gradle plugin build/publish.
  --skip-project-graph
                  Skip the Maven/Gradle graph comparison from the Micronaut integration fixture.
  --help          Show this help.

Examples:
  $0                                    # build and install the current revision as a snapshot
  $0 <version>                          # build and install the supplied version
  $0 --set-version <version>            # update files, then build and install that version
EOF
  exit 1
}

SET_VERSION=false
SKIP_QUALITY=false
SKIP_GRADLE=false
CHECK_PROJECT_GRAPH=true
VERSION=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --set-version) SET_VERSION=true; shift ;;
    --skip-quality) SKIP_QUALITY=true; shift ;;
    --skip-gradle) SKIP_GRADLE=true; shift ;;
    --skip-project-graph) CHECK_PROJECT_GRAPH=false; shift ;;
    --help) usage ;;
    -*)
      if [ -z "$VERSION" ]; then
        echo "Unknown option: $1"
        usage
      fi
      ;;
    *)
      if [ -z "$VERSION" ]; then
        VERSION="$1"
      fi
      shift
      ;;
  esac
done

if [ "$SKIP_GRADLE" = true ]; then
  CHECK_PROJECT_GRAPH=false
fi

# ---- Resolve version ----
if [ -z "$VERSION" ]; then
  CURRENT=$(pom_revision)
  VERSION="${CURRENT}-SNAPSHOT"
fi

echo "========================================"
echo "  Version: $VERSION"
echo "  Set version files: $SET_VERSION"
echo "  Quality profile: $([ "$SKIP_QUALITY" = false ] && echo yes || echo no)"
echo "  Gradle plugin: $([ "$SKIP_GRADLE" = false ] && echo yes || echo no)"
echo "  Project graph check: $([ "$CHECK_PROJECT_GRAPH" = true ] && echo yes || echo no)"
echo "========================================"

# ---- Optionally update source files ----
if [ "$SET_VERSION" = true ]; then
  RELEASE_VERSION="${VERSION%-SNAPSHOT}"
  CURRENT=$(pom_revision)
  if [ "$CURRENT" != "$RELEASE_VERSION" ]; then
    echo "--- Bumping version: $CURRENT -> $RELEASE_VERSION ---"
    ./scripts/bump-version.sh "$CURRENT" "$RELEASE_VERSION"
  fi
fi

# ---- Validate shared versions ----
echo ""
echo "--- Checking Maven/Gradle version synchronization ---"
./scripts/check-version-sync.sh

echo ""
echo "--- Running full Maven build ---"
MAVEN_GOALS=(clean verify)
if [ "$SKIP_QUALITY" = false ]; then
  MAVEN_GOALS+=(-Pquality)
fi
./mvnw "${MAVEN_GOALS[@]}" -Drevision="$VERSION"

echo ""
echo "--- Installing agent and Maven plugin to maven local ---"
./mvnw install -pl agent,maven-plugin -am -DskipTests -Drevision="$VERSION"

if [ "$SKIP_GRADLE" = false ]; then
  echo ""
  echo "--- Publishing Gradle plugin to maven local ---"
  (cd gradle-plugin && JVM_HOTPATH_USE_MAVEN_LOCAL_AGENT=true ../gradlew publishToMavenLocal --no-daemon -PpluginVersion="$VERSION")
fi

if [ "$CHECK_PROJECT_GRAPH" = true ]; then
  echo ""
  echo "--- Project graph consistency check ---"
  JVM_HOTPATH_USE_MAVEN_LOCAL_AGENT=true ./gradlew :integration-tests-micronaut:test --no-daemon -PpluginVersion="$VERSION"
  ./scripts/compare-project-graphs.sh \
    integration-tests-micronaut/target/site/jvm-hotpath/execution-project-graph.json \
    integration-tests-micronaut/target/site/jvm-hotpath/execution-report.json \
    integration-tests-micronaut/build/site/jvm-hotpath/execution-project-graph.json \
    integration-tests-micronaut/build/site/jvm-hotpath/execution-report.json
fi

echo ""
echo "========================================"
echo "  All done: $VERSION"
echo "  M2 artefacts compared with this build:"
WITH_GRADLE=$([ "$SKIP_GRADLE" = false ] && echo true || echo false)
if check_hotpath_m2_installations "$VERSION" "$WITH_GRADLE"; then
  M2_CHECKS_OK=true
else
  M2_CHECKS_OK=false
fi
echo "========================================"

if [[ "$M2_CHECKS_OK" != true ]]; then
  exit 1
fi
