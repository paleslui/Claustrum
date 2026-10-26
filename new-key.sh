#!/bin/bash
# Creates Claustrum's own release key, ~/keys/claustrum-release.keystore,
# protected by a freshly generated password that is never written anywhere:
# not to a file, not to the keychain, not to the environment of anything but
# the one build below. It is shown exactly once (in this terminal, or in a
# dialog if there is no terminal) to be written on the code paper.
#
#   ./new-key.sh           create the key
#   ./new-key.sh --build   create it, then build the first signed release
#
# Lose the password and the installed app can't be updated any more: Remove
# it in the app, make a new key, provision again (README › Release key).
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
KEYSTORE="$HOME/keys/claustrum-release.keystore"

[ ! -e "$KEYSTORE" ] || { echo "$KEYSTORE gibt es schon; nichts überschrieben." >&2; exit 1; }
mkdir -p "$(dirname "$KEYSTORE")"

# 32 symbols without look-alikes (160 bits), like the unlock code, so it
# survives being written by hand. head closing the pipe is expected.
password=$(LC_ALL=C tr -dc 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789' </dev/urandom | head -c 32) || true
[ ${#password} -eq 32 ] || { echo "Passwort konnte nicht erzeugt werden." >&2; exit 1; }

CLAUSTRUM_KEYSTORE_PASSWORD="$password" "$JAVA_HOME/bin/keytool" -genkeypair -noprompt \
  -keystore "$KEYSTORE" -storetype PKCS12 -storepass:env CLAUSTRUM_KEYSTORE_PASSWORD \
  -alias claustrum -keyalg RSA -keysize 4096 -validity 36500 \
  -dname "CN=Claustrum, O=novus opus, C=CH" >/dev/null 2>&1 \
  || { rm -f "$KEYSTORE"; echo "keytool ist fehlgeschlagen." >&2; exit 1; }
chmod 600 "$KEYSTORE"

grouped=$(printf '%s' "$password" | sed -E 's/(....)/\1 /g; s/ $//')
if [ -t 1 ]; then
  echo
  echo "Keystore-Passwort: jetzt auf das Code-Papier schreiben. Es wird nirgends"
  echo "gespeichert und nie wieder angezeigt."
  echo
  echo "    $grouped"
  echo
  read -rp "Notiert? Enter drücken – danach das Terminal leeren (clear) oder schliessen. " _ </dev/tty
else
  # No terminal to show it in: a dialog, fed through stdin so the password
  # never appears in a command line.
  if ! osascript >/dev/null 2>&1 <<EOF
with timeout of 86400 seconds
  display dialog "Keystore-Passwort für Claustrum. Jetzt auf das Code-Papier schreiben: Es wird nirgends gespeichert und nie wieder angezeigt." & return & return & "$grouped" with title "Claustrum – Release-Schlüssel" buttons {"Notiert"} default button 1 with icon caution
end timeout
EOF
  then
    # Never shown means never usable: don't leave a key nobody can open.
    rm -f "$KEYSTORE"
    echo "Passwort konnte nicht angezeigt werden; Schlüssel wieder gelöscht." >&2
    exit 1
  fi
fi
echo "Schlüssel: $KEYSTORE (sichern; ohne das Passwort wertlos)"

if [ "${1:-}" = "--build" ]; then
  printf '%s\n' "$password" | ./release.sh
fi
unset password grouped
