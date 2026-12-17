#!/usr/bin/env bash
set -euo pipefail

render() {
  if command -v glow >/dev/null 2>&1; then
    glow - <<< "$1"
  else
    printf '%s\n' "$1"
  fi
}

part="${1:-patch}"
current=$(grep -E '^kaijuVersion=' gradle.properties | cut -d= -f2)
IFS='.' read -r major minor patch <<< "$current"

case "$part" in
  patch) next="$major.$minor.$((patch + 1))" ;;
  minor) next="$major.$((minor + 1)).0" ;;
  major) next="$((major + 1)).0.0" ;;
  *) next="$part" ;;
esac

render "# Kaiju Version Bump: \`$current\` -> \`$next\`
- [ ] Update version files
- [ ] Regenerate \`testing-call.gif\`"

sed -i "s/^kaijuVersion=.*/kaijuVersion=$next/" gradle.properties
sed -i "s/^  version: .*/  version: $next/" src/docs/openapi.yaml
sed -i "s/version = \".*\"/version = \"$next\"/" src/main/java/lol/pbu/Application.java

render "- [x] Updated \`gradle.properties\`, \`src/docs/openapi.yaml\`, and \`Application.java\`
- [ ] Regenerating \`testing-call.gif\` with \`vhs testing-call.tape\`..."

vhs testing-call.tape

render "## Done
- [x] Bumped version: \`$current\` -> \`$next\`
- [x] Regenerated \`testing-call.gif\`"
