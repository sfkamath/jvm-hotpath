#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR/.."
source "$SCRIPT_DIR/versions.sh"

usage() {
  cat <<EOF
Usage: $0 [options]

Fast inner loop for agent/report-ui changes: rebuilds the UI bundle, regenerates
the Micronaut 5 report fixture (JDK 25) through the actual agent shutdown path - not
a hand-rolled stand-in - then runs the frontend tests tagged @fastLoop against it.
Seconds, not the ~70s+ 'mvn clean verify -Pquality' full reactor build.

@fastLoop tests are regression coverage for defects found this way (e.g. the
live-status badge falsely claiming Live for a finished build's report). Tag a new
Playwright test with { tag: '@fastLoop' } to add it to this loop.

Options:
  --all-fixtures  Also regenerate the Spring and Micronaut 4 fixtures (the only ones
                  on JDK < 25) and point the @fastLoop specs at Micronaut 4.
  --all-e2e       Run the full agent/report-ui Playwright suite instead of just
                  @fastLoop. Implies --all-fixtures: the other specs read them.
  --help          Show this help.
EOF
  exit 1
}

GREP_ARGS=(--grep "@fastLoop")
ALL_FIXTURES=false
for arg in "$@"; do
  case "$arg" in
    --all-fixtures) ALL_FIXTURES=true ;;
    --all-e2e) GREP_ARGS=(); ALL_FIXTURES=true ;;
    --help) usage ;;
    *) echo "Unknown option: $arg" >&2; usage ;;
  esac
done

# Corepack picks the pnpm version from the working directory, so run it inside the project.
ui_pnpm() {
  (cd agent/report-ui && corepack pnpm "$@")
}

echo "==> Rebuilding report-ui bundle"
ui_pnpm run build

echo "==> Regenerating report fixtures (agent's real shutdown path, skipping each module's own e2e run)"
if [[ "$ALL_FIXTURES" == true ]]; then
  FIXTURE_MODULES=integration-tests-spring,integration-tests-micronaut
  if has_java25_its; then FIXTURE_MODULES+=,integration-tests-micronaut-5; fi
elif has_java25_its; then
  FIXTURE_MODULES=integration-tests-micronaut-5
else
  echo "The Micronaut 5 fixture needs JDK 25 (found $(java_major)); use --all-fixtures." >&2
  exit 1
fi
./mvnw -q integration-test -pl "$FIXTURE_MODULES" -am

echo "==> Running frontend tests"
E2E_FIXTURES="$FIXTURE_MODULES" ui_pnpm exec playwright test "${GREP_ARGS[@]}" --reporter=list
