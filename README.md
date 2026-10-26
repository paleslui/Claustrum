# Claustrum

Claustrum locks Android's **Private DNS** setting to your NextDNS hostname,
so that turning YouTube blocking off takes a 32-character code that only exists
on paper. It is friction, not surveillance. Claustrum has no analytics and no
background service, its own code sends nothing anywhere, and it restricts nothing
on the phone beyond the short list below.

It is a device-owner app: you provision it once over ADB, and from then on
Android itself enforces the restrictions, even when Claustrum isn't running.

**Stage 1 (now): test mode.** Hardened mode is **off**, so ADB stays available
for recovery while you test. Switch it on later, from the unlocked state, once
the [test checklist](TESTING.md) passes.

## What it does

**Locked** (the normal state):

| Applied | Effect |
|---|---|
| Private DNS = `<id>.dns.nextdns.io` (strict mode) | All system DNS goes to your NextDNS profile, which blocks YouTube |
| `DISALLOW_CONFIG_PRIVATE_DNS` | Settings › Network › Private DNS is greyed out |
| `DISALLOW_SAFE_BOOT` | No "Reboot to safe mode" |
| `DISALLOW_ADD_USER` | No new users or guests (a fresh user wouldn't be locked) |
| `DISALLOW_DEBUGGING_FEATURES` | **Hardened mode only:** ADB / USB debugging off |

**Not touched, deliberately:**
- **VPNs.** Proton VPN keeps working. Android applies Private DNS in strict mode
  even while a VPN is connected (see [Proton VPN](#proton-vpn)). Check this on
  your phone: it's the first item of the [checklist](TESTING.md).
- **Factory reset.** `DISALLOW_FACTORY_RESET` is never set. A factory reset is
  the emergency exit if the code is lost; it wipes the phone.
- Everything else: apps, installs, accounts, Wi-Fi, Bluetooth, date/time,
  location, the camera. None of it is restricted.
- **Backups.** Android switches the phone's backup service (Seedvault on
  GrapheneOS) off when an app becomes device owner. Claustrum turns it straight
  back on. Claustrum's own data is still never backed up.

**Unlocking** with the code clears exactly the restrictions above and leaves
the DNS setting as it is, for **20 minutes**. Then an exact alarm relocks. That
also puts the NextDNS host back if it was changed while unlocked. "Jetzt wieder
sperren" relocks right away.

The lock is re-applied after every reboot, after an app update, and whenever
Claustrum is opened, unless you're inside an unlock window. While locked,
Claustrum also checks about every 15 minutes, whenever the phone is awake
anyway, and puts the host back if it has drifted. A Settings dialog opened while
unlocked could otherwise still save "Off" after the relock.

The window runs on the phone's monotonic clock, so changing the date or time
doesn't stretch it. If the phone reboots during the window, the remaining time
still counts, but never more than 20 minutes. From that point on it runs on the
monotonic clock again.

**How the host gets put back.** First the documented way,
`setGlobalPrivateDnsModeSpecifiedHost`, which checks that the host answers DNS
over TLS. If that check can't run, Claustrum writes the setting directly, but
only for a host Android has accepted before. That covers being offline, the
Network permission revoked, a Private DNS server set while unlocked that can't
resolve NextDNS, or a user added during the window, which makes the documented
call fail. A device owner may write these two settings (`private_dns_mode`,
`private_dns_specifier`), and the restriction doesn't block it. The screen then
notes that the check was skipped.

### The code

- 32 characters from `ABCDEFGHJKLMNPQRSTUVWXYZ23456789` (no 0/O/1/I/l),
  160 random bits, shown once in blocks of four. You must type it back
  completely before it is accepted.
- Only a salted PBKDF2-HMAC-SHA256 hash (600 000 iterations) is stored, in
  app-private storage. The plaintext is never logged or saved. The screen is
  `FLAG_SECURE`: no screenshots, blank in Recents.
- Typing is forgiving: case, spaces and dashes don't matter.
- After a wrong code the next try waits 5 s, 10 s, 30 s, 1 min, 2 min, then
  5 min each time. A successful unlock resets the count. Input with the wrong
  length or impossible characters only shows a hint and doesn't count.
- New code, new hostname, hardened mode and **Remove** are only reachable while
  unlocked. Removing asks for the code once more.

### Permissions, and why

| Permission | Why |
|---|---|
| `INTERNET` | **Only** because Android checks the NextDNS host before accepting it. `setGlobalPrivateDnsModeSpecifiedHost` runs a TLS handshake to `<host>:853` *inside the calling app's process*, and without this permission that check always fails ("host not serving"). Claustrum's own code opens no connections. On GrapheneOS, leave Claustrum's **Network** permission on: setup and hostname changes need it. |
| `RECEIVE_BOOT_COMPLETED` | Re-apply the lock after a reboot |
| `USE_EXACT_ALARM` | The 20-minute relock must not drift (granted at install, not revocable) |
| `REQUEST_DELETE_PACKAGES` | "Claustrum entfernen" ends with the uninstall prompt |

The spec asked for no network permission. That isn't possible with
`setGlobalPrivateDnsModeSpecifiedHost`, so `INTERNET` is the one deliberate
deviation.

## Build

macOS, no npm. The scripts use Android Studio's bundled JDK unless `JAVA_HOME`
is set.

```bash
./release.sh   # bumps versionCode, signed APK -> ~/Desktop/claustrum-release.apk
./debug.sh     # debug APK -> ~/Desktop/claustrum-debug.apk

# tests and lint
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew testDebugUnitTest lintDebug
```

- Release builds are signed with **Cadence's release key**: `keystore.properties`
  (gitignored) points at it. See `keystore.properties.example`. Always use the
  same key, or the installed device owner can't be updated.
- The debug build installs as a **separate app** (`ch.novusopus.claustrum.debug`).
  You can try it on any phone without touching the provisioned release build. It
  isn't device owner, so it can't lock anything.
- Toolchain: AGP 9.4.1 (built-in Kotlin), Gradle 9.8.2, compileSdk/targetSdk 37,
  minSdk 33, no AndroidX.

## Set up a device (provisioning)

Android only allows a device owner on a phone with **no accounts** and **one
user**. Check both first:

```bash
adb shell dumpsys account     # must list no accounts ("Accounts: 0" for every user)
adb shell pm list users       # must list only UserInfo{0:Owner…}
```

- **Accounts:** remove them temporarily (Settings › Passwords & accounts) and add
  them back after provisioning. Some apps (mail, contacts, sync, password
  managers) register accounts too.
- **Users / profiles:** secondary users, a guest, a work profile or a Private
  Space must be deleted first. Their data goes with them, so back up first.
  Otherwise `dpm set-device-owner` fails with "already several users on the
  device". Once Claustrum is device owner, Android itself blocks new profiles.

Then:

1. Make sure the phone is **online**. Android checks the NextDNS host when it is set.
2. Developer options › **USB debugging** on, connect, `adb devices`.
3. `adb install ~/Desktop/claustrum-release.apk`
4. `adb shell dpm set-device-owner ch.novusopus.claustrum/.AdminReceiver`.
   Expected output: `Success: Device owner set to package ch.novusopus.claustrum`.
5. Open Claustrum. Enter the NextDNS hostname (NextDNS › Setup › Android, e.g.
   `abc123.dns.nextdns.io`; a device name prefix like `Pixel-abc123…` also
   works). Write the code on paper and type it back. The phone locks immediately.
6. The screen should say **Gesperrt — DNS: abc123.dns.nextdns.io**, with
   "Aktive Sperren: Private DNS, abgesicherter Modus, Nutzer hinzufügen".
7. Add your accounts back. Run the [test checklist](TESTING.md).

Keep the paper somewhere that takes effort to reach. See [Limits](#limits) for
what still gets around the lock without it.

### Moving to a new phone

Remove Claustrum from the old phone (below), then provision the new one as
above. The code and settings don't transfer (backup and device transfer are
off on purpose), so the new phone gets a new code.

## Update

The update must be signed with the same key and have a higher `versionCode`.
`./release.sh` takes care of both.

1. In Claustrum, **unlock** with the code. That lifts all restrictions,
   including the ADB block in hardened mode. In hardened mode, then switch USB
   debugging back on under Developer options. Turning the restriction off doesn't
   re-enable it.
2. `adb install -r ~/Desktop/claustrum-release.apk`
3. The update keeps the unlock window running and relocks at its end. Or tap
   "Jetzt wieder sperren".

(Tapping the APK in a file manager also works, locked or not, because installing
apps isn't restricted. ADB is the documented path.)

## Remove

**Normal way:** unlock › Einstellungen › **Claustrum entfernen …** › type the
code › **Endgültig entfernen**. That clears all of Claustrum's restrictions, gives
up device ownership and opens the uninstall prompt. Private DNS stays set to
NextDNS but can be changed again in Settings.

Check afterwards: `adb shell dpm list-owners` lists nothing.

**Emergency exit:** factory reset (Settings › System › Reset options, or
recovery mode). It wipes the phone, which is the point. `adb shell dpm
remove-active-admin` does **not** work on a device owner that wasn't built as
`testOnly`.

## Hardened mode

Off in stage 1. Turn it on (unlocked › Einstellungen › Gehärteter Modus) only
after every item in the checklist has passed. From the next lock on, it also sets
`DISALLOW_DEBUGGING_FEATURES`: ADB and wireless debugging are off and Developer
options are unavailable until you unlock. After unlocking, switch USB debugging
(and possibly Developer options) back on by hand.

Hardened mode removes **ADB** only. An APK signed with the release key can still
be installed by tapping it, locked or not (see [Limits](#limits)).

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

## Limits

It's friction, not a vault. Things Claustrum can't stop:

- **The NextDNS dashboard.** Claustrum enforces the hostname, not what the
  profile blocks. Anyone logged in at my.nextdns.io can unblock YouTube in
  seconds. Make the NextDNS account password random, write it on the code paper,
  and sign out every session (phone and Mac).
- **The release key.** It's Cadence's key, kept on the Mac. A modified Claustrum
  signed with it installs over the real one by tapping the APK, even locked and
  in hardened mode. The key, not hardened mode, is the real gate.
- **Anything that resolves names elsewhere:** a browser's own DNS-over-HTTPS with
  a custom provider (Chrome/Firefox "Secure DNS"; leave it on automatic/off), Tor,
  browser-built-in VPNs or proxies, a manual Wi-Fi proxy. NextDNS's Privacy ›
  *Block bypass methods* covers some of these, but it may also block VPN
  services, so test it alongside Proton first.
- **Inside an unlock window**, the spec clears all of Claustrum's restrictions,
  so two things become possible:
  - **Safe mode.** Rebooting into safe mode keeps Claustrum from running, so
    nothing relocks until the next normal boot.
  - **Users.** A user or guest added during the window keeps existing after
    the relock. Claustrum still puts the DNS host back (directly, see above).

  Both need the code first. Keeping safe mode and adding users blocked during
  the window would close this; that's a decision for the spec.
- **A factory reset**, which is the deliberate exit.
- **A determined person with the code paper.**
