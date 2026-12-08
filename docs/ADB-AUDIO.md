# axross-adb-audio: the phone audio's helper

`axross-adb-audio` is a small Java program that axross-android-buddy
starts on the phone over ADB with `app_process`, as the shell user (uid
2000) - the way scrcpy's server captures sound. It records what the
phone plays and sends it to the computer as raw PCM (48 kHz, stereo,
signed 16-bit little-endian: about 1.5 Mbit/s, nothing to decode), which
plays it during the live view ("Phone audio here"). It works without the
companion app and installs nothing.

It is **not** part of the companion app: it is built from `android/audio`
in this repository and released next to the APK as
`axross-adb-audio-<companion version>.jar`, a zip holding exactly one
entry, `classes.dex`.

## Security and privacy model

- **Shell rights, the user's choice on the computer.** Started by the
  shell, the helper can capture what the shell can: the phone's playback,
  with no consent dialog on the phone (ADB itself is the boundary: only a
  computer the phone's user allowed with "Allow USB debugging?" gets
  here). axross-android-buddy starts it **only** when its user ticks
  "Phone audio here" in the live view (off by default, never remembered
  as on), and stops it with the view.
- **Apps that refuse capture.** Android 13+ with `keep=1` (the phone plays
  on): Android leaves out the sound of apps that opted out
  (`android:allowAudioPlaybackCapture="false"`, `ALLOW_CAPTURE_BY_NONE`
  or `_SYSTEM`) - a loopback-render mix is held to the public playback
  capture's rules. With `keep=0` (the phone quiet) and on Android 11/12
  (the remote submix), Android routes **all** of the phone's sound to the
  computer, those apps' too; the buddy says so where the choice is made.
- **No calls, no microphone.** Voice communication (calls, VoIP) is not
  among the usages taken; there is no microphone source at all.
- **One client, the shell's.** It listens on an abstract local socket
  whose name has 16 random hex characters (`axross-audio-<16 hex>`, new
  for each start) and accepts one client. A peer whose uid
  (`LocalSocket.getPeerCredentials()`) is not 0 (root) or 2000 (the
  shell: adbd's forward runs as shell) is closed at once and the helper
  waits on; with no accepted client within 15 s it exits. When the
  client's connection ends it stops the capture and exits: nothing keeps
  running on the phone.
- **Nothing stays on the phone, nothing is kept.** buddy pushes the jar
  under a random name and passes it as `cleanup=`; the helper deletes that
  file right at its start (only that exact form of path:
  `/data/local/tmp/axross-adb-audio-<16 hex>.jar`). The sound is never
  written anywhere; at most about 250 ms of it waits in memory.
- **Nothing logged.** Nothing about the sound goes to logcat or anywhere
  else. stdout carries exactly one line (`READY` or `ERROR ...`); stderr
  only short, content-free failure lines (`axross-adb-audio: <what>
  (<exception class>)` - never an exception's message). adbd's `exec:`
  gives stderr in the same stream as stdout, so such lines may come
  before the `READY`/`ERROR` line: the computer passes them over.
- **The jar buddy runs is the released one.** The jar is built twice from
  clean in CI and must come out the same bytes (`scripts/ci/build_audio.sh`:
  the dex from the release APK, written as a stored zip entry with a fixed
  date and permissions); its SHA-256 is in the release's `SHA256SUMS`
  (with GitHub's provenance attestation). axross-android-buddy pins that
  SHA-256 in its own source and checks the jar against it **before every
  push** to a phone, and again on the phone (`sha256sum`) before it runs.

## Start

buddy pushes the jar to `/data/local/tmp/axross-adb-audio-<16 hex>.jar`
(mode 0644), checks it with `sha256sum`, on Android 11 with the submix
brings the shell's own activity to the front (`am start -W -n
com.android.shell/.HeapDumpActivity`: Android 11 lets only the app in
front record; undone with `am force-stop com.android.shell` as soon as
the capture runs), then runs over ADB (`exec:`):

```
CLASSPATH=/data/local/tmp/axross-adb-audio-<hex>.jar app_process / io.github.c0decave.axross.audio.Main \
    version=<v> socket=<name> [source=playback|submix] [keep=1|0] [cleanup=<the jar's path>]
```

Since 0.4.0 the buddy may instead run the helper from the installed
companion APK, which carries the same classes: `CLASSPATH=<the APK>`,
the APK's SHA-256 checked again in the same command, no `cleanup=`
([HELPERS-IN-APK.md](HELPERS-IN-APK.md)).

- `version` must equal the helper's own version (`Main.VERSION`, the
  companion's version), else it prints `ERROR version <its version>` and
  exits 2. The version is checked before any other argument.
- `socket`: `axross-audio-` followed by 16 lowercase hex characters, else
  `ERROR args socket`.
- `source`: `playback` (the default; Android 13+) or `submix` (Android
  11+). `keep`: `1` (the default: the phone plays on) or `0`; `submix`
  takes only `keep=0` (given or not: the submix always takes the sound
  away from the phone; `keep=1` with it is `ERROR args keep`).
- Out of range, given twice, without `=`, or an unknown key: `ERROR args
  <key>` and exit 2 (an argument whose key is not 1..16 of `a-z` and `_`
  is not echoed: `ERROR args ?`).
- `cleanup`: if it is exactly
  `/data/local/tmp/axross-adb-audio-[0-9a-f]{16}\.jar`, that file is
  deleted at the start (even when the other arguments are refused);
  anything else: `ERROR args cleanup`.
- Then the Android version: before Android 11 `ERROR android <API
  level>`, `playback` before Android 13 `ERROR source`; exit 3.

It then listens on the abstract socket `socket` and prints exactly one
line `READY <name>` to stdout (flushed). It accepts one client as above;
no client within 15 s: `ERROR timeout`, exit 1. Other failures before a
client: `ERROR socket`, exit 1. When the client's connection ends (end of
stream, error, or a BYE message) the helper stops and exits 0; after a
failure it sends BYE with the reason and exits 1.

## Wire (all integers big-endian)

Helper → computer, packets: `u8 type | u8 flags | u32 length | u64 pts_us
| payload[length]` (a 14-byte header, as the fast mode's helper):

| type | name | payload |
|---|---|---|
| 0x01 | HELLO | `"AXAU"`, u16 protocol (1), u16 caps (bit0 playback capture - Android 13+, bit1 submix - Android 11+, bit2 clock (PING)), then the helper version as UTF-8 (the rest) |
| 0x02 | FORMAT | u32 sample rate (48000), u8 channels (2), u8 encoding (1: PCM s16le), u8 source (1 playback, 2 submix), u8 keep (1: the phone plays on) |
| 0x03 | PCM | interleaved samples, whole frames, at most 64 KiB (1024 frames: 4096 bytes); flags bit0 GAP: packets were dropped before this one; pts_us: the phone's clock (`elapsedRealtimeNanos / 1000`) when the block was read |
| 0x04 | PONG | u64 the PING's value, u64 helper now (us, the same clock) |
| 0x05 | STATS | u32 PCM packets sent, u32 PCM packets dropped (every 2 s) |
| 0x06 | BYE | UTF-8 reason: `capture` (Android refused to start it), `read` (the capture failed), `protocol` (a bad control message) |

HELLO is the first packet. FORMAT comes once the capture runs, before the
first PCM; when the capture cannot start, BYE `capture` comes instead.
pts_us is 0 for every type but PCM. Flags bits other than bit0 of PCM are
0. The writer keeps at most 12 PCM packets (about 250 ms) waiting; a
packet that does not fit pushes the oldest out (counted in STATS) and the
next one sent carries GAP. Control-side packets (PONG, STATS, BYE) always
go, ahead of the sound.

Computer → helper, control messages: `u8 type | u16 length |
payload[length]`:

| type | name | payload |
|---|---|---|
| 0x01 | PING | u64 any value: answered with PONG |
| 0x02 | BYE | empty: the helper stops and exits |

A message with a bad length or an unknown type: the helper sends BYE
`protocol` and exits.

## Capture

48 kHz, stereo (`CHANNEL_IN_STEREO`), `ENCODING_PCM_16BIT`; reads of 1024
frames (the framework's block, 21.3 ms).

- `playback` (Android 13+): an `AudioMixingRule` (MIX_ROLE_PLAYERS)
  matching the usages MEDIA, GAME, UNKNOWN, ASSISTANT, ASSISTANCE_*,
  ALARM and NOTIFICATION* - never VOICE_COMMUNICATION
  (`voiceCommunicationCaptureAllowed` stays false); an `AudioMix` with that
  format and the route flags LOOP_BACK_RENDER (`keep=1`) or LOOP_BACK
  (`keep=0`); an `AudioPolicy` on a context naming the shell's package
  and uid; `AudioManager.registerAudioPolicyStatic`, then
  `createAudioRecordSink`. All hidden APIs, by reflection (scrcpy's
  "playback" source). At the end `unregisterAudioPolicyStatic`; a helper
  that dies is unregistered by Android (the policy's binder).
- `submix` (Android 11, 12): `AudioRecord.Builder` with
  `REMOTE_SUBMIX`, on Android 12 with that context; on Android 11 the
  start is tried up to 5 times, 100 ms apart (the shell's activity coming
  to the front). The phone is quiet while it runs.
- Before anything: `Looper.prepareMainLooper()`, a current ActivityThread
  with the shell's package as its bound application, an Application on the
  shell context and, on Android 12+, a ConfigurationController (each step
  best effort, in its own try/catch). The main thread runs the main looper.

## Byte vectors (both sides test these)

`android/audio/src/test/.../WireTest.java` and axross-android-buddy's
`src/audio/helper.rs` check each:

- HELLO, caps 0x0007, version "0.3.0":
  `01 00 0000000d 0000000000000000 41584155 0001 0007 302e332e30`
- FORMAT 48000 Hz, 2 channels, s16le, playback, keep:
  `02 00 00000008 0000000000000000 0000bb80 02 01 01 01`
- PCM, GAP, pts 0x0102030405, samples 0x0001 0x7fff:
  `03 01 00000004 0000000102030405 0100ff7f`
- PONG echo 7, now 0x10:
  `04 00 00000010 0000000000000000 0000000000000007 0000000000000010`
- STATS 100 sent, 2 dropped: `05 00 00000008 0000000000000000 00000064 00000002`
- BYE "capture": `06 00 00000007 0000000000000000 63617074757265`
- PING 0x2a: `01 0008 000000000000002a`
- BYE: `02 0000`

## Build

```sh
gradle -p android :audio:testDebugUnitTest   # the arguments, the wire, the queue
bash scripts/ci/build_audio.sh build/audio    # twice from clean, compared; prints the SHA-256
```

The module is a `com.android.application` only to get a `classes.dex` out
of AGP: no resources, no activity, no permission, no library, minify off;
its release APK stays unsigned and is never installed. The jar's version
is the companion's (`companion.version`); `Main.VERSION` must say the same
(the build and a unit test check it).

## What needs a real phone

The JVM tests cover the arguments, the wire and the queue. Whether the
hidden audio policy API answers on a given Android version and vendor
build, whether Android 11's foreground trick works on that phone (it
must be unlocked), and the sound itself are only known on the phone;
each failure ends cleanly (BYE `capture`, an `ERROR` line) rather than
crashing.
