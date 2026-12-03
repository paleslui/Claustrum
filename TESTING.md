# Test checklist (on the phone) — Stage 2, Phases A and B (Guard mode)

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
adb logcat -s Claustrum
adb shell cmd notification allow_listener ch.novusopus.claustrum/ch.novusopus.claustrum.ClaustrumNotifications   # notification access, if Settings won't
adb shell dumpsys location | grep -i claustrum         # location requests while a place condition exists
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
- [ ] "Benachrichtigungszugriff" (optional) opens Claustrum's page under
      notification access. There is no location item yet (it appears once a
      schedule needs it).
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

If a screen isn't recognised: unlock, main screen › Inspector › on, open
that screen, back to the Inspector › Kopieren. The entry's `pkg`, `class`,
`titles` and `ids` go into `DetectionRules.kt` (see B9).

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

## B1. Websites and keywords

Test schedule "Web", Always, no apps, websites `example.com` and
`wikipedia.org`, keyword `casino`. Locked:

- [ ] In **Vanadium**: example.com, www.example.com and a subdomain page
      (de.wikipedia.org) each go Back, then the block screen "example.com ist
      gesperrt" (with the browser's icon). news.ch opens normally.
- [ ] Typing `casino` into the address bar: block screen "Diese Seite ist
      gesperrt" while typing (expected).
- [ ] A page whose **title** contains "Casino" (search for one, open a
      result): blocked.
- [ ] The same in Brave, and in a Firefox-family browser if installed.
      If one isn't caught: unlock, Inspector on, open the page, and look
      for the browser's line `Adresse=… host=… Titel=…`. `keine Adressleiste`
      instead: the address bar's view ID is wrong (see the window's `ids`).
- [ ] Scroll a page down until the address bar hides, then follow a link to
      example.com: still blocked.
- [ ] **Andere Browser sperren** on, with a browser installed that isn't
      supported (DuckDuckGo, say): the editor lists it; locked, it's blocked
      as an app while the schedule blocks; Vanadium isn't.
- [ ] **Time window** + website: example.com is free outside the window.
- [ ] **Usage limit** 2 min/hour on a schedule with an app and its website
      (e.g. Wikipedia app + wikipedia.org): a minute in the app plus a minute
      on the site use it up; both are blocked, "Stundenkontingent
      aufgebraucht".
- [ ] **Allowlist** schedule with Vanadium allowed and reddit.com as a
      website: Vanadium opens, reddit.com in it is blocked.
- [ ] Unlocked: nothing blocked; time on a named site still counts (see the
      statistics), other sites don't appear anywhere.

## B2. Notifications

- [ ] Schedule with a messaging app, "Benachrichtigungen ausblenden" on,
      "Öffnen sperren" off, Always. Saving without notification access says
      it's missing; Status & Einrichtung shows it required (red), the main
      screen's banner too. Grant it.
- [ ] Locked: a message to that app shows no notification (or it vanishes at
      once); one already in the shade disappears within a minute. The app
      itself opens normally.
- [ ] Calls, the alarm clock and a playing media notification are untouched.
- [ ] Unlocked: notifications come through. After relocking, those still in
      the shade go within a minute.
- [ ] A time window: notifications come through outside it.
- [ ] Locked: Settings › Notifications › Device & app notifications (or
      "Notification access") bounces; unlocked it opens. With Claustrum's
      access switched off, the page opens locked too (to switch it back on).

## B3. Location and Wi-Fi

- [ ] Add a **place** condition: Android asks for the location (only now),
      then Claustrum explains "Immer erlauben" and opens the page. Locating
      fills in the coordinates (± metres shown). Radius 200 m, "im Kreis".
- [ ] At that place, locked: the schedule blocks ("Am gewählten Ort"). Walk
      or drive out of the circle: released within a few minutes (a new fix is
      needed). Back in: blocked again.
- [ ] "Ausserhalb" instead: the opposite.
- [ ] Location switched off (quick settings): the place is unknown. Without
      "unbekannt zählt als erfüllt" the schedule doesn't block; with it, it
      does ("Standort unbekannt").
- [ ] **Wi-Fi**: "Aktuelles WLAN übernehmen" fills in the network's name.
      Connected: blocks ("Im WLAN „…“"); Wi-Fi off: released within seconds.
- [ ] With network location off (GrapheneOS default), indoors: note how long
      a first fix takes, and whether the place stays unknown.
- [ ] Locked, once "Immer erlauben" is granted: Claustrum's location
      permission page bounces; Status & Einrichtung shows location green.

## B4. Strict Mode's extras

Main screen › "Extras des strengen Modus". Switch each on while locked
(allowed), test it locked, then try to switch it off locked (refused,
"„…“ aus"), and check it's gone while unlocked.

- [ ] **Installieren sperren**: installing an APK from Files: the system
      prompt "Möchtest du diese App installieren?" bounces. In GrapheneOS
      Apps, Aurora or F-Droid, an app page with "Installieren" bounces; the
      updates list doesn't. Updating an installed app (newer APK) still works.
- [ ] **Deinstallieren sperren**: uninstalling any app (long-press › App info
      › Uninstall, or drag to Uninstall) bounces.
- [ ] **Übersicht sperren**: the Recents gesture/button bounces to the home
      screen. The home screen itself never bounces (if it does: unlock,
      Inspector on, and compare the launcher's `ids` on the home screen and
      in Recents; only Recents should show `wäre gesperrt: Übersicht`. The
      loop breaker stops a bounce loop within 10 s).
- [ ] **Ganze Einstellungen sperren**: Settings from the launcher bounces;
      quick settings › long-press Wi-Fi opens the Internet page, and
      Bluetooth, VPN and Network & internet stay open.
- [ ] **Wartezeit** 2 min: the right code shows "Code richtig – entsperrt in
      1:59", counting down; the unlock button is disabled. After 2 minutes:
      unlocked, notification "Claustrum ist entsperrt", also with the app
      closed. "Warten abbrechen" gives it up. A reboot during the wait drops it.
- [ ] **Nur am Ladegerät**: unplugged, the code is refused without counting
      as a wrong attempt ("Entsperren geht nur am Ladegerät"); plugged in, it
      unlocks. With a cooldown, unplugging before it ends cancels it with a
      notification.
- [ ] **Nur ausserhalb der Zeitpläne**: inside a schedule's window the code
      is refused, "erst … ab HH:MM"; the locked screen shows the time. An
      "Immer" schedule alone doesn't stop the code.
- [ ] Strict Mode off (unlocked), relock: none of the extras apply.

## B5. Strict Mode, Phase B rules (locked)

Saves while locked:

- [ ] Adding a website or keyword; replacing `m.example.com` by
      `example.com`; "Andere Browser sperren" on.
- [ ] "Benachrichtigungen ausblenden" on; "Öffnen sperren" on.
- [ ] A bigger radius ("im Kreis"); one more Wi-Fi network; "unbekannt zählt
      als erfüllt" on.

Refused while locked:

- [ ] Removing a website or keyword; `example.com` → `m.example.com`.
- [ ] "Andere Browser sperren", "Benachrichtigungen ausblenden" or "Öffnen
      sperren" off.
- [ ] A smaller radius; removing a network; adding a place or Wi-Fi
      condition to an existing schedule (adding a condition loosens).

## B6. Statistics

- [ ] "Statistik" › Tag: today's bars per hour, screen time, opens, blocked
      attempts, hidden notifications; the list per app, named websites as
      "Website …", keyword blocks as "Stichwort „…“". ‹ › go to other days,
      not past today.
- [ ] Woche: seven bars Mo–So.
- [ ] "Statistik löschen" locked: everything before today is gone, today's
      stays (and a used-up limit stays used up). Unlocked: everything goes.

## B7. Widgets

- [ ] Add "Schnellsperre": "Aus · Apps wählen" until a Quick Block has had
      apps. After one ended: "1 h starten" starts it with the same apps
      ("Schnellsperre bis HH:MM"), the widget then shows "bis HH:MM ·
      Beenden". Locked, "Beenden" says it needs the code and opens Claustrum;
      unlocked it ends it.
- [ ] Add "Limits heute": one line per schedule with limits, "noch N min",
      "Öffnungen 1/3", "aufgebraucht". It follows use within about 30 s while
      the screen is on.

## B8. Templates

- [ ] "Neuer Zeitplan" › Arbeitszeit / Nacht / Social Media: the editor opens
      filled in (installed social apps and their websites; for Nacht the
      alarm clock as allowed). Nothing is saved until "Speichern"; Back
      discards it.

## B9. Inspector (release build)
- [ ] Locked: main screen › Inspector. The switch is greyed out: "Nur
      einschaltbar, solange Claustrum entsperrt ist."
- [ ] Unlock, switch it on. The main screen's button reads "Inspector (an)".
- [ ] Settings › Network & internet › Private DNS, then back to the Inspector: an
      entry `pkg=com.android.settings`, `rules=[PRIVATE_DNS] → wäre gesperrt:
      Private DNS`, with `ids` grouped by prefix. No other texts from the
      screen.
- [ ] Open a page in Vanadium: a line `Vanadium: Adresse=… host=… Titel=…`.
- [ ] Kopieren, paste into a note: the same list.
- [ ] Main screen › Sperren, then the Inspector: switch off, "Aus. Nichts
      protokolliert."; the main screen's button reads "Inspector" again.
- [ ] On again (unlocked), then let the unlock window run out without
      opening Claustrum. Afterwards it is off and empty.
- [ ] On, then off: the list is empty at once. On, then reboot: off.
- [ ] `adb logcat | grep -i inspector` while it's on: nothing.

## 11. Update in place

- [ ] Unlock, `./release.sh` on the Mac (the printed certificate digest
      matches the README), `adb install -r ~/Desktop/claustrum-release.apk`.
      Still unlocked with the remaining time; schedules, Quick Block and
      counters are unchanged; accessibility and device admin are still on.
- [ ] From 0.2.0 to 0.3.0: Phase A's schedules read as before (websites
      empty, "Öffnen sperren" on), today's counters are still there.

## 12. Remove

Do this last, then set up again to keep using it.

- [ ] Unlock › "Claustrum entfernen …" › wrong code: "Falscher Code" plus a
      delay; nothing removed.
- [ ] Right code › **Endgültig entfernen**: "Claustrum ist entfernt", then the
      uninstall prompt (not bounced). Uninstall works. Private DNS is still
      on the NextDNS host.

## Afterwards

- [ ] Switch USB debugging off (Developer options, while unlocked).
