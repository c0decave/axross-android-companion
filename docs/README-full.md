# axross-android-companion: the extended README

The short version: [README.md](../README.md). Each section below has the
essentials; the linked topic file has the details.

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
- [Topic files](#topic-files)
- [Licence](#licence)

## At a glance

| | |
|---|---|
| Version | 0.5.0, protocol 2, revision 5, plus the capabilities `auth.key` and `relay` |
| Tested | JVM unit tests; emulators Android 14 (required) and 8.0; not yet a real phone ([What is verified](#what-is-verified)) |
| Code | Java only, no library in the APK |
| Android | minSdk 26 (Android 8.0), targetSdk 36 |
| Application id | `io.github.c0decave.axross.companion` (CI's debug builds: `io.github.c0decave.axross.companion.debug`) |
| Socket | abstract `axross-companion`, reached with `adb forward` |
| Docs | [PROTOCOL.md](PROTOCOL.md) (JSON Schema and fixtures in [protocol/](../protocol/)), [SECURITY.md](SECURITY.md), [ARCHITECTURE.md](ARCHITECTURE.md) |

axross's Messages window and axross-android-buddy talk to it through
`adb forward`; nothing else can.

## What it does

- **Read**: contacts, the call log, SIMs, conversations (SMS and MMS, paged,
  searchable), MMS parts.
- **Send**: SMS to 1..10 recipients, on a chosen SIM; a one-day send store
  makes sure nothing is sent twice.
- **New messages** as events, also when another app is the default SMS app.
- **Backup**: a streamed export of everything; SMS restore after the user
  agreed on the phone.
- **Limits**: Android hides drafts, the outbox and RCS chats from a
  non-default SMS app (`messages.stats` counts them); no MMS sending yet.

Details: [FEATURES.md](FEATURES.md#what-it-does).

## Opt-in features

- **Eight switches**: `screen`, `control`, `clipboard`, `clipboard_read`,
  `share`, `notifications`, `chat_copy`, `keep_awake`.
- **Off by default**, each turned on only by the phone's user in the app.
- **Some need more**: Android's capture dialog, the accessibility service or
  notification access.

Details: [FEATURES.md](FEATURES.md#opt-in-features).

## Install and connect

- **The usual way**: axross or axross-android-buddy installs, grants, starts
  and connects it over ADB.
- **By hand**: `adb install -r`, `pm grant`, `am start-foreground-service
  ... --es token $TOKEN`, `adb forward tcp:38999 localabstract:axross-companion`.
- **Start refused?** A shell-only fallback activity, `ShellStartActivity`.
- **Updates come from the computer**: the companion never fetches anything.

Commands, the token, release assets: [INSTALL.md](INSTALL.md#install-and-connect).

## Permissions

- **Six runtime permissions** for SMS, contacts, phone state and the call log
  (plus POST_NOTIFICATIONS on Android 13+), grantable by `pm grant` when
  installed by `adb install`.
- **Vendors that refuse `pm grant`** (MIUI/HyperOS): the user taps "Grant
  permissions" in the app.
- **The default SMS app role** is never taken silently: always the user's tap;
  keep that time short (MMS arriving meanwhile are not received).

The table and the details: [INSTALL.md](INSTALL.md#permissions).

## Security and privacy

Full rules and where each is enforced: [SECURITY.md](SECURITY.md).

- **Network: loopback only**: no server, no listening network socket (the abstract local socket for ADB is not one). The one network permission is INTERNET, for the sealed adb relay: with the switch "adb relay" on (off by default; the screen says what it means, and a notification with Stop shows while a relay runs) the app makes one TCP connect to the phone's own 127.0.0.1 and carries the paired computer's adb traffic, through the secure channel between the computer and the app, to adbd. `scripts/ci/check_loopback_only.py` (the sources), `scripts/ci/check_app_dex.py` (the compiled classes), the manifest check and the built APK's permissions check that - against accidents, not as a proof; docs/SECURITY.md says what that does and does not protect. **adb's own network port stays plaintext and open while `adb tcpip` is on** (port 5555, until the phone reboots, on every interface): the app cannot close it, and the relay does not either. Wireless debugging's port is TLS; USB needs no port. The relay is not an installation channel: the first install is only as trusted as the cable or the phone it came through.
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
`app_process` as the shell, only when its user chooses the feature.

| Helper | What for | Details |
|---|---|---|
| `axross-adb-audio` | "Phone audio here": the phone's sound on the computer during the live view. No microphone, no calls, nothing kept | [ADB-AUDIO.md](ADB-AUDIO.md) |
| `axross-adb-mirror` | the buddy's **fast mode**: the screen as H.264 at up to 60 pictures a second, input through InputManager; also a camera view (Android 12+), one app on a display of its own (Android 10+), keyboard and gamepad as HID devices via `/dev/uhid` | [ADB-MIRROR.md](ADB-MIRROR.md) |
| `axross-adb-display` | turns the phone's own display off while mirrored, and on again, also when the computer or the cable goes | [ADB-DISPLAY.md](ADB-DISPLAY.md) |
| `axross-adb-clipboard` | the clipboard read, watched and set over ADB, no window on the phone | [ADB-CLIPBOARD.md](ADB-CLIPBOARD.md) |

- **Each one**: a release asset, built twice from clean in CI (the same
  bytes) and pinned by SHA-256 in the buddy; deletes its jar at its start,
  logs nothing personal and exits with its connection.
- **The fast mode bypasses the companion's switches** and Android's capture
  consent (it has the shell's rights), so the buddy starts it only after a
  notice. FLAG_SECURE windows stay black.
- **Inside the APK since 0.4.0**: with the companion installed, the buddy runs
  a helper from the installed APK after checking its digest and signing
  certificate, and pushes no jar; without it, the buddy pushes the jar. The
  app never runs them and declares nothing new for them
  ([HELPERS-IN-APK.md](HELPERS-IN-APK.md)).

## Build

- **Needs** JDK 17, Gradle 8.14.x (no wrapper in the repository) and the
  Android SDK (platform 36).
- **Tests**: `gradle -p android testDebugUnitTest`; **APK**: `gradle -p android
  assembleDebug`; **helpers**: `scripts/ci/build_helper.sh`.

All commands: [BUILDING.md](BUILDING.md#build).

## Signing

- **The APK signing key** is yours: made with `keytool`, kept in the GitHub
  environment **release** as four secrets, never in the repository.
- **`COMPANION_CERT_SHA256`** pins its certificate: a release signed by any
  other fails.

Commands and secrets: [RELEASING.md](RELEASING.md#signing).

## Releasing

- **A second key**, the companion release key (Ed25519), signs `SHA256SUMS`;
  it never goes to CI, only its public half is pinned.
- **Steps**: version and tag → CI builds a **draft** → sign it on your own
  machine (`scripts/sign_release.py release`) → pin the new hashes in the
  buddy and axross.
- **Anyone can check a release** with `scripts/sign_release.py verify`.

The steps in full: [RELEASING.md](RELEASING.md#releasing).

## CI and the supply chain

- **checks**: pinned actions and Gradle versions, protocol and manifest checks.
- **build**: unit tests, the APK and each helper's jar built twice and
  compared, INTERNET as the one network permission in the APK (loopback only), and no class but the relay's one connector referring to a socket (read from the compiled code).
- **smoke**: emulators, Android 14 must pass, Android 8.0 is reported.
- **Supply chain**: Gradle's dependencies verified by SHA-256; the APK holds
  only this repository's classes.

Jobs, the smoke test step by step: [BUILDING.md](BUILDING.md#ci).

## What is verified

- **Every push**: the shared fixtures, the send store under crashes and
  restarts, lint, the manifest, dependency checksums (JVM).
- **Emulators**: install, grants, handshake, reading, sending once, incoming
  SMS, export, a clean log.
- **Android 16's emulator**: the listening service held past Android 15+'s
  time limit for dataSync services (it is a specialUse service there).
- **Not yet**: real phones, MMS, the default-SMS-app flow, dual SIM.

The full list and the CI runs: [BUILDING.md](BUILDING.md#what-is-verified).

## Topic files

| File | What is in it |
|---|---|
| [FEATURES.md](FEATURES.md) | every feature, what Android hides, what is not done yet, the opt-in switches |
| [INSTALL.md](INSTALL.md) | install and connect step by step, release assets, permissions, the default SMS app |
| [BUILDING.md](BUILDING.md) | build commands, CI jobs, the smoke test, supply chain, what is verified |
| [RELEASING.md](RELEASING.md) | the two keys, signing secrets, the release steps, checking a release |
| [SECURITY.md](SECURITY.md) | every security rule and where it is enforced |
| [PROTOCOL.md](PROTOCOL.md) | the wire protocol, methods, events, errors |
| [ARCHITECTURE.md](ARCHITECTURE.md) | code layout, decisions, CI scripts, supply chain |
| [ADB-AUDIO.md](ADB-AUDIO.md), [ADB-MIRROR.md](ADB-MIRROR.md), [ADB-DISPLAY.md](ADB-DISPLAY.md), [HELPERS-IN-APK.md](HELPERS-IN-APK.md) | the ADB helpers |

## Licence

Apache-2.0 ([LICENSE](../LICENSE), the verbatim licence text), as axross;
the copyright line is in [NOTICE](../NOTICE). The APK carries both
(`assets/licenses/LICENSE`, `assets/licenses/NOTICE`).
