#!/bin/bash
# Builds the signed release APK and copies it to ~/Desktop/claustrum-release.apk.
#
# Signed with Claustrum's own key, ~/keys/claustrum-release.keystore (made
# once by ./new-key.sh). Its password exists only on the code paper: this
# script asks for it every time and passes it to this one build in memory,
# never to a file. Always the same key, or the installed device owner can't
# be updated (see README › Release key).
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
KEYSTORE="$HOME/keys/claustrum-release.keystore"
APK=app/build/outputs/apk/release/app-release.apk

[ -f "$KEYSTORE" ] || {
  echo "Kein Schlüssel unter $KEYSTORE — siehe README › Release key (./new-key.sh)." >&2
  exit 1
}

# Typed like the code: case, spaces and dashes don't matter.
read -rsp "Keystore-Passwort (vom Code-Papier): " password || true
echo
password=$(printf '%s' "$password" | tr -d ' -' | tr '[:lower:]' '[:upper:]')

# Check it against the key before touching anything, and remember which
# certificate the APK must end up signed with.
expected=$(CLAUSTRUM_KEYSTORE_PASSWORD="$password" "$JAVA_HOME/bin/keytool" -list -v \
    -keystore "$KEYSTORE" -alias claustrum -storepass:env CLAUSTRUM_KEYSTORE_PASSWORD 2>/dev/null \
  | sed -nE 's/^[[:space:]]*SHA256: ([0-9A-F:]+).*/\1/p' | tr -d ':' | tr '[:upper:]' '[:lower:]') || true
[ -n "$expected" ] || { echo "Falsches Passwort (oder kein Schlüssel 'claustrum' im Keystore)." >&2; exit 1; }

# Every release gets a higher versionCode, so it installs over the last one.
GRADLE=app/build.gradle
current=$(sed -nE 's/^[[:space:]]*versionCode[[:space:]]*=?[[:space:]]*([0-9]+).*/\1/p' "$GRADLE")
[ -n "$current" ] || { echo "versionCode nicht gefunden in $GRADLE" >&2; exit 1; }
next=$((current + 1))
sed -i '' -E "s/^([[:space:]]*versionCode[[:space:]]*=?[[:space:]]*)[0-9]+/\1$next/" "$GRADLE"
echo "versionCode $current -> $next"

# No stale APK can be mistaken for this build's. --no-daemon and an
# in-process Kotlin compiler: no background process outlives the build
# with the password in its environment.
rm -f app/build/outputs/apk/release/*.apk
CLAUSTRUM_KEYSTORE="$KEYSTORE" CLAUSTRUM_KEYSTORE_PASSWORD="$password" ./gradlew --no-daemon -q \
  -Pkotlin.compiler.execution.strategy=in-process assembleRelease
unset password

[ -f "$APK" ] || { echo "Kein signiertes APK entstanden." >&2; exit 1; }
APKSIGNER=$(ls -d "$ANDROID_HOME"/build-tools/*/apksigner | sort -V | tail -1)
actual=$("$APKSIGNER" verify --print-certs "$APK" | sed -nE 's/.*certificate SHA-256 digest: ([0-9a-f]+).*/\1/p' | head -1)
[ "$actual" = "$expected" ] || { echo "APK ist nicht mit Claustrums Schlüssel signiert ($actual)." >&2; exit 1; }

cp "$APK" ~/Desktop/claustrum-release.apk
echo
echo "Zertifikat SHA-256: $actual"
echo "APK -> ~/Desktop/claustrum-release.apk"
echo "Update on the phone: unlock Claustrum first, then  adb install -r ~/Desktop/claustrum-release.apk"
