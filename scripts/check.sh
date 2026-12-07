#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

usage() {
  printf '%s\n' 'Usage: bash scripts/check.sh [web|markdown|links|docs|backend|all]' \
    'Runs local checks only. See PR_WORKFLOW.md for prerequisites.'
}

require_tool() {
  if ! command -v "$1" >/dev/null 2>&1; then
    printf 'Required tool is missing: %s. See PR_WORKFLOW.md.\n' "$1" >&2
    exit 127
  fi
}

check_web() {
  require_tool npm
  CI=1 PLAYWRIGHT_PORT="${PLAYWRIGHT_PORT:-3001}" npm --prefix web run check
}

check_markdown() {
  ./gradlew validateMarkdown --no-daemon
}

check_links() {
  require_tool lychee
  require_tool git
  # Match a clean CI checkout while also including new project documentation.
  # Installed dependencies and ignored build output are not repository sources.
  local markdown_files=()
  mapfile -d '' -t markdown_files < <(
    git ls-files --cached --others --exclude-standard -z -- '*.md'
  )
  if [[ ${#markdown_files[@]} -eq 0 ]]; then
    printf '%s\n' 'No project Markdown files found.' >&2
    exit 1
  fi
  lychee --verbose --no-progress -- "${markdown_files[@]}"
}

check_backend() {
  ./gradlew test jacocoTestReport --no-daemon
}

if [[ $# -gt 1 ]]; then
  usage >&2
  exit 2
fi

case "${1:-all}" in
  web) check_web ;;
  markdown) check_markdown ;;
  links) check_links ;;
  docs) check_markdown; check_links ;;
  backend) check_backend ;;
  all) check_web; check_markdown; check_links; check_backend ;;
  -h|--help) usage ;;
  *) usage >&2; exit 2 ;;
esac
