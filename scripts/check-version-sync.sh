#!/usr/bin/env bash
# Verify that gradle.properties and Maven pom.xml <properties> agree on the versions
# that must stay in sync between the two build systems.
#
# See docs/version-sync.md for the rationale and the full matrix.
#
# Exit code:
#   0 — everything in sync
#   1 — at least one version drifted
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$ROOT_DIR"
source "$SCRIPT_DIR/versions.sh"

MISMATCHES=0

# check <gradle-key> <pom-file> <pom-property>
check() {
    local gkey="$1" pom="$2" pprop="$3"
    local gv pomv
    gv="$(gradle_prop "$gkey")"
    pomv="$(pom_prop "$pom" "$pprop")"
    if [ -z "$gv" ] || [ -z "$pomv" ]; then
        echo "[FAIL] $gkey: could not read value (gradle.properties '$gkey'='${gv:-<missing>}', $pom <$pprop>='${pomv:-<missing>}')"
        MISMATCHES=$((MISMATCHES + 1))
        return
    fi
    if [ "$gv" = "$pomv" ]; then
        echo "[ok]   $gkey ($pom <$pprop>): $gv"
    else
        echo "[FAIL] $gkey: gradle.properties '$gkey'=$gv  vs  $pom <$pprop>=$pomv"
        MISMATCHES=$((MISMATCHES + 1))
    fi
}

echo "=== Version sync check (gradle.properties <-> pom.xml) ==="

# Problem 1 — plugin version
check pluginVersion pom.xml revision

# Problem 2 — dependency versions
check junit-jupiter pom.xml junit.version
check nitrite4 integration-tests-micronaut/pom.xml nitrite.version
check micronaut4 integration-tests-micronaut/pom.xml micronaut.version
check jakartaAnnotation4 integration-tests-micronaut/pom.xml jakarta-annotation.version
check nitrite5 integration-tests-micronaut-5/pom.xml nitrite.version
check micronaut5 integration-tests-micronaut-5/pom.xml micronaut.version
check jakartaAnnotation5 integration-tests-micronaut-5/pom.xml jakarta-annotation.version
check springBoot3 integration-tests-spring/pom.xml spring-boot.version
check springBoot4 integration-tests-spring-4/pom.xml spring-boot.version

echo ""
if [ "$MISMATCHES" -gt 0 ]; then
    echo "FAILED: $MISMATCHES version(s) out of sync. Fix the side that drifted."
    exit 1
fi
echo "OK: all shared versions in sync."
