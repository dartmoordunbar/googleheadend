#!/usr/bin/env bash
# Build a release and produce dist/update.json + dist/live-tv-<version>.apk for the in-app updater.
#
#   tools/publish-update.sh 0.3.1 "Guide search, reminders"
#
# Bumps versionCode/versionName in app/build.gradle.kts. If UPDATE_DEST is set (an scp
# target such as user@fileserver:/srv/live-tv/), the files are copied there too.
set -euo pipefail
cd "$(dirname "$0")/.."
. ./env.sh

NAME=${1:?usage: publish-update.sh <versionName> [notes]}
NOTES=${2:-}
GRADLE=app/build.gradle.kts

CODE=$(grep -oP '\?: \K[0-9]+(?=$)' "$GRADLE" | head -1)
CODE=$((CODE + 1))
sed -i -E "s/(\?\.toInt\(\) \?: )[0-9]+/\1$CODE/; s/(as String\?\) \?: )\"[^\"]*\"/\1\"$NAME\"/" "$GRADLE"

./gradlew -q :app:assembleRelease

mkdir -p dist
APK="live-tv-$NAME.apk"
cp app/build/outputs/apk/release/app-release.apk "dist/$APK"
python3 - "$CODE" "$NAME" "$APK" "$NOTES" > dist/update.json <<'EOF'
import json, sys
code, name, apk, notes = sys.argv[1:]
print(json.dumps({"versionCode": int(code), "versionName": name, "apk": apk, "notes": notes}, indent=2))
EOF

echo "Built version $NAME (code $CODE):"
ls -la dist/update.json "dist/$APK"
if [[ -n "${UPDATE_DEST:-}" ]]; then
  scp "dist/$APK" dist/update.json "$UPDATE_DEST"
  echo "Copied to $UPDATE_DEST"
else
  echo "Copy dist/update.json and dist/$APK to the update folder on your server."
fi
