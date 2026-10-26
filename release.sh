#!/bin/bash
# Builds the signed release APK and copies it to ~/Desktop/claustrum-release.apk.
# Signed with Cadence's release key (see keystore.properties.example): always
# the same key, or the installed device-owner app can't be updated.
set -euo pipefail
cd "$(dirname "$0")"

[ -f keystore.properties ] || {
  echo "keystore.properties fehlt — siehe keystore.properties.example" >&2
  exit 1
}
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

# Every release gets a higher versionCode, so it installs over the last one.
GRADLE=app/build.gradle
current=$(sed -nE 's/^[[:space:]]*versionCode[[:space:]]*=?[[:space:]]*([0-9]+).*/\1/p' "$GRADLE")
[ -n "$current" ] || { echo "versionCode nicht gefunden in $GRADLE" >&2; exit 1; }
next=$((current + 1))
sed -i '' -E "s/^([[:space:]]*versionCode[[:space:]]*=?[[:space:]]*)[0-9]+/\1$next/" "$GRADLE"
echo "versionCode $current -> $next"

./gradlew -q assembleRelease
cp app/build/outputs/apk/release/app-release.apk ~/Desktop/claustrum-release.apk

APKSIGNER=$(ls -d "$ANDROID_HOME"/build-tools/*/apksigner | sort -V | tail -1)
"$APKSIGNER" verify --print-certs ~/Desktop/claustrum-release.apk | grep -m1 "SHA-256" || true
echo
echo "APK -> ~/Desktop/claustrum-release.apk"
echo "Update on the phone: unlock Claustrum first, then  adb install -r ~/Desktop/claustrum-release.apk"
