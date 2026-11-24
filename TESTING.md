# Test checklist (on the phone) — Stage 2, Phase A (Guard mode)

Run this after [setup](README.md#setup-guard-mode). Keep USB debugging on
until the list is done (the commands below need it), then switch it off. Have
the code paper and a computer with `adb` at hand.

Useful while testing:

```bash
adb shell settings get global private_dns_mode          # "hostname" while locked
adb shell settings get global private_dns_specifier     # your <id>.dns.nextdns.io
adb shell settings get secure enabled_accessibility_services   # contains ch.novusopus.claustrum/…ClaustrumGuard
adb shell dumpsys package ch.novusopus.claustrum | grep WRITE_SECURE_SETTINGS   # granted=true (optional)
adb shell dumpsys device_policy | grep -A3 "Admin (" | grep claustrum           # device admin active
adb logcat -s Claustrum ClaustrumInspector
```

ADB commands that are refused often print nothing and still exit 0. Always
check the result with a `get`.

**Tip for the condition tests:** make a test schedule for one app you don't
need (a calculator, say). Creating schedules and lowering limits works while
locked, so no unlock is needed to set up a test. Removing them afterwards does
need one.

## 0. Setup

- [ ] Fresh install, open Claustrum: the setup list shows every item, the
      required ones red. **Weiter** with a valid hostname says "Erst alle
      Pflichtpunkte erledigen".
- [ ] "Eingeschränkte Einstellungen zulassen" opens Claustrum's App info.
      Before allowing it, the Claustrum switch under Accessibility is greyed
      out (if Android restricts it); after allowing it, it works.
- [ ] Each button opens the right page: Accessibility, device admin
      activation (with the explanation text), Usage access, the notification
      prompt (refuse it → the notification settings open instead).
- [ ] Back in Claustrum, each item turns green (✓) without restarting.
- [ ] Without `WRITE_SECURE_SETTINGS` the optional item shows the `adb shell
      pm grant …` command, and "Kopieren" copies it. After running it and
      reopening Claustrum, the item says "Erteilt".
- [ ] All required items green, valid hostname: code shown, typed back,
      **Gesperrt**. "Strenger Modus" is on.

## 1. The Settings guard

Each screen, **locked**: bounces to the home screen within about a second,
with the toast "Gesperrt – Code nötig". Then **unlocked**: opens and works
normally. Try each from Settings, from Settings' search, and from Settings
reopened via Recents (it must not get stuck bouncing).

- [ ] Network & internet › **Private DNS** (the dialog).
- [ ] **Accessibility** (overview).
- [ ] Accessibility › **Claustrum** (from the overview while unlocked;
      locked, the overview already bounces).
- [ ] Security › **Device admin apps** (list).
- [ ] Claustrum's **deactivation** page (from that list while unlocked; also
      from the "can't uninstall" dialog's "deactivate" button).
- [ ] Apps › **Claustrum** (App info), and App info › **Storage & cache**.
- [ ] Long-press Claustrum's icon › App info, and drag it to **Uninstall**:
      the prompt doesn't appear (or bounces). Unlocked: Android refuses with
      "active device admin" until it's deactivated.
- [ ] System › **Developer options**, and Developer options › **Wireless
      debugging**.
- [ ] System › **Date & time**.
- [ ] Not affected, locked: Settings › Wi-Fi (Internet), Bluetooth/Connected
      devices, VPN, Display, Sound, Battery, other apps' App info. The
      Proton VPN app opens and connects.
- [ ] Phone/dialer, emergency information (lock screen › Emergency), the
      launcher and Recents always work.

If a screen isn't recognised: install the debug build, switch the
Inspector on, open that screen, and note the logged `pkg`, `class`,
`titles` and `ids`. They go into `DetectionRules.kt`.

## 2. Private DNS

With `WRITE_SECURE_SETTINGS`:

- [ ] Locked: `adb shell settings put global private_dns_mode off`, then
      `get`: back to `hostname` within a second or two.
- [ ] Locked: `adb shell settings put global private_dns_specifier dns.google`:
      back to the NextDNS host.
- [ ] Unlocked: set Private DNS to Off in Settings. "Jetzt wieder sperren":
      back on the NextDNS host. Same with the 20-minute relock (screen off,
      don't open Claustrum).
- [ ] Unlocked: open the Private DNS dialog and leave it open across the
      relock, then choose Off and save: the host comes straight back.

Without it (revoke: `adb shell pm revoke ch.novusopus.claustrum android.permission.WRITE_SECURE_SETTINGS`):

- [ ] Set Private DNS to the host by hand. Status & Einrichtung shows
      "Private DNS jetzt: <host>", no red banner.
- [ ] Unlock, set it to Off, relock: red banner "Private DNS steht nicht auf
      …", and the main screen explains that Claustrum may not set it itself.

## 3. Proton VPN gate

Claustrum depends on Android applying Private DNS while a VPN is connected.
**If any box here fails, stop** and report what you saw.

How to tell NextDNS is really in use *with your profile*: **my.nextdns.io ›
Setup** says "This device is using NextDNS with this profile", and
<https://test.nextdns.io> shows `"status": "ok"`, `"protocol": "DOT"` and a
`"profile"`.

- [ ] Proton **disconnected**: both checks pass; youtube.com is blocked.
- [ ] Proton **connected** (your usual protocol; also Stealth if you use it):
      both checks pass; youtube.com stays blocked; normal browsing works.
- [ ] NetShield on/off makes no difference.

## 4. Conditions

Each: blocks when it should, the block screen says why and until when, and
it lets go when it should. "Zum Startbildschirm" and Back both go home.

- [ ] **Time**: a window from now until in 5 minutes on today's weekday.
      Opening the app shows "Gesperrt bis HH:MM". After the end it opens
      normally, without reopening Claustrum. An app already open when the
      window starts is covered at the start, within seconds.
- [ ] **Across midnight**: a window 23:00–01:00 on today's weekday blocks at
      00:30 the next day (test once around midnight, or trust the unit
      tests).
- [ ] **Usage per hour**: limit 2 min/hour. Use the app: after about a minute
      the warning notification "Noch 1 Minute" appears, after two the block
      screen says "Stundenkontingent aufgebraucht, wieder ab HH:00". At :00
      it opens again.
- [ ] **Usage counts only with the screen on**: open the app, screen off for
      5 minutes, on again: the minutes off didn't count.
- [ ] **Usage per day**: "Tageskontingent aufgebraucht, wieder ab
      Mitternacht".
- [ ] **Opens per hour**: limit 3. Open and leave the app three times, each
      time staying out of it for more than a minute. The fourth open shows
      "3/3 Öffnungen in dieser Stunde". While the third session is still
      open it isn't interrupted.
- [ ] **Coming back is no new open**: open the app, switch to the camera,
      take a photo, come back within a minute: the count didn't go up.
- [ ] **Quick switch back**: with the block screen showing, use the
      quick-switch gesture (or Recents) to jump straight back into the
      blocked app, several times: it's covered again within about two
      seconds each time.
- [ ] **Always**: blocked, "Dauerhaft gesperrt".
- [ ] **Combined (AND)**: a time window plus 1 min/hour. Outside the window
      the app is free however long it's used. Inside, it's free for a minute,
      then blocked until the earlier of the window's end and the next :00.
- [ ] **Overlapping** schedules on the same app: blocked while either blocks;
      the block screen lists both.
- [ ] **Allowlist**: "Alle Apps ausser den gewählten" with two apps allowed,
      always: every other app with an icon is blocked; the allowed ones, the
      launcher, phone, Settings, Proton VPN, the keyboard and Claustrum
      aren't. A newly installed app is blocked too.
- [ ] **Quick Block** for 30 minutes: blocked, "Schnellsperre bis HH:MM";
      released at that time. "Unbefristet": blocked until stopped.
- [ ] **Split screen** with a blocked app in either half: block screen.
- [ ] **Picture-in-picture**: a video app with a 2 min/hour limit, played in
      PiP for 2 minutes. Opening it full screen afterwards is blocked.
- [ ] **Launchers**: a second, third-party launcher (not the default) can be
      picked and blocked; the default launcher can't be picked.
- [ ] **Unlocked**: nothing is blocked, nothing bounces; usage still counts
      (check after relocking with a usage limit).

## 5. Rollovers

- [ ] An hourly limit used up at 14:50 is free again at 15:00 (no reopening
      of Claustrum needed).
- [ ] A daily limit used up in the evening is free again at 00:00.
- [ ] Opens counted per hour start from 0 at the full hour.
- [ ] (Optional, DST weekend) a window across the clock change behaves by the
      wall clock.

## 6. Strict Mode: tightening vs. loosening (locked)

Each of these **saves** while locked:

- [ ] New schedule; enabling a disabled one.
- [ ] Adding an app (allowlist: removing an allowed app).
- [ ] Adding a weekday or a time window; making a window longer.
- [ ] Lowering a usage or open limit; switching a limit from "pro Stunde" to
      "pro Tag".
- [ ] Removing one of two conditions.
- [ ] Starting a Quick Block; extending it; adding an app to it.
- [ ] Renaming a schedule or changing its icon.

Each of these is **refused** with "Das lockert die Sperre (…). Dafür zuerst
mit dem Code entsperren." and nothing changes:

- [ ] Deleting or disabling a schedule.
- [ ] Removing an app (allowlist: allowing one more).
- [ ] Removing a weekday or window; shortening a window.
- [ ] Raising a limit; "pro Tag" → "pro Stunde".
- [ ] **Adding** a condition (e.g. a time window to an "Immer" schedule).
- [ ] Ending or shortening the Quick Block; removing an app from it.
- [ ] Switching Strict Mode off ("Den strengen Modus ausschalten geht nur
      entsperrt").

Then:

- [ ] Unlock: every one of the refused changes saves.
- [ ] Strict Mode off while unlocked, relock: loosening now saves while
      locked (and the Settings guard still works). Switch it on again
      (allowed while locked).

## 7. The code

- [ ] Wrong but complete code: "Falscher Code. Nächster Versuch in 5 s.";
      then 10 s, 30 s, 60 s. The wait survives closing and reopening
      Claustrum. A short input only shows the "32 Zeichen" hint.
- [ ] Right code (lower case, with spaces): **Entsperrt — noch 19:5x**.
- [ ] After 20 minutes, screen off and Claustrum closed: locked again, a
      blocked app is blocked again, guarded screens bounce again.
- [ ] "Jetzt wieder sperren" relocks immediately.

## 8. Reboot

- [ ] Locked, with some usage counted today: reboot, unlock the phone. A
      schedule that blocks now blocks right away, before opening Claustrum.
      The guarded screens bounce. The usage limit still knows the minutes
      used before the reboot.
- [ ] Unlocked with about 15 min left: reboot. Claustrum shows the remaining
      time, not 20:00, and relocks when it runs out.
- [ ] No red banner after a normal reboot.

## 9. Safe Mode

- [ ] Reboot into Safe Mode (long-press "Power off"). Nothing is blocked
      there (expected).
- [ ] Reboot normally and unlock the phone. Claustrum's main screen shows the
      red banner "Der Schutz war aus: … bis …". With
      `WRITE_SECURE_SETTINGS` the accessibility service is on again by
      itself; without it, a persistent notification "Claustrum-Schutz ist
      aus" appears (within about 20 minutes) until it's switched on.
- [ ] "Gesehen" on the health screen clears the banner.

## 10. Health screen

- [ ] Every item green, "Bedienungshilfe läuft", "Private DNS jetzt: <host>",
      "Soll: <host>".
- [ ] Unlock, switch the accessibility service off: health shows it red, the
      main screen shows "Der Schutz ist aus". Switch it on again (no code
      needed): green, banner gone.

## 11. Update in place

- [ ] Unlock, `./release.sh` on the Mac (the printed certificate digest
      matches the README), `adb install -r ~/Desktop/claustrum-release.apk`.
      Still unlocked with the remaining time; schedules, Quick Block and
      counters are unchanged; accessibility and device admin are still on.

## 12. Remove

Do this last, then set up again to keep using it.

- [ ] Unlock › "Claustrum entfernen …" › wrong code: "Falscher Code" plus a
      delay; nothing removed.
- [ ] Right code › **Endgültig entfernen**: "Claustrum ist entfernt", then the
      uninstall prompt (not bounced). Uninstall works. Private DNS is still
      on the NextDNS host.

## Afterwards

- [ ] Switch USB debugging off (Developer options, while unlocked).
