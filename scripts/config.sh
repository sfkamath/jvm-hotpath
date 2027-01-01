#!/usr/bin/env bash
# Shared configuration for jvm-hotpath test scripts.
# Usage: source "$(dirname "${BASH_SOURCE[0]}")/config.sh"

JAVA_VERSIONS=("11.0.17" "17.0.8" "21" "25" "27")

# Check that what this checkout built is what is installed locally: each file in the Maven
# repository must be byte-identical to the build output it came from, and every installed POM
# (parent included) must declare the version of the directory it sits in. A POM hard-linked to a
# reused build file passes cmp yet can be rewritten by a later build of another version, so
# .mvn/maven.config turns hard-link installs off and the version check catches any that remain.
# Run from the repository root.
# Pass the version and whether the Gradle plugin was published (true/false); the optional third
# argument overrides the default ~/.m2/repository location. Prints one status row per file and
# returns non-zero if any is missing or differs.
check_hotpath_m2_installations() {
    local version="$1"
    local with_gradle="$2"
    local repository="${3:-$HOME/.m2/repository}"
    local group="$repository/io/github/sfkamath"
    local failed=0

    _check_hotpath_m2_file() {
        local label="$1" built="$2" installed="$3" issue=''

        if [[ ! -f "$built" ]]; then
            issue="build output missing: $built"
        elif [[ ! -f "$installed" ]]; then
            issue="not installed: $installed"
        elif ! cmp -s "$built" "$installed"; then
            issue="differs from $built"
        fi

        if [[ -z "$issue" ]]; then
            printf '✓ %s %s\n' "$label" "$version"
        else
            failed=1
            printf '✗ %s %s — %s\n' "$label" "$version" "$issue"
        fi
    }

    _check_hotpath_m2_pom_version() {
        local label="$1" pom="$2" own parent issue=''

        if [[ -f "$pom" ]]; then
            own=$(xmllint --xpath 'string(/*[local-name()="project"]/*[local-name()="version"])' "$pom")
            parent=$(xmllint --xpath \
                'string(/*[local-name()="project"]/*[local-name()="parent"]/*[local-name()="version"])' "$pom")
            if [[ -z "$own$parent" ]]; then
                issue="declares no version: $pom"
            elif [[ -n "$own" && "$own" != "$version" ]] || [[ -n "$parent" && "$parent" != "$version" ]]; then
                issue="declares ${own:-(inherited)} with parent ${parent:-(none)}: $pom"
            fi
        else
            issue="not installed: $pom"
        fi

        if [[ -z "$issue" ]]; then
            printf '✓ %s %s\n' "$label" "$version"
        else
            failed=1
            printf '✗ %s %s — %s\n' "$label" "$version" "$issue"
        fi
    }

    _check_hotpath_m2_pom_version 'Parent POM version' \
        "$group/jvm-hotpath-parent/$version/jvm-hotpath-parent-$version.pom"

    local module label
    for module in agent maven-plugin; do
        label='Agent'
        [[ "$module" == maven-plugin ]] && label='Maven plugin'
        local artifact="jvm-hotpath-$module"
        _check_hotpath_m2_file "$label JAR" \
            "$module/target/$artifact-$version.jar" "$group/$artifact/$version/$artifact-$version.jar"
        _check_hotpath_m2_file "$label POM" \
            "$module/target/.flattened-pom.xml" "$group/$artifact/$version/$artifact-$version.pom"
        _check_hotpath_m2_pom_version "$label POM version" \
            "$group/$artifact/$version/$artifact-$version.pom"
    done

    if [[ "$with_gradle" == true ]]; then
        local plugin='jvm-hotpath-gradle-plugin'
        local marker='io.github.sfkamath.jvm-hotpath.gradle.plugin'
        local publications='gradle-plugin/build/publications'
        _check_hotpath_m2_file 'Gradle plugin JAR' \
            "gradle-plugin/build/libs/$plugin-$version.jar" "$group/$plugin/$version/$plugin-$version.jar"
        _check_hotpath_m2_file 'Gradle plugin POM' \
            "$publications/pluginMaven/pom-default.xml" "$group/$plugin/$version/$plugin-$version.pom"
        _check_hotpath_m2_file 'Gradle plugin marker' \
            "$publications/jvmHotpathPluginMarkerMaven/pom-default.xml" \
            "$group/jvm-hotpath/$marker/$version/$marker-$version.pom"
        _check_hotpath_m2_pom_version 'Gradle plugin POM version' "$group/$plugin/$version/$plugin-$version.pom"
        _check_hotpath_m2_pom_version 'Gradle plugin marker version' \
            "$group/jvm-hotpath/$marker/$version/$marker-$version.pom"
    fi

    return "$failed"
}
