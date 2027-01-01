#!/usr/bin/env bash
set -euo pipefail

if [ $# -ne 2 ]; then
  echo "Usage: $0 <old-version> <new-version>"
  echo "Example: $0 0.2.12 0.2.13"
  exit 1
fi

OLD="$1"
NEW="$2"

# Escape dots for sed
OLD_ESC="${OLD//./\\.}"

FILES=(
  gradle.properties
  pom.xml
  README.md
  docs/local-development.md
)

for f in "${FILES[@]}"; do
  if [ -f "$f" ]; then
    if sed --version >/dev/null 2>&1; then
      sed -i "s/${OLD_ESC}/${NEW}/g" "$f"
    else
      sed -i '' "s/${OLD_ESC}/${NEW}/g" "$f"
    fi
    echo "Updated $f"
  else
    echo "SKIP: $f not found"
  fi
done

echo "Done. Review changes with: git diff"
