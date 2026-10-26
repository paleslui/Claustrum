#!/bin/bash
# Builds the debug APK and copies it to ~/Desktop/claustrum-debug.apk.
# It installs as a separate app (ch.novusopus.claustrum.debug), so trying it
# never touches the provisioned release build.
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

./gradlew -q assembleDebug
cp app/build/outputs/apk/debug/app-debug.apk ~/Desktop/claustrum-debug.apk
echo "APK -> ~/Desktop/claustrum-debug.apk"
