#!/usr/bin/env bash
# Build a signed release locally and publish it as a GitHub release (live-tv.apk + update.json).
#
#   tools/release-github.sh 0.3.7
#
# The TV's Update URL: https://github.com/<owner>/<repo>/releases/latest/download/update.json
# Needs keystore/live-tv.keystore (installed copies only accept updates signed with it) and
# a clean, pushed main branch: the release tag is created on the current commit.
set -euo pipefail
cd "$(dirname "$0")/.."
. ./env.sh

NAME=${1:?usage: release-github.sh <X.Y.Z>}
[[ $NAME =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] || { echo "Version must look like 1.2.3" >&2; exit 1; }
# 1.2.3 -> 10203: always increases with the version number.
CODE=$((BASH_REMATCH[1] * 10000 + BASH_REMATCH[2] * 100 + BASH_REMATCH[3]))
TAG="v$NAME"

[[ -f keystore/live-tv.keystore ]] || { echo "keystore/live-tv.keystore is missing" >&2; exit 1; }
[[ -z "$(git status --porcelain)" ]] || { echo "Commit your changes first" >&2; exit 1; }
git fetch -q origin main
[[ "$(git rev-parse HEAD)" == "$(git rev-parse origin/main)" ]] || { echo "Push main first" >&2; exit 1; }

./gradlew -q :app:assembleRelease -PversionCode="$CODE" -PversionName="$NAME"

OUT=$(mktemp -d)
cp app/build/outputs/apk/release/app-release.apk "$OUT/live-tv.apk"
REPO=$(gh repo view --json nameWithOwner -q .nameWithOwner)
python3 - "$CODE" "$NAME" "https://github.com/$REPO/releases/tag/$TAG" > "$OUT/update.json" <<'PY'
import json, sys
code, name, url = sys.argv[1:]
print(json.dumps({"versionCode": int(code), "versionName": name, "apk": "live-tv.apk", "notes": f"See {url}"}, indent=2))
PY

gh release create "$TAG" "$OUT/live-tv.apk" "$OUT/update.json" \
  --target "$(git rev-parse HEAD)" --title "Live TV $NAME" --generate-notes
echo "Published $TAG (versionCode $CODE)"
