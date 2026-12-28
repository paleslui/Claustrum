# Claustrum

**An Android app blocker you can't talk yourself out of: loosening any block takes a 32-character code that exists only on paper.**

<p align="center">
  <img src="docs/screenshots.png" width="900"
       alt="Claustrum: the locked home screen, the schedule editor, the block screen over a blocked app, and the statistics">
</p>
<p align="center">
  <img src="docs/demo.gif" width="270" alt="Creating a schedule, then opening the blocked app, which Claustrum covers with its block screen"><br>
  <sub>A schedule is created, the app it lists is opened, the block takes over (<a href="docs/demo.mp4">MP4</a>).</sub>
</p>

**Download:** signed APK on the [Releases page](https://github.com/paleslui/Claustrum/releases/latest).
Check its certificate before installing, as described in [SECURITY.md](SECURITY.md#verifying-a-release-apk).

### Why

Most app blockers fail at the moment they're needed, because the switch that turns them off is always one tap away.
Claustrum moves that switch behind a code written on paper and kept somewhere else, so giving in takes a walk, not a tap.

### How it is built

In the default Guard mode, an accessibility service watches which window is in front: it covers blocked apps with a block screen, reads the address bar of supported browsers for website rules, and sends protected Settings pages (Private DNS, Accessibility, device admin, Claustrum's own App info) back to the home screen.
Schedules combine conditions with AND (time windows, also across midnight; usage and launch limits per hour or day; a place; a Wi-Fi network), and while Claustrum is locked in Strict Mode (the default) every edit has to pass one check: is the new rule set at least as strict as the old one?
The code is stored only as a salted PBKDF2 hash, and entering it opens a 20-minute window measured on the monotonic clock (`elapsedRealtime`), so moving the wall clock can't stretch it.
On a phone provisioned as device owner, Android itself also enforces user restrictions (Private DNS, Safe Mode, new users).
Claustrum has no `INTERNET` permission, every dependency is pinned to a SHA-256 in Gradle's verification metadata, and 158 JUnit tests cover the schedule logic, the strictness check, the code and the clocks on every push.

**Stack:** Kotlin · Android SDK only, no AndroidX (minSdk 33, targetSdk 37) · AccessibilityService, NotificationListenerService, DevicePolicyManager · Gradle 9 with dependency verification · JUnit 4 · GitHub Actions

---

The rest of this README is the full reference.

Claustrum blocks apps, websites and notifications on schedules, keeps
Android's **Private DNS** on your NextDNS hostname, and protects its own
settings. It's a replacement for AppBlock. Loosening any of it takes a 32-character code that exists only on
paper. It is friction, not surveillance: Claustrum has **no network access**
and no analytics, and everything it counts stays on the phone.

It works in one of two modes:

- **Guard mode** (the default, and what this README describes first): an
  accessibility service, `ClaustrumGuard`, does the work. Everything it needs
  can be granted in Settings, plus one optional `adb` command.
- **Device-owner mode**: only if Claustrum is provisioned as device owner,
  which needs a phone without accounts (see
  [Device-owner mode](#device-owner-mode)). Android then also enforces user
  restrictions itself. Everything else is the same.

**Stage 2 (Phases A and B):** app, website and notification blocking, time,
limit, location and Wi-Fi conditions, the Settings guard, Strict Mode and its
extras, statistics, widgets, templates, setup and health.

Native Kotlin, no AndroidX, 158 unit tests. Licensed under AGPL-3.0. Security model and
how to report a problem: [SECURITY.md](SECURITY.md).

## Locked and unlocked

**Locked** is the normal state. While locked:

- apps and websites are blocked, and notifications hidden, by your
  **schedules**; apps also by the **Quick Block**;
- protected **Settings screens** are bounced to the home screen with
  "Gesperrt – Code nötig" ([list below](#the-settings-guard));
- **Strict Mode** allows only tightening the rules;
- **Private DNS** is put back on the NextDNS host whenever it changes (Guard
  mode needs `WRITE_SECURE_SETTINGS` for this, see [Setup](#setup-guard-mode)).

**Unlocking** with the code opens a **20-minute window**. In it, all blocking
and the Settings guard pause, and every rule can be changed. Usage keeps being
counted. After 20 minutes an exact alarm relocks, and "Jetzt wieder sperren"
relocks right away. The window runs on the phone's monotonic clock, so
changing the time doesn't stretch it. If the phone reboots during the window,
the remaining time still counts, but never more than 20 minutes.

## Blocking

### Schedules

A schedule has a name, an icon, what it applies to, what it blocks, and one
or more **conditions**. It blocks while **all** of its conditions hold (AND).
Schedules may overlap, and something is blocked if any schedule blocks it.

**What it applies to:** apps (or, as an allowlist, all apps but some),
[websites and keywords](#websites-and-keywords), and optionally "Andere
Browser sperren", the browsers whose address Claustrum can't read.

**What it blocks:** "Öffnen sperren" (the block screen) and/or
"Benachrichtigungen ausblenden" ([notifications](#notifications)), at least one.

| Condition | Holds | Resets |
|---|---|---|
| **Zeitfenster** (time) | inside one of its windows on its weekdays. Several windows per condition. A window that ends before it starts runs past midnight (22:00–06:00) and belongs to the day it starts. 00:00–00:00 is the whole day | — |
| **Nutzungslimit** (usage) | once the schedule's apps, **added together**, were in front N minutes this hour or today | every full hour (:00) or at 00:00 |
| **Öffnungslimit** (opens) | once the schedule's apps, added together, were opened N times this hour or today. An app that's already open stays open; only the next open is refused | :00 or 00:00 |
| **Ort** (place) | while the phone is inside (or outside) a circle: a point, from the current location or typed coordinates, and a radius of 50 m to 50 km. No map | — |
| **WLAN** (Wi-Fi) | while connected to one of the named networks (exact names) | — |
| **Immer** (always) | always | — |

Limits count the schedule's apps **and websites** together. For place and
Wi-Fi, "Ist … unbekannt, gilt die Bedingung als erfüllt" decides what happens
without a location (none for 20 minutes, location switched off, permission
taken away) or without the network's name. Off by default: unknown doesn't
block.

Hours and days are local time. Around daylight saving time the clock on the
wall counts: windows follow it, the skipped hour in spring doesn't exist, and
the hour that repeats in autumn is two separate hours for hourly limits.

**Erlaubt-Liste (allowlist mode):** per schedule, "Alle Apps ausser den
gewählten". Every app with a launcher icon that isn't listed is blocked,
including apps installed later.

**Quick Block:** block selected apps now, for 30 minutes to 4 hours, until a
time, or indefinitely. Ending it keeps its apps for the next start (and for
the widget).

**Templates:** "Neuer Zeitplan" offers *Arbeitszeit* (Mo–Fr 08:00–17:00,
social media apps and sites), *Nacht* (every day 22:00–06:00, everything but
the alarm clock, as an allowlist) and *Social Media* (10 minutes per hour,
apps and sites together). Each just fills in the editor; nothing is saved
until "Speichern".

### Websites and keywords

In the supported browsers Claustrum reads the **address bar** (one lookup by
view ID; for keywords also the page's title) and blocks:

- **websites**, given as domains: `instagram.com` covers `m.instagram.com`
  too, and `www.` doesn't matter;
- **keywords** (at least 3 characters): any page whose address or title
  contains one, in any case. This includes what's being typed into the
  address bar.

A blocked page gets Back (so the browser leaves it), then the block screen.
If the address bar scrolls away with the page or a video runs full screen,
the last address read stands while that browser stays in front. A browser
window that shows no address bar at all (a page saved to the home screen,
the browser's own menus) still has its title checked for keywords, and
counts as an unsupported browser for "Andere Browser sperren". A browser in
the other half of a split screen is checked too.
Supported: Vanadium, Brave, Chromium, Chrome, Cromite, Bromite, Kiwi,
Vivaldi, Edge, and Firefox with its forks (Fennec, Mull, IronFox, Iceraven,
Focus, Tor Browser), listed in `DetectionRules.BROWSERS`. Any other app that
opens web addresses is "unsupported": with "Andere Browser sperren" it's
blocked as an app while the schedule blocks. Websites are blocked in allowlist
schedules too.

Time and opens count only for the sites a schedule names, under the most
specific matching domain. No other address is stored anywhere.

### Notifications

With "Benachrichtigungen ausblenden", a notification listener dismisses the
notifications of the schedule's apps while it blocks: as they arrive, and
once a minute (or when the rules or the surroundings change) those already
there. It needs **notification access** (Status & Einrichtung). Calls,
media, and notifications of running services can't be dismissed by anyone and
stay. Claustrum keeps only the count per app and hour, for the statistics.

### The block screen

A blocked app is covered by a full-screen block screen: which schedule, why,
and when it ends ("Gesperrt bis 18:00", "Stundenkontingent aufgebraucht,
wieder ab 15:00", "3/3 Öffnungen heute"), with one button, "Zum
Startbildschirm". One minute before a usage limit runs out (while the app is
in front), a notification warns you.

### What counts

- **Time** counts only while the screen is on and the phone is unlocked, for
  the app in front.
- **An open** is an app coming to the front in place of another. Coming back
  to an app within a minute of leaving it (via Recents, after a photo or a
  sign-in it started, from a share sheet) is the same session, however many
  apps were in between. Screen off and on again isn't an open.
- A **picture-in-picture** window counts as well, on its own.
- A **website** a schedule names counts while it's shown in the browser in
  front, alongside the browser's own time. Opening it counts as an open, with
  the same one-minute grace.
- Counters are kept per app and local hour in a database in app-private
  storage. They survive restarts and reboots and are kept for 60 days.
  Nothing leaves the phone.

### Never blocked

Whatever a schedule lists: Claustrum itself, the phone app (the default one
and the system's), emergency information and cell broadcasts, the launcher
(home screen and Recents: the default one and the system's), the keyboard
(the current one and the system's), the system UI, the package installer and
permission dialogs, Proton VPN (another VPN app: add its package to
`NEVER_BLOCK` in [`Apps.kt`](app/src/main/java/ch/novusopus/claustrum/guard/Apps.kt)),
and Settings. Any app can claim to be a
launcher or a keyboard, so other ones are blockable like any app. Settings
isn't blocked as an app. Only the pages below are guarded, and Wi-Fi,
Bluetooth and VPN always stay reachable.

### Strict Mode

On by default once setup is done. While locked, **tightening** is allowed
and **loosening** needs the code (an unlock first):

| Tightening (allowed) | Loosening (needs the code) |
|---|---|
| a new schedule; enabling one | deleting or disabling a schedule |
| adding apps (allowlist: removing allowed apps) | removing apps (allowlist: allowing more) |
| more time windows or weekdays, longer windows | fewer windows or weekdays, shorter windows |
| a lower limit; "per day" instead of "per hour" | a higher limit; "per hour" instead of "per day" |
| removing a condition | **adding** a condition |
| adding websites (or a parent domain), keywords (or a shorter one they contain), "other browsers" | removing them |
| switching on "Öffnen sperren" or "Benachrichtigungen ausblenden" | switching either off |
| a bigger circle (outside: a smaller one), more Wi-Fi networks, "unknown counts" on | the reverse |
| starting, extending or adding apps to the Quick Block | ending, shortening or removing apps from it |
| switching Strict Mode, or one of its [extras](#strict-modes-extras), on; a longer cooldown | switching it off; a shorter cooldown |

Adding a condition counts as **loosening**. That's deliberate: a schedule
blocks only while all of its conditions hold, so every extra condition makes
it block less often ("Always" plus "Sundays 03:00–03:01" almost never blocks).
Names and icons can always be changed.

If the stored rules ever can't be read, nothing is saved over them while
locked; unlock first. The rule behind the table: a change is accepted while locked only if
whenever the old rules would block something, the new ones would too
(`block/Strictness.kt`, unit-tested). Every change, from any screen or the
widget, goes through that one check.

### Strict Mode's extras

Main screen › "Extras des strengen Modus". Each one comes **on top of the
code, never instead of it**. They apply while locked and Strict Mode is on.
Like any rule, each can be switched on any time, and off only unlocked.

| Extra | While locked |
|---|---|
| **Installieren sperren** | the system's install prompt for a new app and the stores' "Install" buttons (GrapheneOS Apps, Play, Aurora, F-Droid, Droid-ify, Neo Store, Accrescent, Obtainium) are bounced. Updates stay allowed |
| **Deinstallieren sperren** | the uninstall prompt for any app is bounced |
| **Übersicht sperren** | Recents is bounced. It's recognised by its own buttons; if a launcher ever made the home screen look like it, three bounces in 10 s pause this for 30 s rather than loop |
| **Ganze Einstellungen sperren** | all of Settings except Wi-Fi, Bluetooth, VPN and Network & internet (with joining a network and pairing a device). A Wi-Fi network's own details page (forget, proxy) is closed too. Claustrum's own setup pages then need an unlock |
| **Wartezeit nach dem Code** (2, 5 or 10 min) | a correct code unlocks only after the wait (exact alarm, notification). A reboot ends the wait; it can be given up |
| **Nur am Ladegerät entsperren** | the code unlocks only while plugged in (charging or paused at GrapheneOS's limit) |
| **Nur ausserhalb der Zeitpläne entsperren** | the code unlocks only outside the schedules' time windows and a timed Quick Block. With a cooldown, only at the start of a free stretch long enough for the whole wait, and the unlock at its end isn't checked again. Schedules without a window, an indefinite Quick Block and a week without such a stretch don't count, so the code always stays a way out |

Charger and schedules are checked before the code, so a refusal costs no
attempt, and the screen says when unlocking will be possible.

## The Settings guard

While locked, these screens are closed as soon as they appear: Back (so
Settings doesn't reopen on them), then Home, and the toast "Gesperrt – Code
nötig". While unlocked they open normally.

| Screen | Why |
|---|---|
| Network & internet › **Private DNS** | the NextDNS host |
| **Accessibility** settings, and Claustrum's page in them | switching the guard off |
| **Device admin apps**, and Claustrum's deactivation page (only while Claustrum is admin; otherwise that page is how to activate it again) | uninstalling |
| Claustrum's **App info**, and its sub-pages with the app header (storage: clear data) | force stop, clear data, uninstall |
| **Notification access**, and Claustrum's page in it (only while it has access; otherwise that's how to grant it) | notification blocking |
| Claustrum's **location permission** page (only once it's allowed all the time; until then that's how to allow it) | place and Wi-Fi conditions |
| The **uninstall prompt** for Claustrum (launcher, app store, App info) | uninstalling |
| **Developer options**, wireless debugging | ADB |
| **Date & time** | moving the clock would end time windows and reset limits. Not in the original list; added because it's a way around every time-based rule |
| With [Strict Mode's extras](#strict-modes-extras): install prompts and store buttons, uninstall prompts, Recents, all of Settings | as chosen |

How each screen is recognised (package and class first, then view IDs, then
German and English titles) is in **one commented file**,
[`DetectionRules.kt`](app/src/main/java/ch/novusopus/claustrum/guard/DetectionRules.kt).
Android versions and GrapheneOS releases move things around. Calibrate with the
**Inspector**, on the phone, in the release build too (no cable, no debug
build): unlock Claustrum, main screen › "Inspector" › "Fenster protokollieren".
While it's on, the guard notes the last 200 windows it sees: package, class,
titles, address bar, the rules that match and what the guard would do once
locked ("wäre gesperrt: …"), and the view IDs grouped by prefix. It also notes
what it reads in browsers (address, host, title). "Kopieren" puts the list on
the clipboard. A window is noted again only when it changed. Other texts on
screen are not noted.

- **Only while unlocked:** it can be switched on only while Claustrum is
  unlocked. It goes off by itself when Claustrum locks again: "Sperren", the
  unlock window running out, a reboot. Off is always allowed.
- **Memory only:** the list never goes to disk or logcat, and is dropped the
  moment the Inspector goes off. Not even the switch is stored. What you
  copied stays on the clipboard until something else replaces it.

The debug build installs as a separate app (`ch.novusopus.claustrum.debug`)
and needs its own accessibility switch. As long as it isn't set up (no code),
it counts as unlocked and guards nothing, so its Inspector can be switched on
at any time.

## Setup (Guard mode)

1. Install: `adb install ~/Desktop/claustrum-release.apk`, or tap the APK.
2. Open Claustrum. The setup screen lists what it needs, each item green or
   red, with a button that opens the right Settings page:
   - **Eingeschränkte Einstellungen zulassen** (Android 13+, for apps not
     installed from a store): App info › ⋮ › "Allow restricted settings".
     Needed before the accessibility switch can be turned on. It's green once
     accessibility is on.
   - **Bedienungshilfe „Claustrum“** (required): Settings › Accessibility ›
     Claustrum › on.
   - **Geräteadministrator** (required): from then on Android refuses to
     uninstall Claustrum until it's deactivated, and that page is guarded.
   - **Nutzungszugriff** (required): Settings › Apps › Special app access ›
     Usage access.
   - **Benachrichtigungen** (required): for the limit warning and "Schutz ist
     aus".
   - **Benachrichtigungszugriff** (optional; required once a schedule hides
     notifications).
   - **Standort „Immer erlauben“**: listed only once a schedule has a place or
     Wi-Fi condition. The editor asks for the permission when such a
     condition is added, then sends you to "Allow all the time". The location
     must be switched on (also for Wi-Fi names). On GrapheneOS, network
     location is off by default; then Claustrum asks the satellites every 10
     minutes, and indoors the location may stay unknown.
   - **Private DNS selbst zurücksetzen** (optional, recommended): only ADB can
     grant this. With USB debugging on, once:

     ```bash
     adb shell pm grant ch.novusopus.claustrum android.permission.WRITE_SECURE_SETTINGS
     ```

     Then Claustrum puts Private DNS back by itself (on relock, after boot and
     the moment it changes while locked), and switches its accessibility
     service back on after Safe Mode. Without it, Claustrum can only report:
     set Private DNS by hand, and the health screen shows whether it's right.
3. Enter the NextDNS hostname (NextDNS › Setup › Android, e.g.
   `abc123.dns.nextdns.io`).
4. **Weiter** works only when every required item is green. Write the code on
   paper and type it back. The phone is locked from then on, in Strict Mode.
5. Switch USB debugging off again (see [Limits](#limits)), and run the
   [test checklist](TESTING.md).

### Health screen

Main screen › "Status & Einrichtung": every item green or red, whether the
service is running, the **current Private DNS value** next to the expected
one, and a red banner:

- **"Der Schutz ist aus"**: the accessibility service isn't running.
  Nothing is blocked until it's on again. Claustrum also shows a persistent
  notification, from its 15-minute check and after boot.
- **"Der Schutz war aus: … bis …"**: a stretch without the guard, e.g. a boot
  into Safe Mode (Claustrum notices a boot it never saw), or a time Claustrum
  found it switched off. It stays until you tap "Gesehen".
- **"Private DNS steht nicht auf …"**.

Turning any item back **on** never needs the code.

## The code

Unchanged from stage 1:

- 32 characters from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789` (no 0/O/1/I/l),
  160 random bits, shown once in blocks of four. You must type it back
  completely before it is accepted.
- Only a salted PBKDF2-HMAC-SHA256 hash (600 000 iterations) is stored, in
  app-private storage. The plaintext is never logged or saved. Every
  Claustrum screen is `FLAG_SECURE`: no screenshots, blank in Recents.
- Typing is forgiving: case, spaces and dashes don't matter.
- After a wrong code the next try waits 5 s, 10 s, 30 s, 1 min, 2 min, then
  5 min each time. A successful unlock resets the count. Input with the wrong
  length or impossible characters only shows a hint and doesn't count.
- New code, new hostname, switching Strict Mode off and **Remove** are only
  possible while unlocked. Removing asks for the code once more.

## Permissions, and why

| Permission | Why |
|---|---|
| Accessibility service (`BIND_ACCESSIBILITY_SERVICE`, switched on by you) | Which app is in front; recognising the protected screens; the browsers' address bars. It reads window contents only in Settings, the package installer and the permission controller, the supported browsers' address bar (and page title, for keywords), and with Strict Mode's extras the app stores and the launcher's Recents (with the Inspector on, which is possible only while unlocked, everywhere) |
| Notification listener (`BIND_NOTIFICATION_LISTENER_SERVICE`, notification access granted by you) | Hiding notifications. Keeps only counts |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION` (asked for only when a place or Wi-Fi condition is added) | Place conditions; Wi-Fi names (Android shows them only with location). Android's own providers; the fix stays in memory |
| `ACCESS_WIFI_STATE` | Wi-Fi conditions |
| Device admin (activated by you, no policies) | Uninstalling needs a deactivation first |
| `PACKAGE_USAGE_STATS` (Usage access, granted by you) | Requested now, not read yet: Phase A counts from the accessibility service alone. It's the fallback for usage accounting if that turns out unreliable on the phone, without a new setup step |
| `POST_NOTIFICATIONS` | Limit warning, "Schutz ist aus", unlocked after the cooldown |
| `WRITE_SECURE_SETTINGS` (optional, ADB only) | Put Private DNS back; switch the accessibility service back on after Safe Mode |
| `ACCESS_NETWORK_STATE` | Read which Private DNS server the network uses, for the health screen. No network access |
| `RECEIVE_BOOT_COMPLETED` | Re-apply the lock after a reboot |
| `USE_EXACT_ALARM` | The 20-minute relock must not drift (granted at install, not revocable) |
| `REQUEST_DELETE_PACKAGES` | "Claustrum entfernen" ends with the uninstall prompt |

**No `INTERNET`.** Stage 1 needed it only because Android probes a NextDNS
host from the caller's process before accepting it through device policy.
Guard mode writes the setting directly. Device-owner mode now does the same
(`Owner.canCheckHost`): every host passes the NextDNS hostname check first,
and all of NextDNS's hostnames serve DNS over TLS. Adding `INTERNET` back to
the manifest would bring Android's probe back for device-owner mode only.

## Build

macOS, no npm. The scripts use Android Studio's bundled JDK unless `JAVA_HOME`
is set.

```bash
./release.sh   # asks for the key password, bumps versionCode, signed APK -> ~/Desktop/claustrum-release.apk
./debug.sh     # debug APK -> ~/Desktop/claustrum-debug.apk

# tests and lint
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew testDebugUnitTest lintDebug
```

- Release builds are signed with **Claustrum's own key**; see
  [Release key](#release-key).
- The debug build installs as a **separate app** (`ch.novusopus.claustrum.debug`).
  It's the one for screenshots: its screens don't set `FLAG_SECURE`, and
  NextDNS IDs show as `••••••.dns.nextdns.io`. The app picker stays secure
  even there. It runs only on an emulator: on a real phone it switches itself
  off and offers to uninstall (debuggable + accessibility must never meet).
- `./release.sh` signs only a clean, pushed `origin/main`, shows the commits
  since the last release tag and asks before it builds; it then commits the
  version bump and tags it (`git push origin main --follow-tags` publishes them).
- Toolchain: AGP 9.4.1 (built-in Kotlin), Gradle 9.8.2, compileSdk/targetSdk 37,
  minSdk 33, no AndroidX. Unit tests use `org.json` from Maven (on the phone
  it's part of Android).
- **Dependency verification:** every dependency and plugin is pinned to a
  SHA-256 in `gradle/verification-metadata.xml`, and the Gradle distribution
  in `gradle-wrapper.properties`. A build that downloads anything else fails.
  After changing a version on purpose, regenerate the file and review the diff
  before committing it:

  ```bash
  ./gradlew --write-verification-metadata sha256 assembleDebug assembleRelease testDebugUnitTest lintDebug
  ```
- **CI** (GitHub Actions) runs the tests, lint and an unsigned release build
  on every push, with a read-only token. It never sees the release key.

### Code layout

| Where | What |
|---|---|
| `block/` | Pure Kotlin, unit-tested: the model (`Schedule`, `Condition`, `QuickBlock`, `StrictExtras`, `Rules`), `Engine` (is this app, page or notification blocked, why, until when), `Strictness`, `Friction` (when the code may unlock), `Sites` (domains, keywords), `Geo`, `TimeRules`/`Periods` (windows, midnight, DST), `UsageTracker`, `RulesJson`, `Templates` |
| `guard/` | `DetectionRules` (the one rules file) and `ScreenMatcher` (tested), `RulesStore` (storage + Strict Mode's gate), `Usage` (SQLite counters and statistics), `Signals` (location, Wi-Fi), `SecureSettings`, `Health`, `Apps` (never-blockable list, browsers), `Inspector` (its list, `InspectorLog`, tested), `Notifier`, `BlockText` |
| `ClaustrumGuard`, `ClaustrumNotifications` | The accessibility service; the notification listener |
| `Locker`, `Owner` | The lock state machine (with the unlock friction); device-owner specifics |
| `ui/`, `widget/`, `MainActivity`, `BlockActivity` | Screens; the two widgets |

## Statistics

Main screen › "Statistik": per day (bars per hour) or week (bars per day),
screen time, opens, blocked attempts and hidden notifications, then per app,
per named website and per keyword. All from the counters on the phone (kept
60 days). "Statistik löschen" deletes them; while locked, today's stay,
because the day's and hour's limits count them.

## Widgets

- **Schnellsperre:** shows whether a Quick Block runs; "1 h starten" starts
  one for an hour with the apps it had last; "Beenden" ends it (through
  Strict Mode: while locked that needs the code, and Claustrum opens).
- **Limits heute:** what's left of each schedule's usage and open limits.

Both update when the rules change and, while the screen is on, every 30
seconds with the guard.

## Release key

Claustrum has its own signing key, `~/keys/claustrum-release.keystore`
(RSA 4096, valid for 100 years). Its password is 32 characters from the same
alphabet as the unlock code and exists **only on the code paper**. It isn't in
any file, environment file or the keychain. `./release.sh` asks for it on every
build (case, spaces and dashes don't matter), checks it against the key before
changing anything, and passes it to that one build in memory. No Gradle or
Kotlin daemon stays behind holding it.

- **Back up the keystore file** like any other file (Time Machine is fine).
  Without the password it's useless.
- **Lose the password** (or the file) and the installed app can't be updated
  any more, because Android only accepts updates signed with the same key. The
  way back:
  1. In the app, **Remove** Claustrum (needs the unlock code).
  2. Delete the old keystore, then `./new-key.sh --build`.
  3. Set it up again.

  If the code is lost too, only a factory reset remains.
- A new key, for the same reason, means Remove + setting up again. It never
  installs over a build signed with the old key.

`./new-key.sh` creates the key. It generates the password, shows it **once**
(in the terminal, or in a dialog if there's no terminal), and with `--build`
also builds the first signed release. It refuses to overwrite an existing key.

The certificate's SHA-256 digest, printed by every `./release.sh` (how to
check an APK against it: [SECURITY.md](SECURITY.md#verifying-a-release-apk)):

    4c534ff756ae14e584cb87605ded18450d2a86c5d345d327ed65f5af17cb445c

## Update

The update must be signed with the same key and have a higher `versionCode`.
`./release.sh` takes care of both; it asks for the key password from the paper.

1. In Claustrum, **unlock** with the code. While locked, the guard keeps
   Developer options closed, and an update shouldn't land in the middle of a
   block anyway.
2. `adb install -r ~/Desktop/claustrum-release.apk` (USB debugging on), or tap
   the APK in a file manager.
3. The update keeps the unlock window, the rules and the counters, and
   relocks at the window's end. Android keeps the accessibility service and
   device admin switched on across updates. Check the health screen afterwards.

## Remove

**Normal way:** unlock › Einstellungen › **Claustrum entfernen …** › type the
code › **Endgültig entfernen**. In Guard mode that deactivates the device
admin, forgets the code, the rules and the counters, and opens the uninstall
prompt. Private DNS stays as it is. In device-owner mode it also clears the
restrictions and gives up device ownership.

**Emergency exit:** factory reset. It wipes the phone, which is the point.

## Limits

It's friction, not a vault. Things Claustrum can't stop in Guard mode:

- **ADB.** With USB debugging on, `adb` can switch the accessibility service
  off, change Private DNS (put back at once with `WRITE_SECURE_SETTINGS`) and
  more. Developer options are guarded while locked, but a debugging session
  that's already authorised keeps working. Grant `WRITE_SECURE_SETTINGS`
  during setup, then **switch USB debugging off**. To switch it on again,
  you'll need to unlock first.
- **Safe Mode** starts no third-party apps, so nothing is blocked there.
  Afterwards Claustrum shows the gap in red, and with `WRITE_SECURE_SETTINGS`
  switches its service back on by itself. Only device-owner mode can prevent
  Safe Mode.
- **New users, guests, Private Space.** A fresh profile has no Claustrum. Only
  device-owner mode can block adding them.
- **Detection depends on how Settings looks.** A screen the rules don't
  recognise isn't guarded. Calibrate with the Inspector after big updates.
- **Picture-in-picture and overlays**: a blocked app already floating in a
  PiP window keeps running there until it's closed. Its time counts, so a
  usage limit still runs out, and the next open is blocked. Floating overlays
  (chat heads, floating players) aren't covered either, and background audio
  of a blocked app keeps playing.
- **Apps without a launcher icon** aren't covered by allowlist mode.
- **Websites inside apps** (in-app browsers, WebViews, custom tabs of an
  unsupported browser) aren't covered; only the supported browsers' address
  bar is read. A browser in **picture-in-picture** isn't checked either (as
  with apps, nothing can cover it). Block the app instead. A browser's address bar that the rules
  don't recognise (after an update) means its pages aren't checked: calibrate
  with the Inspector, or use "Andere Browser sperren" plus one supported browser.
- **Location and Wi-Fi** depend on Android knowing them. Switching the
  location off (quick settings) makes them unknown; whether that blocks is
  the condition's "unknown counts" choice.
- **Installing without a prompt**: `adb install`, and stores with system
  privileges (GrapheneOS Apps, Play) if their button isn't recognised.
  Updates are never blocked.
- **The NextDNS dashboard.** Claustrum enforces the hostname, not what the
  profile blocks. Anyone logged in at my.nextdns.io can unblock YouTube in
  seconds. Make the NextDNS account password random, write it on the code paper,
  and sign out every session (phone and Mac).
- **Anything that resolves names elsewhere:** a browser's own DNS-over-HTTPS with
  a custom provider (Chrome/Firefox "Secure DNS"; leave it on automatic/off), Tor,
  browser-built-in VPNs or proxies, a manual Wi-Fi proxy. NextDNS's Privacy ›
  *Block bypass methods* covers some of these, but it may also block VPN
  services, so test it alongside Proton first.
- **The release key**, for whoever has the paper: a modified Claustrum signed
  with it installs over the real one. Its password is on the code paper, so
  this is no shortcut around the code.
- **A factory reset**, which is the deliberate exit.
- **A determined person with the code paper.**

## Proton VPN

- With Proton connected, Android sends every DNS lookup of tunnelled apps over
  DNS-over-TLS to NextDNS, through the tunnel. NextDNS sees Proton's exit IP,
  and the profile is identified by the hostname.
- Proton shows **"NetShield is unavailable"** (and "Custom DNS is unavailable")
  while Private DNS is set. That's expected: NextDNS does the filtering.
- Strict Private DNS has no fallback. If NextDNS can't be reached through
  Proton, apps get no DNS at all until you disconnect Proton or unlock.
- Keep Proton as a full tunnel, or at most exclude apps. Don't use the
  *include only* split-tunnelling mode while locked; it's likely to break DNS.
- GrapheneOS's own FAQ advises against combining a VPN with Private DNS, because
  of leak and failure risks. Claustrum depends on that combination, which is why
  the checklist starts by verifying it on your phone.
- Proton VPN is never blocked, and Settings › VPN is never guarded.

## Device-owner mode

For a future phone that can be provisioned without accounts. Claustrum
detects it (`isDeviceOwnerApp()`) and then additionally:

| Applied while locked | Effect | While unlocked |
|---|---|---|
| Private DNS through device policy, strict mode | as in Guard mode, without `WRITE_SECURE_SETTINGS` | left as it is |
| `DISALLOW_CONFIG_PRIVATE_DNS` | Settings › Private DNS greyed out | lifted |
| `DISALLOW_SAFE_BOOT` | no "Reboot to safe mode" | **stays** |
| `DISALLOW_ADD_USER` | no new users or guests | **stays** |
| `DISALLOW_DEBUGGING_FEATURES` | **hardened mode only:** ADB off | lifted |

The guard, schedules and Strict Mode work as in Guard mode (the
accessibility service is still needed for blocking apps). Android switches the
backup service (Seedvault) off for a device owner; Claustrum turns it back
on. Its own data is never backed up.

Provisioning: no accounts (`adb shell dumpsys account`), one user
(`adb shell pm list users`), then

```bash
adb install ~/Desktop/claustrum-release.apk
adb shell dpm set-device-owner ch.novusopus.claustrum/.AdminReceiver
```

and set it up in the app as above. **Hardened mode** (unlocked ›
Einstellungen) adds the ADB block from the next lock on; after unlocking,
switch USB debugging back on by hand. Remove gives up device ownership
(`adb shell dpm list-owners` lists nothing afterwards). The stage-1 checklist
for this mode is in git history (`TESTING.md` at v0.1.0).

## License

Copyright © 2026 Luigi Palese.

Licensed under the GNU Affero General Public License, version 3 ([LICENSE](LICENSE)).
You may use, study and change this software. If you distribute it, or run a
modified version as a network service, you must publish your source under the
same license.

Versions published before 20 December 2026 were dual-licensed MIT or Apache-2.0.

For other licensing terms, write to info@novus-opus.ch.
