# Building, CI and what is verified

Overview: [README-full.md](README-full.md). Signing and releasing:
[RELEASING.md](RELEASING.md). Layout and decisions:
[ARCHITECTURE.md](ARCHITECTURE.md).

## Contents

- [Build](#build)
- [CI](#ci)
- [The smoke test](#the-smoke-test)
- [Supply chain](#supply-chain)
- [What is verified](#what-is-verified)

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

- **No Gradle wrapper jar or scripts** in the repository: `gradle wrapper
  --gradle-version 8.14.6` inside `android/` makes them (CI installs that
  Gradle itself). `android/gradle/wrapper/gradle-wrapper.properties` names
  the version and its SHA-256 for F-Droid's build server
  (`scripts/check_pins.py` checks it matches CI's).

## CI

`.github/workflows/ci.yml`, on every push:

| Job | What it checks |
|---|---|
| checks | `scripts/check_pins.py` (every action pinned by commit SHA, exact Gradle versions, no library in the app), `scripts/ci/check_protocol.py`, `scripts/ci/check_manifest.py` |
| build | `scripts/ci/build.sh`: JVM unit tests (app and helpers), debug APK, the release APK built twice and compared, each helper's jar built twice and compared, lint (reported), the APK's permissions (`aapt2 dump permissions`: no network permission but INTERNET, held to loopback by `check_loopback_only.py`) and merged manifest, the helpers' classes in the APK never called by the app |
| smoke | `scripts/smoke_test.sh` in emulators: Android 14 must pass, Android 8.0 is run and reported |

## The smoke test

It does what axross does, then checks:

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

## Supply chain

- **Gradle's own dependencies** (the Android Gradle Plugin's tree from
  Google's Maven repository, JUnit from Maven Central): verified by SHA-256
  (`android/gradle/verification-metadata.xml`;
  [ARCHITECTURE.md, "Supply chain"](ARCHITECTURE.md#supply-chain)).
- **The APK** contains only this repository's classes.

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

**In emulators** (Android 14 required, Android 8.0):

- install, `pm grant` of every permission, the start from the shell, the
  connection from uid 2000, the handshake, status, SIMs, contacts, threads;
- the refusals: too many recipients, bad numbers, empty text, `mms.send`,
  delete and mark read without the SMS role;
- an SMS sent once for two requests (`duplicate: true`) with `sms.sent` and
  `sms.status` by `send_id` and `client_ref`;
- an incoming SMS (from the emulator's console) as `message.received`;
- the sent SMS in a thread, `messages.search`, `message.get`, a streamed
  `backup.export`;
- no number, text or token in the log.

**Seen, not failures:**

- no delivery report on Android 8.0's emulator within 20 s;
- Android 14's emulator does not loop an SMS to its own number back to its
  inbox (the injected SMS covers `message.received`).

**Not verified yet:** real phones and vendors' message stores (threads, MMS
parts), MMS at all, the default-SMS-app flow (restore, delete, mark read),
dual SIM. (Android 15+'s time limit for dataSync services: the listening
service is none of them since the review of 2026-12-14, and CI's Android 16
emulator holds it past a shortened limit - `scripts/ci/fgs_limit_test.sh`.)
