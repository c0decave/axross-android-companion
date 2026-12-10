# axross-android-companion: the extended README

The short version: [README.md](../README.md).

## Contents

- [At a glance](#at-a-glance)
- [What it does](#what-it-does)
- [Opt-in features](#opt-in-features)
- [Install and connect](#install-and-connect)
- [Permissions](#permissions)
- [Security and privacy](#security-and-privacy)
- [The ADB helpers](#the-adb-helpers)
- [Build](#build)
- [Signing](#signing)
- [Releasing](#releasing)
- [CI and the supply chain](#ci-and-the-supply-chain)
- [What is verified](#what-is-verified)
- [Licence](#licence)

## At a glance

| | |
|---|---|
| Version | 0.4.1, protocol 2, revision 5 |
| Tested | JVM unit tests; emulators Android 14 (required) and 8.0; not yet a real phone ([What is verified](#what-is-verified)) |
| Code | Java only, no library in the APK |
| Android | minSdk 26 (Android 8.0), targetSdk 36 |
| Application id | `io.github.c0decave.axross.companion` (CI's debug builds: `io.github.c0decave.axross.companion.debug`) |
| Socket | abstract `axross-companion`, reached with `adb forward` |
| Docs | [PROTOCOL.md](PROTOCOL.md) (JSON Schema and fixtures in [protocol/](../protocol/)), [SECURITY.md](SECURITY.md), [ARCHITECTURE.md](ARCHITECTURE.md) |

axross's Messages window and axross-android-buddy talk to it through
`adb forward`; nothing else can.

## What it does

| | |
|---|---|
| Contacts | names, numbers (with types), photos (`contacts.list`, `contacts.photo`) |
| Call log | read only: number, name, kind, date, duration, SIM slot (`calls.list`; READ_CALL_LOG) |
| SIMs | the active subscriptions; which one is the default for SMS |
| Conversations | threads with contact names, last message, unread count; a thread's SMS and MMS, newest first, paged; search; one message. Messages whose thread_id names no thread are threads of their own (`"orphan": true`) |
| MMS | the parts of a message and their data (pictures, audio, text, vCards) |
| Sending | SMS to 1..10 recipients, on a chosen SIM, multipart; events `sms.sent`, `sms.failed`, `sms.delivered` |
| Send store | each send kept for a day (numbers and states, no text): `sms.status` answers, and a send asked for again is not sent twice, also after a restart of the service or the phone |
| New messages | `message.received` (and `messages.changed`) while axross is subscribed, also when another app is the default SMS app |
| Mark read, delete | only as the default SMS app (Android ignores other apps' writes); `not_default_sms_app` otherwise |
| Backup | export of everything, streamed (optionally paced by the client's acks); restore of SMS as the default SMS app, after the user agreed on the phone |
| What can't be read | `messages.stats` (revision 5): counts only, see below |

**What Android hides from a non-default SMS app** (since Android 6), counted
by `messages.stats` (SMS by type, MMS by box and type, threads, orphans, and
how many messages the provider keeps back):

- only sent and received SMS; only sent and received, downloaded MMS;
- never drafts, the outbox, failed or queued messages, or MMS not downloaded yet;
- since Android 14 only the SIMs of the companion's own user/profile;
- RCS chats are not in Android's store at all (Google Messages keeps them in
  its own database). The chat copy below keeps new ones from their notifications.

**Not yet:** sending MMS (`mms.send` answers `not_implemented`), restoring
MMS, downloading MMS while the companion is the default SMS app, editing
contacts.

## Opt-in features

Each one has its own switch in the app, **off by default**, turned on only by
the phone's user. Details: [PROTOCOL.md](PROTOCOL.md) sections 11 and 12.

| Switch | What the computer gets | Also needs |
|---|---|---|
| `screen` | the screen as H.264 (MediaCodec) or JPEG, up to 60 pictures a second; the app in front (`window.foreground`) | Android's capture dialog before every stream |
| `control` | taps, long presses, swipes, global actions (back, home, recents ...), text into the focused field | the accessibility service, enabled by the user in Settings |
| `clipboard` | setting the clipboard (`clipboard.set`) | - |
| `clipboard_read` | reading the clipboard (`clipboard.get`); sensitive clips are never sent | - |
| `share` | sharing files into apps (the computer shares through the shell) | - |
| `notifications` | the notifications of the messenger apps the user ticks (WhatsApp, Signal, Telegram, Threema, Element, the SMS apps); open and quick reply | notification access; `control` for open and reply |
| `chat_copy` | "Keep a copy of new chat messages": Google Messages' and Samsung Messages' chat notifications (RCS among them) kept, encrypted, for `chats.list` | notification access |
| `keep_awake` | the screen kept on while a computer session asks for it | - |

- Typing into messengers goes only into the field and chat where it began
  (`input.focus` token; `focus_changed` otherwise).
- FLAG_SECURE windows stay black; nothing works around that.
- The shell can open the app at a switch (`ShellStartActivity --es show_optin
  <switch>`), marked for the user to tap; that changes nothing.

## Install and connect

This is what axross and axross-android-buddy do over ADB (the
[README's quickstart](../README.md#quickstart) has the full command list).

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
- **Release assets**: `axross-android-companion-<version>.apk`,
  `axross-adb-audio-<version>.jar`, `axross-adb-mirror-<version>.jar`,
  `axross-adb-display-<version>.jar`, `SHA256SUMS` (with provenance
  attestations) and `SHA256SUMS.sig` (Ed25519, by the companion release key
  pinned in [security/release-keys.txt](../security/release-keys.txt)).
- **Updates come from the computer.** The companion has no internet
  permission and never fetches anything. axross-android-buddy and axross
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
| FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC | the listening service | install-time |
| FOREGROUND_SERVICE_MEDIA_PROJECTION | the screen stream (switch `screen`) | install-time |
| WAKE_LOCK | the screen kept on (switch `keep_awake`) | install-time |
| **The default SMS app role** | delete, mark read, restore | **no: always the user's tap on the phone** |

¹ SMS and call-log permissions are "hard restricted" since Android 10: only an
app whose installer allowed them can get them. `adb install` (and `pm
install`) allows them unless `--restrict-permissions` is given; an APK
installed from a browser or a file manager cannot get them by `pm grant`.

- **Vendors that refuse `pm grant`** (MIUI/HyperOS: the developer option "USB
  debugging (Security settings)"): axross opens the app and the user taps
  "Grant permissions".
- **The default SMS app** is never taken silently: the restore screen asks
  Android, which asks the user. Afterwards a notification asks the user to
  make their own messaging app the default again (Android does not let an app
  give the role back).
- **While it is the default** it stores incoming SMS, but MMS that arrive
  meanwhile are not received (the carrier's notification reaches only the
  default app). Keep that time short.

## Security and privacy

Full rules and where each is enforced: [SECURITY.md](SECURITY.md).

- **No network**: no INTERNET permission, checked in the manifest and in the built APK.
- **Only ADB**: an abstract socket that serves only uid 2000 (shell/adbd) and 0 (root).
- **Exported only where needed**: the launcher (takes no token); the service,
  its start activity and the shell's other activities (guarded by DUMP, which
  the shell has and apps do not); the system-bound services and the receivers
  and service Android requires of an SMS app (each guarded by a permission
  only the system holds); `ComposeActivity` (SENDTO), which only shows a text.
  Table: [SECURITY.md, "What is exported"](SECURITY.md#what-is-exported).
- **Sends only from a session**: every send comes from a connected,
  authenticated axross session, never from an intent.
- **Every request checked**: sizes, ids, recipients; at most 10 recipients,
  20 messages a minute, 100 an hour.
- **Nothing personal in the log**: no message text, number or name.
- **Switches are consent, not a boundary**: whoever holds the ADB connection
  could tap them too. ADB itself is the boundary; switches ignore taps through
  an overlay.

**What the app keeps on the phone:**

| Data | Where, how long |
|---|---|
| Send store | numbers and states of the SMS it sent, never the text; one day; never in a backup |
| Chat copy | only while `chat_copy` is on; at most 5,000 messages and 30 days; AES-GCM with a key in the Android keystore; never in a backup; deleted when the switch goes off; one-time codes left out (a heuristic) |
| Notification mirror | memory only, at most 200, only while a session listens |
| Tokens | memory only, at most 8, gone when the service stops |

## The ADB helpers

Three helpers are **not part of the app**: axross-android-buddy runs them with
`app_process` as the shell, only when its user chooses the feature. Each is a
release asset, built twice from clean in CI (the same bytes) and pinned by
SHA-256 in the buddy. Each deletes its jar at its start, logs nothing
personal and exits with its connection.

| Helper | What for | Details |
|---|---|---|
| `axross-adb-audio` | "Phone audio here": the phone's sound on the computer during the live view. No microphone, no calls, nothing kept | [ADB-AUDIO.md](ADB-AUDIO.md) |
| `axross-adb-mirror` | the buddy's **fast mode**: the screen as H.264 at up to 60 pictures a second, input through InputManager; also a camera view (Android 12+), one app on a display of its own (Android 10+), keyboard and gamepad as HID devices via `/dev/uhid` | [ADB-MIRROR.md](ADB-MIRROR.md) |
| `axross-adb-display` | turns the phone's own display off while mirrored, and on again, also when the computer or the cable goes | [ADB-DISPLAY.md](ADB-DISPLAY.md) |

- **The fast mode bypasses the companion's switches** and Android's capture
  consent (it has the shell's rights), so the buddy starts it only after a
  notice. FLAG_SECURE windows stay black.
- **Inside the APK since 0.4.0**: with the companion installed, the buddy runs
  a helper from the installed APK after checking its digest and signing
  certificate, and pushes no jar; without it, the buddy pushes the jar. The
  app never runs them and declares nothing new for them
  ([HELPERS-IN-APK.md](HELPERS-IN-APK.md)).

## Build

Needs JDK 17, Gradle 8.14.x and the Android SDK (platform 36) with
`ANDROID_HOME` set.

```sh
gradle -p android testDebugUnitTest      # JVM unit tests (protocol, checks, fixtures; the ADB helpers')
gradle -p android assembleDebug          # -> android/app/build/outputs/apk/debug/app-debug.apk
for h in audio mirror display; do        # each helper: tests, build/<h>/axross-adb-<h>-<version>.jar (built twice, compared)
  bash scripts/ci/build_helper.sh "$h"
done
python3 -I scripts/ci/check_protocol.py  # schema, fixtures and docs/PROTOCOL.md agree
python3 -I scripts/ci/check_manifest.py  # permissions and exported components
bash scripts/smoke_test.sh android/app/build/outputs/apk/debug/app-debug.apk   # in an emulator
```

There is no Gradle wrapper in the repository: `gradle wrapper
--gradle-version 8.14.6` inside `android/` makes one (CI installs that Gradle
itself).

## Signing

The release workflow signs the APK with a key **you** make and keep. No script
here generates one, and none belongs in the repository (`.gitignore` refuses
the usual file names). An app can only be updated by an APK signed with the
same key: keep it safe.

```sh
keytool -genkeypair -v -keystore axross-companion-release.jks -storetype PKCS12 \
  -alias axross-companion -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 axross-companion-release.jks        # the value of COMPANION_KEYSTORE_BASE64
keytool -list -v -keystore axross-companion-release.jks -alias axross-companion | grep SHA256
```

**Environment secrets** (GitHub: Settings → Environments → **release**;
create it, consider "Required reviewers"):

| Secret | What it is |
|---|---|
| `COMPANION_KEYSTORE_BASE64` | the keystore file (PKCS12 or JKS), base64 in one line |
| `COMPANION_KEYSTORE_PASSWORD` | the keystore's password |
| `COMPANION_KEY_ALIAS` | the key's alias (`axross-companion` above) |
| `COMPANION_KEY_PASSWORD` | the key's password (with PKCS12: the keystore's) |

**Repository variable** (Settings → Secrets and variables → Actions →
Variables):

| Variable | What it is |
|---|---|
| `COMPANION_CERT_SHA256` | the certificate's SHA-256 (from `keytool -list -v`, with or without colons). The release fails if the APK is signed by any other certificate; axross can pin the same value |

## Releasing

A release has a second key: the **companion release key** (Ed25519). It signs
`SHA256SUMS`; the buddy and axross trust a release only with a valid
`SHA256SUMS.sig` by a key they pin. It never goes to CI or into a repository;
only its public half is pinned, in
[security/release-keys.txt](../security/release-keys.txt) (`release.yml`
refuses to build while none is).

```sh
python3 scripts/sign_release.py pubkey --key PATH/companion-release-key   # the line to pin
python3 scripts/sign_release.py self-test                                  # needs `cryptography`
```

1. **Version**: set `companion.version` in `android/gradle.properties`, give
   `CHANGELOG.md` its dated `## X.Y.Z (date)` section (not "unreleased"), tag
   `vX.Y.Z` and push the tag.
2. **CI draft**: `release.yml` runs the whole CI, then:
   - builds, signs and verifies the APK (and that it asks for no network permission);
   - builds the three helpers' jars (`scripts/ci/build_helper.sh`), each twice from clean, the same bytes;
   - writes `SHA256SUMS` over the APK and the three jars only, first line
     `# axross-android-companion X.Y.Z` (its only comment; the buddy and axross
     require it, and `sign_release.py` refuses one without it or with another
     version than the tag);
   - attests the provenance and makes a **draft** release with the files.
3. **Sign** on your own machine:
   `python3 scripts/sign_release.py release vX.Y.Z --key PATH/companion-release-key`
   downloads the draft's `SHA256SUMS`, checks every file of the draft against
   it, signs it and uploads `SHA256SUMS.sig`. `--publish` publishes the draft
   afterwards (or publish by hand).
4. **Pin** the new APK's and jars' SHA-256 in axross-android-buddy
   (`buddy_companion::setup::PINNED`; `PINNED` in `src/audio/helper.rs`,
   `src/fastmode.rs` and `src/display.rs`) and in axross.

**Anyone can check a release:** `python3 scripts/sign_release.py verify
SHA256SUMS` (with `SHA256SUMS.sig` beside it), then `sha256sum -c SHA256SUMS`.

## CI and the supply chain

`.github/workflows/ci.yml`, on every push:

| Job | What it checks |
|---|---|
| checks | `scripts/check_pins.py` (every action pinned by commit SHA, exact Gradle versions, no library in the app), `scripts/ci/check_protocol.py`, `scripts/ci/check_manifest.py` |
| build | `scripts/ci/build.sh`: JVM unit tests (app and helpers), debug APK, the release APK built twice and compared, each helper's jar built twice and compared, lint (reported), the APK's permissions (`aapt2 dump permissions`: no INTERNET) and merged manifest, the helpers' classes in the APK never called by the app |
| smoke | `scripts/smoke_test.sh` in emulators: Android 14 must pass, Android 8.0 is run and reported |

**The smoke test** does what axross does and then checks:

- `pm grant`, `am start-foreground-service --es token`, `adb forward`, the
  reference client's handshake (hello and auth);
- status, SIMs, contacts, threads and the refusals; other sessions refused
  (before hello, a version-1 hello, an unknown token, a wrong proof, before
  auth, a broken frame);
- an SMS to the emulator's own number asked for twice with one `client_ref`
  (sent once) and its `sms.sent`; an export paced by `backup.ack`; eight more
  tokens pushing the first out;
- a restart of the service in a new process: the same send store, the send
  still known, its `client_ref` a duplicate;
- the fallback start through `ShellStartActivity`, `MainActivity` refusing a
  token, `show_optin` leaving the switch off;
- the ADB helpers started from the installed APK (and refused with a wrong
  digest); a real screen stream (`smoke-screen`);
- at the end: the process alive, no crash, and no text, number or token in the
  app's log.

**Supply chain:** Gradle's own dependencies (the Android Gradle Plugin's tree
from Google's Maven repository, JUnit from Maven Central) are verified by
SHA-256 (`android/gradle/verification-metadata.xml`;
[ARCHITECTURE.md](ARCHITECTURE.md), "Supply chain"). The APK contains only
this repository's classes.

## What is verified

CI runs: first green 45792356217; with Gradle's checksums enforced
45803878703; protocol 2: 45867913452.

**On the JVM, every push:**

- every shared fixture: sends through the real send store and tracker,
  exports through the real window, proofs from the fixtures' token;
- the send store across simulated restarts, crashes, corrupt files, a forward
  jump of the phone's clock and a failed write; its `dropped_through` across
  restarts, out-of-order and capped drops; `next_id` under the allocation lock
  with concurrent sends;
- an export waiting for acks while a ping is answered;
- lint (one finding: OldTargetApi; targetSdk 36 is the highest the Android
  Gradle Plugin 8.13 supports), the APK's permissions and merged manifest,
  Gradle's dependencies by SHA-256.

**In emulators** (Android 14 required, Android 8.0): install, `pm grant` of
every permission, the start from the shell, the connection from uid 2000, the
handshake, status, SIMs, contacts, threads; the refusals (too many
recipients, bad numbers, empty text, `mms.send`, delete and mark read without
the SMS role); an SMS sent once for two requests (`duplicate: true`) with
`sms.sent` and `sms.status` by `send_id` and `client_ref`; an incoming SMS
(from the emulator's console) as `message.received`; the sent SMS in a
thread, `messages.search`, `message.get`, a streamed `backup.export`; no
number, text or token in the log.

**Seen, not failures:** no delivery report on Android 8.0's emulator within
20 s; Android 14's emulator does not loop an SMS to its own number back to
its inbox (the injected SMS covers `message.received`).

**Not verified yet:** real phones and vendors' message stores (threads, MMS
parts), MMS at all, the default-SMS-app flow (restore, delete, mark read),
dual SIM, Android 15+'s dataSync time limit.

## Licence

Apache-2.0 ([LICENSE](../LICENSE)), as axross. The APK carries the licence
text (`assets/licenses/LICENSE`).
