# axross-adb-mirror: the ADB fast mode's helper

`axross-adb-mirror` is a small Java program that axross-android-buddy
starts on the phone over ADB with `app_process`, as the shell user (uid
2000) - the way scrcpy's server is started. It captures the display,
encodes it as H.264 with MediaCodec and injects touches, keys, text and
scroll through Android's hidden InputManager. Since 0.3.0 the picture can
also come from **a camera** (Android 12+, as scrcpy's
`--video-source=camera`) or from **a display of its own with one app on
it** (Android 10+, as scrcpy's `--new-display --start-app`), and it can
make **HID devices** - a keyboard, a gamepad - through the kernel's UHID
(as scrcpy's `--keyboard=uhid` / `--gamepad=uhid`). It is faster than the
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
- **A camera only when asked, and Android says so.** `source=camera`
  opens a camera through Camera2 under the shell's identity
  (`com.android.shell`): Android's own privacy indicator (the green dot,
  and the camera's entry in its privacy dashboard) shows while it is open,
  and the phone's "Camera access" switch (sensor privacy) still applies -
  with it off the camera is refused or its picture stays black. The
  camera is closed when the session ends, by the computer or because the
  connection went.
- **An app's display goes with the session.** `source=app` makes a
  virtual display only the session shows (OWN_CONTENT_ONLY, never
  SECURE) and starts the named app there with the shell's `am start`;
  the display is released at the session's end and the app's task on it
  removed with it (DESTROY_CONTENT_ON_REMOVAL).
- **HID devices exist only while the session runs.** The computer names
  only the kind (keyboard, gamepad); the report descriptors are the
  helper's own. Each device is one open file descriptor of `/dev/uhid`:
  closing it - at HID_CLOSE, at the session's end, or when the process
  dies - removes the device. Reports are written as they come and never
  logged. A HID keyboard types with the phone's own keyboard layout
  setting for it, like a real USB keyboard.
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
    version=<v> socket=<name> [max_size=1280] [bit_rate=8000000] [max_fps=60] [video=1] [control=1] [cleanup=<the jar's path>] \
    [source=display|camera|app] [camera_id=<id> | camera_facing=front|back|external] [camera_size=<w>x<h>] \
    [start_app=<package>] [display_size=<w>x<h>] [display_dpi=<dpi>]
```

Since 0.4.0 the buddy may instead run the helper from the installed
companion APK, which carries the same classes: `CLASSPATH=<the APK>`,
the APK's SHA-256 checked again in the same command, no `cleanup=`
([HELPERS-IN-APK.md](HELPERS-IN-APK.md)).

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

- `source`: `display` (the default: the main display), `camera` or
  `app`; a camera and an app need `video=1` (else `ERROR args source`).
- `camera_id` (`[0-9A-Za-z_]{1,32}`), `camera_facing` (`front`, `back`,
  `external`; not together with `camera_id`) and `camera_size`
  (`<w>x<h>`, each 16..8192 and a multiple of 8) only with
  `source=camera`. Without them: the first camera, its largest size
  whose longer side is at most `max_size`.
- `start_app` (an Android package name, at least two dot-separated parts
  of `[A-Za-z][A-Za-z0-9_]*`, at most 200 characters) is required with
  `source=app` and refused otherwise; `display_size` (`<w>x<h>`, each
  200..4096) and `display_dpi` (72..1000) only with `source=app`. Without
  them: the main display's size, and its density scaled to the size.
- A key of another source: `ERROR args <key>`.
- A camera needs Android 12 (API 31), an app's display Android 10 (API
  29): older, the helper prints `ERROR android <the API level needed>`
  and exits 2, before it makes anything.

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
| 0x01 | HELLO | `"AXMR"`, u16 protocol (1), u16 caps (bit0 video/H.264, bit1 touch, bit2 keys, bit3 text, bit4 scroll, bit5 adapt (BITRATE/MAXSIZE), bit6 clock (PING), bit7 camera (the source is a camera: CAMERAS, CAMERA), bit8 display (the source is a display of its own: input goes there), bit9 uhid (HID_OPEN works), bit10 deadline (DEADLINE; always since 0.3.1)), then the helper version as UTF-8 (the rest) |
| 0x02 | FORMAT | u32 stream width, u32 stream height, u32 display width, u32 display height, u16 rotation (degrees 0/90/180/270) |
| 0x03 | CONFIG | H.264 SPS+PPS, Annex B (flags bit0 = 1) |
| 0x04 | FRAME | one H.264 access unit, Annex B; flags bit0 KEY; pts_us = MediaCodec presentationTimeUs |
| 0x05 | PONG | u64 the PING's value, u64 helper now (System.nanoTime()/1000) |
| 0x06 | STATS | u32 sent, u32 dropped, u32 kbps (every 2 s while video runs) |
| 0x07 | BYE | UTF-8 reason (the helper ends: "encoder", "display", "protocol", ...) |
| 0x08 | ERROR | u8 the control type that failed, then UTF-8 text (a control message could not be done; the session goes on) |
| 0x09 | CAMERAS | u8 count (≤ 16), then per camera: u8 id length, the id (ASCII), u8 facing (0 front, 1 back, 2 external), u16 sensor orientation (degrees), u16 highest frame rate, u8 size count (≤ 32), that many u16 width, u16 height (only sizes whose sides are multiples of 8, largest first) |
| 0x0A | SOURCE | u8 kind (0 the main display, 1 a camera, 2 an app's display), u32 the display shown (0 the main one; the new display's id; 0 for a camera), then UTF-8 its name (the camera's id, the app's package; empty for the main display) |
| 0x0B | HID | u16 a HID device's id, u8 event (1 opened, 0 closed - after HID_CLOSE, or by the helper when the device went) |

pts_us is 0 for every type but FRAME and CONFIG. HELLO is the first
packet; with `source=camera` CAMERAS comes right after it. SOURCE comes
before the first FORMAT and again whenever the source changes (another
camera). FORMAT comes before the first CONFIG and again after every
size/rotation change (then CONFIG and a key FRAME follow). Flags bits other
than bit0 are 0. The caps say what works: video only with `video=1`;
touch, keys, text and scroll only with `control=1` and when the
InputManager could be reached; clock and deadline always. STATS' `sent` and `dropped`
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
| 0x0A | CAMERA | u8 id length (1..32), the camera's id (as CAMERAS names it), u16 width, u16 height (both 0: the helper picks by max_size; else each 16..8192 and a multiple of 8): `source=camera` only; the encoder restarts (SOURCE, FORMAT, CONFIG, key) |
| 0x0B | HID_OPEN | u16 id (1..15), u8 kind (1 keyboard, 2 gamepad): a HID device is made; answered with HID (opened) or ERROR |
| 0x0C | HID_INPUT | u16 id, then the input report (1..64 bytes; the kind's size: keyboard 8, gamepad 15) |
| 0x0D | HID_CLOSE | u16 id: the device is removed; answered with HID (closed) |
| 0x0E | DEADLINE | u64 microseconds of the helper's clock (System.nanoTime()/1000, PONG's): the deadline of the input messages that follow, until the next DEADLINE (since 0.3.1; see "Late input") |

A message with a bad length or value, or an unknown type: the helper
sends BYE "protocol" and exits (the computer side never sends one). A
message the helper cannot do now (input with `control=0` or without an
InputManager, KEYFRAME/BITRATE/MAXSIZE with `video=0`, an event Android
refused) is answered with ERROR and the session goes on. A `move` or `up`
of a pointer that is not down, and a `cancel` with none down, do nothing.

Late input (DEADLINE, since 0.3.1, cap bit10): input made before a
silent drop must not be done when the link comes back, onto whatever
the phone shows then. A DEADLINE (exactly 8 bytes, else BYE "protocol")
sets the deadline of the messages that follow it until the next one;
before the first there is none, so a computer that sends no DEADLINE
sees no change. When the helper handles an input message and its clock
(System.nanoTime()/1000, compared as unsigned 64-bit) is past the
current deadline, the message is late:

- TOUCH down or move, KEY down, TEXT, SCROLL: dropped, not injected (no
  ERROR);
- TOUCH up or cancel, KEY up: done all the same (they only release);
- HID_INPUT: the device's neutral report goes instead (keyboard: 8 zero
  bytes; gamepad: `0080 0080 0080 0080 0000 0000 0000 00` - both sticks
  centred, triggers, buttons and hat 0), so nothing stays pressed and
  nothing late is done;
- every other message (PING, BITRATE, MAXSIZE, KEYFRAME, CAMERA,
  HID_OPEN, HID_CLOSE, BYE, DEADLINE) is never affected.

No packet changes: late messages are counted, and the count (only the
number) is written to stderr at the session's end. The computer stamps
its input with now (in the helper's clock, from PING/PONG) plus how long
input may wait.

Touch: MotionEvents with SOURCE_TOUCHSCREEN, multi-pointer (ACTION_DOWN
for the first pointer, ACTION_POINTER_DOWN/UP for others, ACTION_UP for
the last, ACTION_MOVE with all current pointers, ACTION_CANCEL; a second
`down` of a pointer that is down is a move), injected through the hidden
InputManager (InputManagerGlobal on Android 14+) `injectInputEvent(event,
0 /* async */)`; display 0. Coordinates mapped with x_px = x *
(display_w - 1) / 65535 in the current rotation (and y alike). Keys:
KeyEvent with SOURCE_KEYBOARD (device VIRTUAL_KEYBOARD). Scroll:
ACTION_SCROLL with AXIS_HSCROLL/AXIS_VSCROLL = value / 128, SOURCE_MOUSE.

Input with `source=app` goes to the session's own display: every event
gets that display's id (the hidden `InputEvent.setDisplayId`, Android
10+), TOUCH and SCROLL coordinates are fractions of that display; before
the display exists input is answered with ERROR "no display yet". A
camera takes no input (no touch, keys, text or scroll caps). MAXSIZE
only for the main display (`ERROR "fixed size"` otherwise).

## Camera (`source=camera`, Android 12+)

- A CameraManager made on a context naming the shell's package and uid
  (`FakeContext`, the way scrcpy does it; ActivityThread's application
  and its context filled in first), its cameras listed with
  LENS_FACING, SENSOR_ORIENTATION, CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
  and SCALER_STREAM_CONFIGURATION_MAP's sizes for MediaCodec - the
  sizes whose sides are multiples of 8 (the encoder takes the camera's
  picture as it is, no scaling). No camera: BYE "camera".
- The camera chosen: `camera_id`, else the first of `camera_facing`, else
  the first camera; the size: `camera_size`, else the largest whose longer
  side is at most `max_size`, else the smallest. CAMERA chooses again.
- A regular capture session (SessionConfiguration) whose one output is
  the encoder's input surface; TEMPLATE_RECORD, the AE target frame rate
  range with the highest upper end not above `max_fps` (and of those the
  highest lower end). The picture is the sensor's, unturned: CAMERAS
  gives its orientation, the computer turns it.
- The camera disconnected (another app took it, the phone's camera
  switch) or failing: BYE "camera disconnected", "camera in use",
  "camera disabled" or "camera error". The camera is closed at the
  session's end: Android's camera indicator goes with it.

## An app on a display of its own (`source=app`, Android 10+)

- The display: `DisplayManager.createVirtualDisplay(name, w, h, dpi,
  surface, flags)` on the shell's context, at the stream's size (the
  asked size - or the main display's - capped by `max_size`, multiples of
  8) and the density scaled alike. Its flags, per Android version
  (`DisplayFlags`):
  - 10+: PUBLIC, PRESENTATION, OWN_CONTENT_ONLY, SUPPORTS_TOUCH,
    DESTROY_CONTENT_ON_REMOVAL;
  - 13+: also TRUSTED, OWN_DISPLAY_GROUP, ALWAYS_UNLOCKED,
    TOUCH_FEEDBACK_DISABLED;
  - 14+: also OWN_FOCUS, DEVICE_DISPLAY_GROUP.
  Never SECURE, never ROTATES_WITH_CONTENT (the display keeps its size;
  an app that wants the other orientation is shown letterboxed).
- The app: `am start --user current --display <id> -f 0x10000000 -a
  android.intent.action.MAIN -c android.intent.category.LAUNCHER -p
  <package>` run by the helper (not through a shell; the package was
  checked). It does not start (am says "Error", or no answer in 10 s): BYE
  "app".
- SOURCE names the display's id and the package. Input goes to that
  display; on Android 15+ the session's HID devices get an input port of
  their own that is tied to the display
  (`addUniqueIdAssociationByPort`), removed again at the end.
- The end: the display released, the app's task on it removed.

## HID (`/dev/uhid`)

- HELLO's uhid cap: `/dev/uhid` could be opened for writing (adbd gives
  the shell the uhid group, and SELinux lets it, on the versions where
  scrcpy's UHID keyboard works; older ones refuse it - then HID_OPEN is
  answered "uhid unavailable"). Only with `control=1`.
- HID_OPEN: one `open("/dev/uhid")` per device, a UHID_CREATE2 request
  (little-endian, packed: u32 type 11, name[128], phys[64], uniq[64],
  u16 descriptor size, u16 bus 0x03 (USB: Android counts it as an
  external device, and its keyboard layout setting applies), u32 vendor
  0, u32 product 0, u32 version 0, u32 country 0, the descriptor). Names
  "axross keyboard" / "axross gamepad", uniq "axross-keyboard" /
  "axross-gamepad", the same every time (the phone keeps its layout
  choice). At most 4 devices.
- The keyboard: the boot keyboard's 8-byte report (modifier bits
  LeftCtrl, LeftShift, LeftAlt, LeftGUI, RightCtrl, RightShift, RightAlt,
  RightGUI; a reserved byte; six key usages of the Keyboard/Keypad page
  0x00..0xFF), the LEDs as an output report (not read). Key repeat is the
  phone's own (a held key stays in the report).
- The gamepad: a 15-byte report - u16 LE left stick X, Y (Generic
  Desktop X, Y), right stick (Generic Desktop Z, Rz: Android's AXIS_Z,
  AXIS_RZ) (0..65535, centre 32768), u16 LE triggers L2, R2 (Simulation
  Controls Brake, Accelerator: AXIS_BRAKE, AXIS_GAS) (0..32767), u16 LE
  buttons (bit0 A, 1 B, 3 X, 4 Y, 6 L1, 7 R1, 10 back,
  11 start, 12 guide, 13 L3, 14 R3), then the hat (low 4 bits: 0 centred,
  1 up, 2 up-right, ... 8 up-left). Since 0.3.1 the usages are scrcpy's
  (before: right stick Rx, Ry, triggers Z, Rz); the report is the same
  bytes as before.
- HID_INPUT: a UHID_INPUT2 request (u32 type 12, u16 size, the report).
  A report of the wrong size, or for an id that is not open: ERROR. A
  write that fails: the device is closed and HID (closed) sent.
- HID_CLOSE, the session's end: UHID_DESTROY and the descriptor closed.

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
- HELLO caps video, clock, camera, uhid (0x02c1), version "0.3.0":
  `01 00 0000000d 0000000000000000 41584d52 0001 02c1 302e332e30`
- CAMERAS, one camera "0", back, orientation 90, 30 fps, 1920x1080 and
  640x480: `09 00 00000011 0000000000000000 01 01 30 01 005a 001e 02 0780 0438 0280 01e0`
- SOURCE camera "0": `0a 00 00000006 0000000000000000 01 00000000 30`
- SOURCE app display 7 "com.example.app":
  `0a 00 00000014 0000000000000000 02 00000007 636f6d2e6578616d706c652e617070`
- HID id 1 opened: `0b 00 00000003 0000000000000000 0001 01`
- CAMERA "1" at 1280x720: `0a 0006 01 31 0500 02d0`
- HID_OPEN id 1 keyboard: `0b 0003 0001 01`
- HID_INPUT id 1, keyboard report Shift+a: `0c 000a 0001 02 00 04 00 00 00 00 00`
- HID_CLOSE id 1: `0d 0002 0001`
- DEADLINE 0x0102030405 µs: `0e 0008 0000000102030405`
- HELLO caps clock, deadline (0x0440), version "0.3.0":
  `01 00 0000000d 0000000000000000 41584d52 0001 0440 302e332e30`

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

The JVM tests cover the wire, the arguments, the queue, the pointer
table, the HID descriptors and UHID requests, the camera and size
choice, the app display's flags per Android version and its density,
and the `am start` command. Whether the hidden APIs answer on a given Android version and
vendor build (the virtual display's two ways, InputManagerGlobal or
InputManager, the encoder's optional keys, that protected windows are
black) - and the camera (Camera2 under the shell's identity, its indicator), the
app's display (the flags each version takes, the app started on it,
input there) and `/dev/uhid` (whether the shell may open it, the layout
the phone uses) - is only known on the phone;
each of them fails cleanly (BYE, ERROR or a capability left out of HELLO)
rather than crashing.
