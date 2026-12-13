#!/usr/bin/env bash
set -euo pipefail

# Guarded Android release script. Refuses to tag unless the working tree is
# clean, HEAD is pushed to origin/main, and android/app/build.gradle matches
# the requested version tag. Pushing the tag triggers CI to build and attach
# the universal APK directly from committed source.

if [[ $# -ne 1 ]]; then
  echo "Usage: $0 <version>   (e.g. $0 0.2.4)" >&2
  exit 1
fi

VER="${1#v}"
TAG="v${VER}"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [[ -n "$(git status --porcelain)" ]]; then
  echo "ERROR: Working tree has uncommitted changes. Commit and push before releasing." >&2
  git status -sb >&2
  exit 1
fi

BRANCH="$(git rev-parse --abbrev-ref HEAD)"
if [[ "$BRANCH" != "main" ]]; then
  echo "ERROR: Must release from main (currently on $BRANCH)." >&2
  exit 1
fi

git fetch origin main --quiet
LOCAL_SHA="$(git rev-parse HEAD)"
REMOTE_SHA="$(git rev-parse origin/main)"
if [[ "$LOCAL_SHA" != "$REMOTE_SHA" ]]; then
  echo "ERROR: Local HEAD ($LOCAL_SHA) does not match origin/main ($REMOTE_SHA). Push first." >&2
  exit 1
fi

GRADLE_VER="$(grep -oE 'versionName\s+"[^"]+"' android/app/build.gradle | head -1 | sed -E 's/.*"([^"]+)"/\1/')"
if [[ "$GRADLE_VER" != "$VER" ]]; then
  echo "ERROR: android/app/build.gradle versionName is \"$GRADLE_VER\", expected \"$VER\"." >&2
  exit 1
fi

if git rev-parse "$TAG" >/dev/null 2>&1; then
  echo "ERROR: Tag $TAG already exists." >&2
  exit 1
fi

git tag -a "$TAG" -m "Release $TAG"
git push origin "$TAG"
echo "Pushed tag $TAG at $LOCAL_SHA. GitHub Actions will build and publish the release APK."
