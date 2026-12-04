# axross-adb-mirror: the ADB fast mode's helper

`axross-adb-mirror` is a small Java program that axross-android-buddy
starts on the phone over ADB with `app_process`, as the shell user (uid
2000) - the way scrcpy's server is started. It captures the display,
encodes it as H.264 with MediaCodec and injects touches, keys, text and
scroll through Android's hidden InputManager. It is faster than the
companion's screen stream (no MediaProjection consent per stream, no
accessibility gestures) and it works without the companion app.

It is **not** part of the companion app and installs nothing: it is
built from `android/mirror` in this repository and released next to the
APK as `axross-adb-mirror-<companion version>.jar`, a zip holding exactly
one entry, `classes.dex`.

## Security model

- **Shell rights, the companion's switches bypassed.** Started by the
  shell, the helper can do what the shell can: read the screen and inject
  input, with no switch in the companion app, no MediaProjection dialog
  and no accessibility service involved. ADB itself is the boundary (only
  a computer the phone's user allowed with "Allow USB debugging?" gets
  here, and such a computer can do the same with `screencap` and `input`).
  So axross-android-buddy uses the helper **only on its user's explicit
  choice on the computer**, with a notice saying that this mode bypasses
  the companion's switches, and never starts it on its own.
- **One client, the shell's.** It listens on an abstract local socket
  whose name has 16 random hex characters (`axross-mirror-<16 hex>`, new
  for each start) and accepts one client. A peer whose uid
  (`LocalSocket.getPeerCredentials()`) is not 0 (root) or 2000 (the
  shell: adbd's forward runs as shell) is closed at once and the helper
  waits on; with no accepted client within 15 s it exits. When the
  client's connection ends it stops everything and exits: nothing keeps
  running on the phone.
- **Nothing stays on the phone.** buddy pushes the jar under a random
  name and passes it as `cleanup=`; the helper deletes that file right
  at its start (the classes are loaded by then). Only that exact form of
  path (`/data/local/tmp/axross-adb-mirror-<16 hex>.jar`) is deleted.
- **Nothing logged.** Nothing about the screen or the input goes to
  logcat or anywhere else. stdout carries exactly one line (`READY` or
  `ERROR ...`); stderr only short, content-free failure lines
  (`axross-adb-mirror: <what failed> (<exception class>)` - never an
  exception's message).
- **Protected screens stay protected.** The virtual display is made
  without the secure flag (`createVirtualDisplay` of an ordinary display,
  or `SurfaceControl.createDisplay(name, secure=false)`), and the shell
  holds no CAPTURE_SECURE_VIDEO_OUTPUT: windows with FLAG_SECURE (banking
  apps, Telegram's protected chats, ...) are black in the picture, as in
  the companion's own stream. Nothing tries to get around that.
- **The jar buddy runs is the released one.** The jar is built twice from
  clean in CI and must come out the same bytes (`scripts/ci/build_mirror.sh`:
  the dex from the release APK, written as a stored zip entry with a fixed
  date and permissions); its SHA-256 is in the release's `SHA256SUMS`
  (with GitHub's provenance attestation). axross-android-buddy pins that
  SHA-256 in its own source and checks the jar against it **before every
  push** to a phone, and once more on the phone (`sha256sum`) before it
  runs it: a jar with any other checksum is never pushed or started.

## Start

buddy pushes the jar to `/data/local/tmp/axross-adb-mirror-<16 hex>.jar`
(mode 0644), runs over ADB (`exec:`):

```
CLASSPATH=/data/local/tmp/axross-adb-mirror-<hex>.jar app_process / io.github.c0decave.axross.mirror.Main \
    version=<v> socket=<name> [max_size=1280] [bit_rate=8000000] [max_fps=60] [video=1] [control=1] [cleanup=<the jar's path>]
```

- `version` must equal the helper's own version (`Main.VERSION`, the
  companion's version), else it prints `ERROR version <its version>` and
  exits 2. The version is checked before any other argument.
- `socket`: `axross-mirror-` followed by 16 lowercase hex characters, else
  `ERROR args socket`.
- `max_size` 0 or 320..4096 (0: the display's own size), `bit_rate`
  250000..32000000, `max_fps` 1..60, `video` and `control` 0 or 1; numbers
  in plain decimal (no sign, no leading zero). Out of range, given twice,
  without `=`, or an unknown key: `ERROR args <key>` and exit 2 (an
  argument whose key is not 1..16 of `a-z` and `_` is not echoed:
  `ERROR args ?`).
- `cleanup`: if it is exactly
  `/data/local/tmp/axross-adb-mirror-[0-9a-f]{16}\.jar`, that file is
  deleted at the start (even when the other arguments are refused);
  anything else: `ERROR args cleanup`.

It then listens on the abstract socket `socket` and prints exactly one
line `READY <name>` to stdout (flushed); buddy connects to it through
adbd (`localabstract:<name>`, the shell's uid). It accepts one client as above;
no client within 15 s: `ERROR timeout`, exit 1. Other failures before a
client: `ERROR socket`, exit 1. When the client's connection ends (end of
stream, error, or a BYE message) the helper stops and exits 0; after a
failure it sends BYE with the reason and exits 1.

**stderr comes first, sometimes.** adbd's `exec:` service gives the
client stdout and stderr in **one** stream. The helper's stderr lines
(the cleanup, the main Looper, the ActivityThread - each best effort)
can come before `READY`, so a client reads lines until one starts with
`READY ` or `ERROR` and passes over the others (buddy: at most 32 lines,
4 KiB, then it gives up). Only a line `READY <the name it passed>` means
started; an `ERROR ...` line is the reason it did not.

## Wire (all integers big-endian)

Helper → computer, packets: `u8 type | u8 flags | u32 length | u64 pts_us
| payload[length]` (a 14-byte header; length ≤ 16 MiB):

| type | name | payload |
|---|---|---|
| 0x01 | HELLO | `"AXMR"`, u16 protocol (1), u16 caps (bit0 video/H.264, bit1 touch, bit2 keys, bit3 text, bit4 scroll, bit5 adapt (BITRATE/MAXSIZE), bit6 clock (PING)), then the helper version as UTF-8 (the rest) |
| 0x02 | FORMAT | u32 stream width, u32 stream height, u32 display width, u32 display height, u16 rotation (degrees 0/90/180/270) |
| 0x03 | CONFIG | H.264 SPS+PPS, Annex B (flags bit0 = 1) |
| 0x04 | FRAME | one H.264 access unit, Annex B; flags bit0 KEY; pts_us = MediaCodec presentationTimeUs |
| 0x05 | PONG | u64 the PING's value, u64 helper now (System.nanoTime()/1000) |
| 0x06 | STATS | u32 sent, u32 dropped, u32 kbps (every 2 s while video runs) |
| 0x07 | BYE | UTF-8 reason (the helper ends: "encoder", "display", "protocol", ...) |
| 0x08 | ERROR | u8 the control type that failed, then UTF-8 text (a control message could not be done; the session goes on) |

pts_us is 0 for every type but FRAME and CONFIG. HELLO is the first
packet; FORMAT comes before the first CONFIG and again after every
size/rotation change (then CONFIG and a key FRAME follow). Flags bits other
than bit0 are 0. The caps say what works: video only with `video=1`;
touch, keys, text and scroll only with `control=1` and when the
InputManager could be reached; clock always. STATS' `sent` and `dropped`
count FRAMEs since the start; `kbps` is the last two seconds' FRAME bytes.
ERRORs are sent at most once a second per control type; TEXT's skipped
characters are one ERROR for the message (`"<n> characters skipped"`).

Computer → helper, control messages: `u8 type | u16 length |
payload[length]` (length ≤ 65535):

| type | name | payload |
|---|---|---|
| 0x01 | TOUCH | u8 action (0 down, 1 up, 2 move, 3 cancel), u8 pointer id (0..9), u16 x, u16 y, u16 pressure. x,y: fractions of the display in its current rotation, times 65535; pressure: 0..65535 (65535 = 1.0) |
| 0x02 | KEY | u8 action (0 down, 1 up), u32 keycode (0..65535), u32 repeat (0..2^31-1), u32 metastate |
| 0x03 | TEXT | UTF-8 text (≤ 4096 bytes, valid UTF-8), typed with KeyCharacterMap.VIRTUAL_KEYBOARD's events per character; characters that have none are skipped and reported with one ERROR |
| 0x04 | SCROLL | u16 x, u16 y (as TOUCH), i16 h, i16 v (scroll amount * 128) |
| 0x05 | KEYFRAME | empty: ask the encoder for a sync frame |
| 0x06 | BITRATE | u32 bits per second (250000..32000000), applied live |
| 0x07 | MAXSIZE | u16 (0 or 320..4096): the encoder restarts at the new size |
| 0x08 | PING | u64 any value: answered with PONG |
| 0x09 | BYE | empty: the helper stops and exits |

A message with a bad length or value, or an unknown type: the helper
sends BYE "protocol" and exits (the computer side never sends one). A
message the helper cannot do now (input with `control=0` or without an
InputManager, KEYFRAME/BITRATE/MAXSIZE with `video=0`, an event Android
refused) is answered with ERROR and the session goes on. A `move` or `up`
of a pointer that is not down, and a `cancel` with none down, do nothing.

Touch: MotionEvents with SOURCE_TOUCHSCREEN, multi-pointer (ACTION_DOWN
for the first pointer, ACTION_POINTER_DOWN/UP for others, ACTION_UP for
the last, ACTION_MOVE with all current pointers, ACTION_CANCEL; a second
`down` of a pointer that is down is a move), injected through the hidden
InputManager (InputManagerGlobal on Android 14+) `injectInputEvent(event,
0 /* async */)`; display 0. Coordinates mapped with x_px = x *
(display_w - 1) / 65535 in the current rotation (and y alike). Keys:
KeyEvent with SOURCE_KEYBOARD (device VIRTUAL_KEYBOARD). Scroll:
ACTION_SCROLL with AXIS_HSCROLL/AXIS_VSCROLL = value / 128, SOURCE_MOUSE.

## Capture and encoding

- Display info through the hidden DisplayManagerGlobal
  (`getDisplayInfo(0)`: logicalWidth, logicalHeight, rotation, layerStack)
  by reflection.
- The virtual display: first the hidden static
  `android.hardware.display.DisplayManager.createVirtualDisplay(String
  name, int w, int h, int displayIdToMirror, Surface surface)` (Android
  12+); failing that `SurfaceControl.createDisplay(name, secure=false)`
  with a transaction (`openTransaction`, `setDisplaySurface`,
  `setDisplayProjection(display, 0, Rect(0,0,logicalW,logicalH),
  Rect(0,0,w,h))`, `setDisplayLayerStack`, `closeTransaction`). Both by
  reflection, each failure falls through; neither works: BYE "display".
- Before anything: `Looper.prepareMainLooper()` and a current
  ActivityThread (best effort, each in its own try/catch); the main thread
  then runs the main looper.
- Size: the longer side capped at max_size (the shorter side scaled
  alike, rounded down), both sides rounded down to a multiple of 8, at
  least 2. 1080x2400 at 1280: 576x1280.
- The encoder: MediaCodec `video/avc`, surface input, low-latency keys
  (KEY_PRIORITY 0, KEY_LATENCY 1, KEY_LOW_LATENCY where supported,
  KEY_MAX_B_FRAMES 0),
  VBR, `KEY_REPEAT_PREVIOUS_FRAME_AFTER` 100 ms, `KEY_I_FRAME_INTERVAL`
  10 s, intra refresh over `max_fps` frames where supported,
  `KEY_MAX_FPS_TO_ENCODER` (Android 10+). A configure that fails with the
  optional keys is tried once more without them.
- Rotation: the display info is polled every 250 ms; a change restarts the
  encoder and the virtual display at the new size (FORMAT, CONFIG, key).
- The writer: a bounded queue (at most 4 FRAMEs or 4 MiB waiting); a FRAME
  that does not fit is dropped, a sync frame asked for, and every delta
  dropped until a key frame went (CONFIG again before it). FRAMEs older
  than 200 ms when the writer takes them are dropped the same way.
  Control-side packets (PONG, ERROR, BYE, STATS) always go, ahead of the
  frames; HELLO, FORMAT and CONFIG always go, in order with them.

## Byte vectors (both sides test these)

`android/mirror/src/test/.../WireTest.java` checks each:

- FRAME, key, pts 0x0102030405, payload 09 08 07:
  `04 01 00000003 0000000102030405 090807`
- HELLO, caps 0x007f, version "0.3.0":
  `01 00 0000000d 0000000000000000 41584d52 0001 007f 302e332e30`
- FORMAT 576x1280, display 1080x2400, rotation 90:
  `02 00 00000012 0000000000000000 00000240 00000500 00000438 00000960 005a`
- PONG echo 7, now 0x10:
  `05 00 00000010 0000000000000000 0000000000000007 0000000000000010`
- TOUCH down pointer 0 at x 0x8000 y 0x4000 pressure 0xffff:
  `01 0008 00 00 8000 4000 ffff`
- KEY down keycode 4 repeat 0 meta 0: `02 000d 00 00000004 00000000 00000000`
- TEXT "hi": `03 0002 6869`
- SCROLL at 0x8000,0x8000 v -128: `04 0008 8000 8000 0000 ff80`
- KEYFRAME: `05 0000`
- BITRATE 4000000: `06 0004 003d0900`
- MAXSIZE 720: `07 0002 02d0`
- PING 0x2a: `08 0008 000000000000002a`
- BYE: `09 0000`

## Build

```sh
gradle -p android :mirror:testDebugUnitTest   # the wire, the arguments, the queue, the pointers
bash scripts/ci/build_mirror.sh build/mirror  # twice from clean, compared; prints the SHA-256
```

The module is a `com.android.application` only to get a `classes.dex` out
of AGP: no resources, no activity, no permission, no library, minify off;
its release APK stays unsigned and is never installed. The jar's version
is the companion's (`companion.version`); `Main.VERSION` must say the same
(`build_mirror.sh` and a unit test check it). `scripts/ci/helper_jar.py`
turns the dex into the jar; axross-adb-audio's jar is made the same way.

## What needs a real phone

The JVM tests cover the wire, the arguments, the queue and the pointer
table. Whether the hidden APIs answer on a given Android version and
vendor build (the virtual display's two ways, InputManagerGlobal or
InputManager, the encoder's optional keys, that protected windows are
black) is only known on the phone;
each of them fails cleanly (BYE, ERROR or a capability left out of HELLO)
rather than crashing.
