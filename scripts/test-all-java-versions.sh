#!/usr/bin/env bash
# Run the Maven and Gradle test matrix across the configured local JDKs.
# Usage: ./test-all-java-versions.sh [--verbose]

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"

source "$SCRIPT_DIR/config.sh"

verbose=false
for arg in "$@"; do
    case "$arg" in
        --verbose|-v) verbose=true ;;
    esac
done

java_homes=()
for java_version in "${JAVA_VERSIONS[@]}"; do
    java_homes+=("$(jenv prefix "$java_version")")
done

matrix_jdks=$(IFS=,; printf '%s' "${java_homes[*]}")
cd "$PROJECT_ROOT"
jenv exec ./mvnw -f test-matrix/pom.xml test \
    "-Dmatrix.java.homes=$matrix_jdks" "-Dmatrix.verbose=$verbose"
