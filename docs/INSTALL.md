# Install, connect and permissions

What axross and axross-android-buddy do over ADB, step by step, and every
permission. Overview: [README-full.md](README-full.md). The full command
list: the [README's quickstart](../README.md#quickstart).

## Contents

- [Install and connect](#install-and-connect)
- [Release assets and updates](#release-assets-and-updates)
- [Permissions](#permissions)
- [When a grant or the start is refused](#when-a-grant-or-the-start-is-refused)
- [The default SMS app](#the-default-sms-app)

## Install and connect

| Step | Command |
|---|---|
| install | `adb install -r axross-android-companion-<version>.apk` |
| grant | `adb shell pm grant io.github.c0decave.axross.companion android.permission.<P>` ([Permissions](#permissions)) |
| start | `adb shell am start-foreground-service -n io.github.c0decave.axross.companion/.CompanionService --es token $TOKEN` |
| start, fallback | `adb shell am start -n io.github.c0decave.axross.companion/io.github.c0decave.axross.companion.ShellStartActivity --es token $TOKEN` |
| connect | `adb forward tcp:38999 localabstract:axross-companion` |
| open the app | `adb shell am start -n io.github.c0decave.axross.companion/.MainActivity` (when a grant failed: the user grants there) |
| try it | `python3 -I scripts/ci/companion_client.py --port 38999 --token $TOKEN call threads.list '{"limit": 5}'` |

- **The token**: 32 random bytes, new for each start of axross. The companion
  proves in the handshake that it was given it, so the client knows it talks
  to the companion and not to another app on the socket's name
  ([PROTOCOL.md](PROTOCOL.md), section 4).
- **The fallback start**: an activity without a screen that only the shell may
  start, for where Android refuses `am start-foreground-service` from the
  shell. The app's own screen takes no token.
- **While connected** the phone shows "axross is connected"; the service stops
  by itself five minutes after the last client left.

## Release assets and updates

- **Assets**: `axross-android-companion-<version>.apk`,
  `axross-adb-audio-<version>.jar`, `axross-adb-mirror-<version>.jar`,
  `axross-adb-display-<version>.jar`, `axross-adb-clipboard-<version>.jar`, `SHA256SUMS` (with provenance
  attestations) and `SHA256SUMS.sig` (Ed25519, by the companion release key
  pinned in [security/release-keys.txt](../security/release-keys.txt)).
- **Updates come from the computer.** The companion never fetches
  anything (its only socket is a connect to the phone's own 127.0.0.1 for the sealed adb
  relay, when the user switched it on; docs/SECURITY.md). axross-android-buddy and axross
  download a release on the computer, check the signature and the checksum,
  and install it over ADB.

## Permissions

| Permission | What for | `pm grant` over ADB? |
|---|---|---|
| READ_SMS | threads, messages, MMS, search, export | yes, when installed by `adb install`¹ |
| SEND_SMS | `sms.send` | yes¹ |
| RECEIVE_SMS | `SMS_RECEIVED` (new messages at once) | yes¹ |
| READ_CONTACTS | contacts, names in threads | yes |
| READ_PHONE_STATE | the SIMs (dual SIM), a send on a chosen SIM, the radio's state (`telephony.info`) | yes |
| READ_CALL_LOG | the call log (`calls.list`, read only) | yes¹ |
| POST_NOTIFICATIONS (Android 13+) | the "connected" notification, the restore question | yes |
| FOREGROUND_SERVICE, FOREGROUND_SERVICE_SPECIAL_USE (Android 14+), FOREGROUND_SERVICE_DATA_SYNC (Android 10-13) | the listening service | install-time |
| FOREGROUND_SERVICE_MEDIA_PROJECTION | the screen stream (switch `screen`) | install-time |
| WAKE_LOCK | the screen kept on (switch `keep_awake`); the CPU kept awake while an adb relay carries data (switch `relay`) | install-time |
| INTERNET | the sealed adb relay's one connect to the phone's own 127.0.0.1 (switch `relay`, off by default); no other network use | install-time |
| **The default SMS app role** | delete, mark read, restore | **no: always the user's tap on the phone** |

¹ SMS and call-log permissions are "hard restricted" since Android 10: only an
app whose installer allowed them can get them. `adb install` (and `pm
install`) allows them unless `--restrict-permissions` is given; an APK
installed from a browser or a file manager cannot get them by `pm grant`.

## When a grant or the start is refused

- **Vendors that refuse `pm grant`** (MIUI/HyperOS: the developer option "USB
  debugging (Security settings)"): axross opens the app and the user taps
  "Grant permissions".
- **Android refuses `am start-foreground-service` from the shell**: use the
  fallback start through `ShellStartActivity` ([above](#install-and-connect)).

## The default SMS app

- **Never taken silently**: the restore screen asks Android, which asks the
  user.
- **Afterwards** a notification asks the user to make their own messaging app
  the default again (Android does not let an app give the role back).
- **While it is the default** it stores incoming SMS, but MMS that arrive
  meanwhile are not received (the carrier's notification reaches only the
  default app). Keep that time short.
