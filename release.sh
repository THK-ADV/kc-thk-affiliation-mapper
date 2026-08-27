#!/usr/bin/env bash

set -euo pipefail

cd "$(dirname "$0")"

VERSION="${1:-}"
VERSION="${VERSION#v}"
TAG="v${VERSION}"

if [[ -z "$VERSION" ]]; then
  echo "Usage: $0 <version>" >&2
  echo "Example: $0 1.0.0" >&2
  exit 2
fi

if [[ ! "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z]+)*$ ]] \
  || [[ "$VERSION" =~ [Ss][Nn][Aa][Pp][Ss][Hh][Oo][Tt] ]]; then
  echo "Invalid release version: $VERSION" >&2
  exit 2
fi

for command in git gh mvn; do
  if ! command -v "$command" >/dev/null 2>&1; then
    echo "Required command not found: $command" >&2
    exit 1
  fi
done

if [[ -n "$(git status --porcelain)" ]]; then
  echo "The working tree is not clean. Commit or stash all changes first." >&2
  exit 1
fi

BRANCH="$(git branch --show-current)"
if [[ "$BRANCH" != "main" ]]; then
  echo "Releases must be created from main, not $BRANCH." >&2
  exit 1
fi

gh auth status --hostname github.com >/dev/null
REPOSITORY="$(gh repo view --json nameWithOwner --jq .nameWithOwner)"

git fetch --quiet origin main --tags
if [[ "$(git rev-parse HEAD)" != "$(git rev-parse origin/main)" ]]; then
  echo "Local main does not match origin/main. Push or pull before releasing." >&2
  exit 1
fi

if git rev-parse --quiet --verify "refs/tags/$TAG" >/dev/null \
  || gh release view "$TAG" --repo "$REPOSITORY" >/dev/null 2>&1; then
  echo "Tag or release $TAG already exists." >&2
  exit 1
fi

mvn -Drevision="$VERSION" clean verify

JAR="target/campus-affiliation-mapper-${VERSION}.jar"
if [[ ! -f "$JAR" ]]; then
  echo "Expected JAR was not created: $JAR" >&2
  exit 1
fi

gh release create "$TAG" "$JAR" \
  --repo "$REPOSITORY" \
  --target main \
  --title "$TAG" \
  --generate-notes

gh release view "$TAG" --repo "$REPOSITORY" --json url --jq .url
