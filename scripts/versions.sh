#!/usr/bin/env bash
# Version readers shared by the build scripts.
# Usage: source "$(dirname "${BASH_SOURCE[0]}")/versions.sh"

VERSIONS_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# Read a value from a Maven pom.xml <property> by name.
pom_prop() {
    local pom="$1"
    local prop="$2"
    sed -n "s/.*<${prop}>\(.*\)<\/${prop}>.*/\1/p" "$pom" | head -1
}

# Read a value from the root gradle.properties by key.
gradle_prop() {
    local key="$1"
    awk -F= -v k="$key" '$1 == k { gsub(/^[ \t]+|[ \t]+$/, "", $2); print $2; exit }' "$VERSIONS_ROOT/gradle.properties"
}

# The project version: <revision> in the root pom.xml.
pom_revision() {
    pom_prop "$VERSIONS_ROOT/pom.xml" revision
}

# Major version of the given Java version string, or of the active `java` when omitted.
# "11.0.17" -> 11, "25" -> 25, "1.8.0_392" -> 8.
java_major() {
    local version="${1:-}"
    if [[ -z "$version" ]]; then
        version="$(java -version 2>&1 | head -1 | sed -n 's/.*version "\([^"]*\)".*/\1/p')"
    fi
    version="${version#1.}"
    echo "${version%%[._-]*}"
}

# Whether integration-tests-micronaut-5 can build: it compiles with release 25, and the it-java25
# profile that holds it activates on JDK [25,). Takes a Java version string, or checks the active
# `java` when omitted.
has_java25_its() {
    (( $(java_major "${1:-}") >= 25 ))
}
