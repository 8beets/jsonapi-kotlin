#!/usr/bin/env bash
set -euo pipefail
case "${1:-}" in
  patch|minor|major) ;;
  *) echo "Expected patch, minor or major" >&2; exit 1 ;;
esac

# A tag may already exist even if registry publication failed.
base=$(
  {
    echo 0.0.0
    if [[ -f package.json ]]; then node -p 'require("./package.json").version'; fi
    git tag --list 'v*' | sed -nE 's/^v([0-9]+\.[0-9]+\.[0-9]+)$/\1/p'
  } | sort -V | tail -1
)
tool="$PWD/.github/release/node_modules/.bin/release-it"
# Keep the synthetic version source separate from package and Gradle metadata.
work=$(mktemp -d)
printf '{"private":true,"version":"%s"}\n' "$base" > "$work/package.json"
version=$(cd "$work" && "$tool" "$1" --ci --no-git --no-npm.publish --release-version)
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
echo "$version"
