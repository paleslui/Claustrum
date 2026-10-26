# Test checklist (on the phone)

Run this after provisioning (see [README](README.md#set-up-a-device-provisioning)),
with **hardened mode off**, so ADB stays available. Tick every box before you
switch hardened mode on. Have the code paper and a computer with `adb` at hand.

Useful while testing:

```bash
adb shell dpm list-owners                               # Claustrum should be device owner
adb shell settings get global private_dns_mode          # "hostname" while locked
adb shell settings get global private_dns_specifier     # your <id>.dns.nextdns.io
adb shell dumpsys device_policy | grep -A8 -i "restrictions"
adb shell bmgr activated                                 # backup service: should stay "activated"
```

ADB commands that are refused print nothing and still exit 0. Always check the
result with a `get`, never trust the exit code.

## 0. Starting point

- [ ] Claustrum shows **Gesperrt — DNS: `<id>.dns.nextdns.io`**.
- [ ] "Private DNS jetzt:" shows the same host.
- [ ] "Aktive Sperren: Private DNS, abgesicherter Modus, Nutzer hinzufügen".
- [ ] "Gehärteter Modus: aus (ADB bleibt verfügbar)".
- [ ] No red error text.
- [ ] `adb shell bmgr activated` says the backup manager is activated. Android
      switches it off when an app becomes device owner; Claustrum turns it back on.

## 1. Proton VPN gate (do this first)

Claustrum depends on Android applying Private DNS while a VPN is connected.
**If any box here fails, stop.** Don't harden, don't work around it. Report
what you saw: Claustrum can't do its job alongside Proton VPN as built.

How to tell NextDNS is really in use *with your profile*. A plain "ok" on
test.nextdns.io isn't enough, because a mistyped profile ID also says "ok":

- Open **my.nextdns.io › Setup** in the phone's browser. The banner must say
  **"This device is using NextDNS with this profile."**
- <https://test.nextdns.io> must show `"status": "ok"`, `"protocol": "DOT"` and a
  `"profile"` field. `"DOH"` means the browser did its own DNS; `"unconfigured"`
  means NextDNS isn't in use.

- [ ] Proton VPN **disconnected**: both checks above pass. youtube.com is blocked
      in the browser, and the YouTube app can't load videos.
- [ ] Proton VPN **connected** (your usual protocol, e.g. WireGuard; also Stealth
      if you use it): both checks pass again.
- [ ] With Proton VPN connected, youtube.com stays blocked in the browser and in the
      YouTube app.
- [ ] With Proton VPN connected, normal browsing still works (DNS resolves at all).
- [ ] Proton NetShield on/off makes no difference to the above. (Proton may warn
      that Private DNS overrides its DNS. That's expected, and it's the point.)

## 2. The lock blocks the Private DNS screen

- [ ] Settings › Network & internet › **Private DNS**: greyed out or "blocked by
      admin", can't be changed.
- [ ] `adb shell settings put global private_dns_mode off`, then
      `adb shell settings get global private_dns_mode`: still `hostname`. Android
      refuses the write silently while the restriction is set.
- [ ] Power menu: long-press **Power off** gives no "Reboot to safe mode".
- [ ] Settings › System › Multiple users: you can't add a user or guest.
- [ ] Proton VPN still connects normally.

## 3. Wrong code → growing delay

- [ ] Type a wrong but complete code (change the last character). You see
      "Falscher Code. Nächster Versuch in 5 s." and **Entsperren** stays disabled
      until the countdown ends.
- [ ] Second wrong code: 10 s. Third: 30 s. Fourth: 60 s.
- [ ] During a wait, close Claustrum (swipe it away) and reopen it. The wait is
      still running.
- [ ] A short input (e.g. 10 characters) only shows the "32 Zeichen" hint, with
      no new delay.

## 4. Right code unlocks

- [ ] Type the right code, in lower case with spaces or dashes. You see
      **Entsperrt — noch 19:5x**.
- [ ] "Aktive Sperren: abgesicherter Modus, Nutzer hinzufügen". The Private DNS
      screen can be changed now.
- [ ] Still blocked while unlocked: the power menu offers no "Reboot to safe
      mode", and Settings › System › Multiple users can't add a user or guest.
- [ ] `adb devices` still works (hardened mode is off).
- [ ] Settings are visible: hostname, "Neuen Code erzeugen", "Gehärteter Modus",
      "Claustrum entfernen …".

## 5. Auto-relock after 20 minutes restores the DNS host

- [ ] While unlocked, set Settings › Private DNS to **Off**. (Repeat the test once
      with a different host, e.g. `dns.google`.)
- [ ] Leave Claustrum closed, screen off, phone idle. Wait 20 minutes from the
      unlock.
- [ ] Without opening Claustrum: the Private DNS screen is locked again and shows
      your NextDNS host. `adb shell settings get global private_dns_mode` says
      `hostname` and `private_dns_specifier` is the NextDNS host. Check both:
      "Off" leaves the old specifier in place.
- [ ] Open Claustrum: **Gesperrt**, no red error text. test.nextdns.io says `ok`.
- [ ] "Jetzt wieder sperren" during an unlock relocks immediately and also
      restores a changed host.

## 6. Relock while offline

- [ ] Unlock, set Private DNS to Off, switch on **airplane mode**, tap "Jetzt
      wieder sperren".
- [ ] The restrictions are back at once ("Aktive Sperren: …"). After up to about
      20 s, Private DNS is back on the NextDNS host as well. A note says Android
      couldn't check NextDNS (offline?) and the host was set anyway.
- [ ] Airplane mode off: browsing works and youtube.com is blocked.

## 6b. The usual tricks while unlocked

Each starts unlocked and ends with "Jetzt wieder sperren" (or the 20-minute relock).

- [ ] **Network cut:** set Private DNS to Off, then revoke Claustrum's Network
      permission (GrapheneOS: App info › Permissions › Network). Relock: the
      NextDNS host is back anyway. Afterwards grant the permission again.
- [ ] **Broken server:** set Private DNS to a host that doesn't exist (e.g.
      `nope.invalid`). Relock: the NextDNS host is back.
- [ ] **Open dialog:** open Settings › Private DNS and leave the dialog open until
      the 20-minute relock has happened. Then choose Off and save; the dialog may
      allow it. Within about 20 minutes of phone use, or as soon as you open
      Claustrum, the NextDNS host is back.

## 7. Reboot keeps the lock

- [ ] Locked: reboot. Before opening Claustrum, the Private DNS screen is still
      locked, and safe mode is still unavailable from the power menu.
- [ ] Open Claustrum: still **Gesperrt**.
- [ ] Unlocked, with about 15 min left: reboot. Claustrum shows the remaining time,
      not 20:00. The phone relocks when that time runs out.
- [ ] Same again, but after the reboot set the clock back by 10 minutes (Settings ›
      System › Date & time, automatic off). The relock still comes on time.
      Afterwards switch automatic time back on.

## 8. Update in place

- [ ] Unlock, then `./release.sh` on the Mac (it asks for the key password from
      the paper; a wrong one is refused before anything changes) and
      `adb install -r ~/Desktop/claustrum-release.apk`. It installs without a
      signature error, and the printed certificate digest matches the README.
- [ ] Claustrum is still unlocked with the remaining time, and relocks on time.

## 9. Remove works cleanly

Do this last, then provision again to keep using it.

- [ ] Unlock › "Claustrum entfernen …" › a wrong code gives "Falscher Code" plus a
      delay, and nothing is removed.
- [ ] The right code › **Endgültig entfernen**: "Claustrum ist kein Device Owner
      mehr", then the uninstall prompt.
- [ ] Uninstall. `adb shell dpm list-owners` lists nothing. The Private DNS screen
      can be changed, safe mode is offered again, and users can be added.
- [ ] Private DNS is still on your NextDNS host until you change it.

## Later: hardened mode

Only after everything above has passed:

- [ ] Unlock › Einstellungen › **Gehärteter Modus** on › "Jetzt wieder sperren".
- [ ] "Aktive Sperren" now also lists Debugging/ADB. `adb devices` shows nothing,
      and USB debugging is greyed out.
- [ ] Unlock again. Developer options › USB debugging on. `adb devices` works.
