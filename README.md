# axross-android-companion

A small open-source Android app that [axross](https://github.com/c0decave/axross),
the multi-protocol file manager, installs on a phone over ADB. It holds the
SMS and contacts permissions and does what Android does not let a computer
do over ADB: **read** SMS, MMS and contacts reliably, **send** SMS, and
report new messages as they arrive. axross's Messages window talks to it
through `adb forward` - nothing else can.

**Status: 0.4.1** (protocol 2, revision 5). CI builds it, tests it on the JVM and
runs it in emulators (Android 14 and 8.0); it has not yet run on a real
phone (see [What is verified](#what-is-verified)).

- Java only, no library in the APK, minSdk 26 (Android 8.0), targetSdk 36.
- Application id `io.github.c0decave.axross.companion` (CI's debug builds:
  `io.github.c0decave.axross.companion.debug`).
- The protocol: [docs/PROTOCOL.md](docs/PROTOCOL.md), with a JSON Schema and
  fixtures in [protocol/](protocol/); the security design:
  [docs/SECURITY.md](docs/SECURITY.md); how it is built:
  [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## What it does

| | |
|---|---|
| Contacts | names, numbers (with types), photos (`contacts.list`, `contacts.photo`) |
| Call log | read only: number, name, kind, date, duration, SIM slot (`calls.list`; READ_CALL_LOG) |
| SIMs | the active subscriptions, which one is the default for SMS |
| Conversations | threads with contact names, last message, unread count; a thread's SMS and MMS, newest first, paged; search; one message. Messages whose thread_id names no thread are listed as threads of their own (`"orphan": true`) |
| What can't be read, and why | `messages.stats` (revision 5): counts of SMS by type, MMS by box and type, threads, orphans, and how many messages the provider keeps from the companion - counts only. As an app that is not the default SMS app the companion gets Android's restricted views (since Android 6): only sent and received SMS, only sent and received, downloaded MMS - never drafts, the outbox, failed or queued messages, or MMS not downloaded yet; since Android 14 also only the SIMs of the companion's own user/profile. RCS chats are not in Android's store at all: Google Messages keeps them in its own database |
| RCS chats (from now on) | the switch "Keep a copy of new chat messages" (off by default): what Google Messages' and Samsung Messages' notifications show is kept, encrypted, for `chats.list` |
| MMS | the parts of a message and their data (pictures, audio, text, vCards) |
| Sending | SMS to 1..10 recipients, on a chosen SIM, multipart; `sms.sent`, `sms.failed`, `sms.delivered` events; each send kept for a day in a send store (numbers and states, no text), so that `sms.status` answers and a send asked for again is not sent twice - also after the service or the phone restarted |
| New messages | `message.received` (and `messages.changed`) while axross is subscribed - also when another app is the default SMS app |
| Mark read, delete | only as the default SMS app (Android ignores other apps' writes): `not_default_sms_app` otherwise |
| Backup | export of everything, streamed (optionally paced by the client's acks); restore of SMS, after the phone's user agreed on the phone, as the default SMS app |

Beside the app, a release carries **axross-adb-display**
(`axross-adb-display-<version>.jar`): a small helper axross-android-buddy
runs with `app_process` while it mirrors the screen, to turn the phone's
own display off and on again - also when the computer or the cable goes
([docs/ADB-DISPLAY.md](docs/ADB-DISPLAY.md)). It is never installed.

Since 0.4.0 the code of the three ADB helpers (axross-adb-audio,
axross-adb-mirror, axross-adb-display) is also inside the APK: on a phone
with the companion installed the buddy runs a helper from the installed
APK, after checking its digest and signing certificate, and pushes no jar;
without the companion it pushes the jar as before. The app itself never
runs them and declares nothing new for them
([docs/HELPERS-IN-APK.md](docs/HELPERS-IN-APK.md)).

Later: sending MMS (`mms.send` answers `not_implemented`), restoring MMS,
downloading MMS while the companion is the default SMS app, editing contacts.

## Install and connect (what axross does)

```sh
adb install -r axross-android-companion-0.1.3.apk
for p in READ_SMS SEND_SMS RECEIVE_SMS READ_CONTACTS READ_PHONE_STATE READ_CALL_LOG POST_NOTIFICATIONS; do
  adb shell pm grant io.github.c0decave.axross.companion android.permission.$p
done
TOKEN=$(python3 -c 'import secrets; print(secrets.token_hex(32))')
adb shell am start-foreground-service -n io.github.c0decave.axross.companion/.CompanionService --es token $TOKEN
adb forward tcp:38999 localabstract:axross-companion
python3 -I scripts/ci/companion_client.py --port 38999 --token $TOKEN call threads.list '{"limit": 5}'
```

The token (32 random bytes, new for each start of axross) is how the
client knows that it talks to the companion and not to another app on the
socket's name: the companion proves in the handshake that it was given it
(docs/PROTOCOL.md, section 4). Where Android refuses
`am start-foreground-service` from the shell, the fallback is

```sh
adb shell am start -n io.github.c0decave.axross.companion/io.github.c0decave.axross.companion.ShellStartActivity --es token $TOKEN
```

(an activity without a screen that only the shell may start; the app's own
screen takes no token).

The phone shows "axross is connected" while a client is attached; the
service stops by itself five minutes after the last one left. Release
assets: `axross-android-companion-<version>.apk`, `axross-adb-audio-<version>.jar`,
`axross-adb-mirror-<version>.jar`, `axross-adb-display-<version>.jar`, `SHA256SUMS` (with provenance attestations) and `SHA256SUMS.sig`, the
Ed25519 signature of `SHA256SUMS` by the companion release key
(`security/release-keys.txt`). **Updates come from the computer:** the
companion has no internet permission and never fetches anything;
axross-android-buddy and axross download a release on the computer, check
the signature and the checksum, and install it over ADB.

### Permissions: which need the phone's user

| Permission | What for | `pm grant` over ADB? |
|---|---|---|
| READ_SMS | threads, messages, MMS, search, export | yes, when installed by `adb install`¹ |
| SEND_SMS | `sms.send` | yes¹ |
| RECEIVE_SMS | `SMS_RECEIVED` (new messages at once) | yes¹ |
| READ_CONTACTS | contacts, names in threads | yes |
| READ_PHONE_STATE | the SIMs (dual SIM), a send on a chosen SIM, the radio's state (`telephony.info`) | yes |
| READ_CALL_LOG | the call log (`calls.list`, read only) | yes¹ |
| POST_NOTIFICATIONS (Android 13+) | the "connected" notification, the restore question | yes |
| FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC | the listening service | install-time, nothing to grant |
| **The default SMS app role** | delete, mark read, restore | **no - always the user's tap on the phone** |

¹ SMS and call-log permissions are "hard restricted" since Android 10: they can be
granted only to an app whose installer allowed them. `adb install` (and
`pm install`) allows them unless `--restrict-permissions` is given; an APK
installed from a browser or a file manager cannot get them by `pm grant`.
Some vendor systems refuse `pm grant` altogether (MIUI/HyperOS: the
developer option "USB debugging (Security settings)"); then axross opens
the app (`adb shell am start -n io.github.c0decave.axross.companion/.MainActivity`)
and the user taps "Grant permissions".

Becoming the default SMS app is never done silently: the restore screen
asks Android, which asks the user; afterwards a notification asks the user
to make their own messaging app the default again (Android does not let an
app give the role back). While the companion is the default it stores
incoming SMS, but MMS that arrive meanwhile are not received (the carrier's
notification reaches only the default app) - keep that time short.

## Security in short

No INTERNET permission (no network access at all); the socket is abstract
and accepts only uid 2000 (shell/adbd) and 0 (root); nothing is exported
but the launcher (which takes no token), the listening service and its
start activity (both guarded by DUMP, which the shell has and apps do not)
and the components Android requires of an SMS app (each guarded by a
permission only the system holds); every send comes from a connected axross
session, never from an intent; every request is checked (sizes, ids,
recipients; at most 10 recipients, 20 messages a minute, 100 an hour); no
message text, number or name is logged. The one file the app keeps is its
send store: for a day, the numbers and states of the SMS it sent, never the
text, never in a backup - and, only while the switch "Keep a copy of new
chat messages" is on (off by default), the chat copy: the messages the SMS
apps' notifications show (RCS chats among them), at most 5,000 and 30 days,
AES-GCM-encrypted with a key in the Android keystore, never in a backup,
deleted when the switch goes off. Details: [docs/SECURITY.md](docs/SECURITY.md).

The phone audio's helper, `axross-adb-audio` (from `android/audio`, a
release asset beside the APK, not part of the app): axross-android-buddy
runs it over ADB with the shell's rights, as scrcpy does, only when its
user turns "Phone audio here" on, to play the phone's sound on the
computer during the live view. No microphone, no calls, nothing kept or
logged; it deletes its jar at its start and exits with its connection.
Details: [docs/ADB-AUDIO.md](docs/ADB-AUDIO.md).

## Build

You need JDK 17, Gradle 8.14.x and the Android SDK (platform 36) with
`ANDROID_HOME` set.

```sh
gradle -p android testDebugUnitTest      # the JVM unit tests (protocol, checks, fixtures; the ADB helpers')
gradle -p android assembleDebug          # -> android/app/build/outputs/apk/debug/app-debug.apk
for h in audio mirror display; do        # each ADB helper: its tests, build/<h>/axross-adb-<h>-<version>.jar (twice, compared)
  bash scripts/ci/build_helper.sh "$h"
done
python3 -I scripts/ci/check_protocol.py  # schema, fixtures and docs/PROTOCOL.md agree
python3 -I scripts/ci/check_manifest.py  # permissions and exported components
bash scripts/smoke_test.sh android/app/build/outputs/apk/debug/app-debug.apk   # an emulator
```

There is no Gradle wrapper in the repository (`gradle wrapper
--gradle-version 8.14.6` inside `android/` makes one; the CI installs that
Gradle itself).

## Signing

The release workflow signs the APK with a key **you** make and keep; no key
is generated by any script here and none belongs in the repository
(`.gitignore` refuses the usual file names). An app can only ever be
updated by an APK signed with the same key, so keep it safe:

```sh
keytool -genkeypair -v -keystore axross-companion-release.jks -storetype PKCS12 \
  -alias axross-companion -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 axross-companion-release.jks        # the value of COMPANION_KEYSTORE_BASE64
keytool -list -v -keystore axross-companion-release.jks -alias axross-companion | grep SHA256
```

On GitHub (Settings → Environments → **release**; create it, and consider
"Required reviewers") add these **environment secrets**:

| Secret | What it is |
|---|---|
| `COMPANION_KEYSTORE_BASE64` | the keystore file (PKCS12 or JKS), base64 in one line |
| `COMPANION_KEYSTORE_PASSWORD` | the keystore's password |
| `COMPANION_KEY_ALIAS` | the key's alias in it (`axross-companion` above) |
| `COMPANION_KEY_PASSWORD` | the key's password (with PKCS12: the keystore's) |

and this **repository variable** (Settings → Secrets and variables →
Actions → Variables):

| Variable | What it is |
|---|---|
| `COMPANION_CERT_SHA256` | the certificate's SHA-256 (from `keytool -list -v`, colons or not): the release fails if the APK is signed by any other certificate; axross can pin the same value |

## Releasing

Besides the APK signing key above, a release has a second key: the
**companion release key** (Ed25519), which signs the release's
`SHA256SUMS`. The buddy and axross deliver companion updates from the
computer and trust a release only with a valid `SHA256SUMS.sig` by a key
they pin. It never goes to CI or into a repository; only its public half
is pinned, in `security/release-keys.txt` (`release.yml` refuses to build
a release while none is):

```sh
python3 scripts/sign_release.py pubkey --key PATH/companion-release-key   # the line to pin
python3 scripts/sign_release.py self-test                                  # needs `cryptography`
```

The steps:

1. Set `companion.version` in `android/gradle.properties`, give
   `CHANGELOG.md` its dated `## X.Y.Z (date)` section (not "unreleased"),
   tag `vX.Y.Z` and push the tag.
2. `release.yml` runs the whole CI first, builds and signs the APK,
   verifies the signature (and that it asks for no network permission),
   builds the three ADB helpers' jars (`axross-adb-audio`,
   `axross-adb-mirror`, `axross-adb-display`; `scripts/ci/build_helper.sh`)
   each twice from clean (the same bytes), writes `SHA256SUMS` over the APK
   and the three jars (and refuses any missing or other file) - its first
   line `# axross-android-companion X.Y.Z`, the only comment, which
   axross-android-buddy and axross require (`sign_release.py` refuses a
   `SHA256SUMS` without it, or naming another version than the tag), attests the provenance and makes a
   **draft** release with the files and `SHA256SUMS`.
3. On your own machine, with the companion release key:
   `python3 scripts/sign_release.py release vX.Y.Z --key PATH/companion-release-key`
   downloads the draft's `SHA256SUMS`, checks every file of the draft
   against it, signs it and uploads `SHA256SUMS.sig`. Add `--publish` to
   publish the draft afterwards (or look at it and publish by hand).
4. Pin the new APK's and the three jars' SHA-256 in axross-android-buddy
   (`buddy_companion::setup::PINNED`; `PINNED` in `src/audio/helper.rs`,
   `src/fastmode.rs` and `src/display.rs`) and axross.

Anyone can check a release: `python3 scripts/sign_release.py verify
SHA256SUMS` (with `SHA256SUMS.sig` beside it), then `sha256sum -c SHA256SUMS`.

## CI and the supply chain

`.github/workflows/ci.yml`, on every push:

1. **checks** - `scripts/check_pins.py` (every action pinned by commit SHA,
   exact Gradle versions, no library in the app),
   `scripts/ci/check_protocol.py`, `scripts/ci/check_manifest.py`.
2. **build** - the JVM unit tests, the debug APK, lint (reported), the
   merged manifest's rules and the APK's permissions (`aapt2 dump
   permissions`: no INTERNET), axross-adb-mirror's tests and its jar built
   twice from clean and compared (its SHA-256 as a notice).
3. **smoke** - the APK in an emulator (`scripts/smoke_test.sh`): `pm grant`,
   `am start-foreground-service --es token`, `adb forward`, the reference
   client: the handshake (hello and auth), status, SIMs, contacts, threads,
   the refusals, other sessions refused (before hello, a version-1 hello,
   an unknown token, a wrong proof, before auth, a broken frame), an SMS to
   the emulator's own number asked for twice with one `client_ref` (sent
   once) and its `sms.sent` (naming the `client_ref`), an export paced by
   `backup.ack`, eight more tokens pushing the first out; then a restart of
   the service in a new process (the same send store, the send still known,
   its `client_ref` a duplicate), the fallback start through
   `ShellStartActivity`, `MainActivity` refusing a token; then the process
   alive, no crash, and no text, number or token in the app's log. Android
   14 must pass; Android 8.0 is run and reported.

Gradle's own dependencies (the Android Gradle Plugin's tree from Google's
Maven repository, JUnit from Maven Central) are verified by SHA-256
(`android/gradle/verification-metadata.xml`, docs/ARCHITECTURE.md, "Supply
chain"). The APK itself contains only this repository's classes.

## The ADB fast mode's helper

`axross-adb-mirror` (from `android/mirror`; since 0.3.0 a release asset
beside the APK, `axross-adb-mirror-<version>.jar`, in `SHA256SUMS`) is
not part of the app: axross-android-buddy starts it over ADB with
`app_process` as the shell for its **fast mode** - the screen through
MediaCodec's H.264 at up to 60 pictures a second, input through Android's
InputManager - only when its user chooses that mode on the computer,
after a notice. With the shell's rights it bypasses the companion's
switches and Android's screen-capture consent; protected (FLAG_SECURE)
windows stay black. It takes one client of the shell's uid on a random
abstract socket, deletes its jar at its start, logs nothing about the
screen or input and exits with its connection. The buddy's views of
their own use it too, each on its own notice: a **camera** (Android 12+;
Android's camera indicator shows while it is open), **one app on a
display of its own** (Android 10+; the display and the app's task go
with the session) and a **keyboard and gamepad as HID devices** through
`/dev/uhid` (removed with the session). The jar is built twice
from clean in CI (the same bytes); the buddy pins its SHA-256 and checks
it before every push. Details: [docs/ADB-MIRROR.md](docs/ADB-MIRROR.md).

## What is verified

In CI (first green run 45792356217; with Gradle's checksums enforced
45803878703; protocol 2: 45867913452), on every push:

- the JVM unit tests (92, including every shared fixture - the sends
  through the real send store and tracker, the exports through the real
  window - the proofs computed from the fixtures' token, the send store
  across simulated restarts, crashes and corrupt files, its
  `dropped_through` across restarts, out-of-order and capped drops, a
  forward jump of the phone's clock and a failed write, `next_id` read
  under the allocation lock by concurrent sends, an export waiting
  for acks while a ping is answered), the debug APK, lint (one finding:
  OldTargetApi - targetSdk 36 is the highest the Android Gradle Plugin 8.13
  supports), the APK's permissions (no network) and its merged manifest's
  rules, Gradle's dependencies by SHA-256;
- in emulators, Android 14 (required) and Android 8.0: install, `pm grant`
  of every permission, `am start-foreground-service --es token` from the
  shell, the connection through `adb forward` from uid 2000, the handshake
  (the companion's proof checked, auth), status, SIMs, contacts, threads,
  the refusals (too many recipients, bad numbers, empty text, `mms.send`,
  delete and mark read without the SMS role), on other sessions a request
  before hello, a version-1 hello, an unknown token, a wrong proof, a
  request before auth and a broken frame, an SMS to the emulator's own
  number asked for twice with one `client_ref` (one copy in the sent box,
  the second answer `duplicate: true`) with its `sms.sent` and `sms.status`
  by `send_id` and by `client_ref`, an incoming SMS (from the emulator's
  console) as `message.received`, the sent SMS in a thread,
  `messages.search`, `message.get`, a streamed `backup.export`, eight more
  tokens pushing the first out; afterwards the process alive, no crash, and
  neither the number, the text nor a token in the app's log.

Seen in the emulators and not failures: no delivery report (Android 8.0's
emulator sends none within 20 s), and Android 14's emulator does not loop an
SMS to its own number back to its inbox (the injected SMS covers
`message.received`).

Not verified yet: real phones and vendors' message stores (threads, MMS
parts), MMS at all, the default-SMS-app flow (restore, delete, mark read),
dual SIM, and Android 15+'s dataSync time limit.

## Licence

Apache-2.0 ([LICENSE](LICENSE)), as axross. The APK carries the licence text
(`assets/licenses/LICENSE`).
