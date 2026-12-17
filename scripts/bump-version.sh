#!/usr/bin/env bash
set -euo pipefail

part="${1:-patch}"
current=$(grep -E '^kaijuVersion=' gradle.properties | cut -d= -f2)
IFS='.' read -r major minor patch <<< "$current"

case "$part" in
  patch) next="$major.$minor.$((patch + 1))" ;;
  minor) next="$major.$((minor + 1)).0" ;;
  major) next="$((major + 1)).0.0" ;;
  *) next="$part" ;;
esac

sed -i "s/^kaijuVersion=.*/kaijuVersion=$next/" gradle.properties
sed -i "s/^  version: .*/  version: $next/" src/docs/openapi.yaml
sed -i "s/version = \".*\"/version = \"$next\"/" src/main/java/lol/pbu/Application.java

echo "Bumped version: $current -> $next"
