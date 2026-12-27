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

# A release is signed only from a commit that is committed, pushed and
# reviewed, so every APK on the phone matches public source in git history.
# Claustrum holds accessibility, device admin and secure-settings rights:
# nothing unreviewed may ever be signed with its key.
if [ -n "$(git status --porcelain)" ]; then
  echo "Nicht freigegeben: Es gibt uncommittete Änderungen (git status). Erst committen und pushen." >&2
  exit 1
fi
git fetch -q origin
if [ "$(git rev-parse HEAD)" != "$(git rev-parse origin/main)" ]; then
  echo "Nicht freigegeben: HEAD ist nicht origin/main. Erst pushen (oder auf origin/main wechseln)." >&2
  exit 1
fi
last=$(git describe --tags --abbrev=0 --match 'v*' 2>/dev/null || true)
echo "Freigabe für Commit $(git rev-parse --short HEAD)."
if [ -n "$last" ]; then
  echo "Änderungen seit $last:"
  git --no-pager log --format='  %h %an  %s' "$last..HEAD"
  git --no-pager diff --stat "$last..HEAD" | tail -1
else
  echo "Erste getaggte Release: der ganze Verlauf gehört dazu."
fi
read -rp "Sind diese Änderungen von dir geprüft und gewollt? (ja/nein): " ok
[ "$ok" = "ja" ] || { echo "Abgebrochen." >&2; exit 1; }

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
# A failed build must not leave the bump behind (the next run demands a clean tree).
trap 'git checkout -q -- "$GRADLE"' ERR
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

trap - ERR
# Record exactly what was released: the bump as a commit, and a tag on it.
name=$(sed -nE "s/^[[:space:]]*versionName[[:space:]]*=?[[:space:]]*'([^']+)'.*/\1/p" "$GRADLE")
git commit -q -m "Release $name (versionCode $next)" -- "$GRADLE"
git tag -a "v$name-$next" -m "Claustrum $name, versionCode $next, certificate $actual"
cp "$APK" ~/Desktop/claustrum-release.apk
echo
echo "Release-Commit und Tag v$name-$next sind lokal. Veröffentlichen mit:  git push origin main --follow-tags"
echo "APK SHA-256: $(shasum -a 256 "$APK" | cut -d' ' -f1)"
echo "Zertifikat SHA-256: $actual"
echo "APK -> ~/Desktop/claustrum-release.apk"
echo "Update on the phone: unlock Claustrum first, then  adb install -r ~/Desktop/claustrum-release.apk"
