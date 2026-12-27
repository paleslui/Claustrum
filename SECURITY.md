# Security

## Reporting a vulnerability

Please report security problems privately through GitHub:
**Security › Report a vulnerability** on this repository. Don't open a public
issue for them. I'll answer within a week.

Useful in a report: the Android version and ROM, Claustrum's version (Health
screen or `versionName`), and the steps to reproduce.

## What counts

Claustrum is a commitment tool for its own user, not protection against
someone else. Its job is to make loosening a block take the code written on
paper. So these are vulnerabilities:

- A way, **without the code**, to loosen a rule, end a block early, switch off
  the guard or Strict Mode, or change Private DNS, starting from a locked
  phone and using only the phone's own UI.
- Another app on the phone being able to read Claustrum's data, trigger its
  components, or change its state.
- Anything that sends data off the device. Claustrum has no `INTERNET`
  permission, and no data may leave the phone by any other route either.
- The unlock code, or anything that weakens its hash, ending up in logs,
  backups, the clipboard or screenshots.
- Problems in the build or release chain that could get third-party code into
  a signed release.

Known limits are listed in the README under
[Limits](README.md#limits): ADB with an authorised debugging session, Safe
Mode, a factory reset, unrecognised screens after a system update, and so
on. They aren't vulnerabilities, but a new way to get the same effect with
less effort is worth reporting.

## How it's built to be safe

- **No network.** No `INTERNET` permission. Statistics, rules and counters
  stay on the phone.
- **No backup.** `allowBackup="false"`, and the data-extraction rules exclude
  every domain from cloud backup and device-to-device transfer. A restored
  backup could otherwise bring back older, looser rules.
- **The code** is 32 symbols from a 32-symbol alphabet (160 bits). Only a
  salted PBKDF2-HMAC-SHA256 hash (600,000 iterations) is stored, and it's
  compared in constant time. Wrong attempts are slowed down step by step.
- **Exported components** are only those the system has to reach: the
  launcher activity, the accessibility service, the notification listener
  and the device admin receiver (each protected by its system-only `BIND_*`
  permission), and the boot/self-update receiver, which reacts to protected
  system broadcasts only. Everything else is `exported="false"`, and every
  `PendingIntent` is immutable.
- **Screens** carry `FLAG_SECURE`, so they don't show up in screenshots,
  screen recordings or the Recents thumbnail. Only the debug build
  (`ch.novusopus.claustrum.debug`, a separate app, never the real lock) drops
  it, for the README's pictures, and masks NextDNS IDs there. The app picker,
  which lists every installed app, stays secure in every build.
- **What the rights can do, and no more:** the accessibility service only ever
  presses Back and Home (no taps, typing or gestures); the device admin has no
  policies (it can't lock or wipe the phone); with `WRITE_SECURE_SETTINGS`
  Claustrum writes exactly two things: Private DNS, and only to a hostname
  that passes the NextDNS check right before the write, and its own entry in
  the enabled accessibility services, keeping every other entry. The
  notification listener reads only which app posted, never the content.
- **No third-party code** ships in the APK: no runtime dependencies at all.
- **Overlays:** other apps' floating windows are hidden while Claustrum is in
  front, so nothing can lay a fake screen over the code field (tapjacking).
- **The debug build** is debuggable, and a debugger attached over USB runs with
  the app's rights, so it must never guard a real phone: on anything but an
  emulator it switches its services off, gives up device admin and only
  offers to uninstall itself.
- **Releases** are signed only from a clean tree whose HEAD is `origin/main`,
  after `release.sh` shows the commits since the last release and asks for a
  confirmation; the version bump is committed and tagged, so every APK maps
  to public source.
- **The accessibility service** reads window contents only on the screens it
  guards (Settings, installer, permission dialogs, the supported browsers'
  address bar and title, and with Strict Mode's extras the stores and
  Recents). The Inspector, which reads everything for calibration, can be
  switched on only while unlocked, switches off on relock, and keeps its log
  in memory only.
- **Supply chain.** Every dependency and plugin is pinned to a SHA-256 in
  `gradle/verification-metadata.xml`. The Gradle distribution is pinned in
  `gradle-wrapper.properties`, and CI validates the wrapper jar against
  Gradle's published checksums. GitHub Actions are pinned to commit SHAs and
  run with a read-only token.
- **Signing.** The release key and its password never go into the repository
  or CI. The password exists only on paper and is asked for on every
  `./release.sh`.

## Verifying a release APK

Releases are signed with this certificate:

```
CN=Claustrum, O=novus opus, C=CH
SHA-256: 4c534ff756ae14e584cb87605ded18450d2a86c5d345d327ed65f5af17cb445c
```

Check an APK before installing it:

```bash
apksigner verify --print-certs claustrum-release.apk
```

Only install it if the `SHA-256 digest` matches. Android only accepts updates
signed with the same key, so a matching first install also protects every
update after it.
