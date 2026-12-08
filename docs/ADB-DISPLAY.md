# axross-adb-display: the phone's screen off while it is mirrored

A small Java program, not an app: axross-android-buddy pushes it to the
phone for the time of a live view and runs it with `app_process` under the
shell's rights - the way scrcpy's `--turn-screen-off` works. It turns the
phone's own display (the panel) off while the live view on the computer
goes on, and turns it on again when the live view ends, the computer quits
or crashes, or the cable goes. It needs no install, no permission and no
companion switch; nothing stays on the phone.

The module is `android/display`; its release jar is
`axross-adb-display-<version>.jar` (one entry, `classes.dex`), built
reproducibly by `scripts/ci/build_display.sh` (twice from clean, the same
bytes) and published with the companion's release, its SHA-256 in
`SHA256SUMS`. axross-android-buddy pins that SHA-256, checks it before the
push and once more on the phone (`sha256sum`) before it runs.

## How the display goes off, per Android version

All through the hidden `SurfaceControl.setDisplayPowerMode(token, mode)`
(mode 0 off, 2 normal) on the physical displays' tokens, as scrcpy does
(`Ways`, unit-tested):

| Android | Tokens from |
|---|---|
| 8.0-9 (API 26-28) | `SurfaceControl.getBuiltInDisplay(0)` |
| 10-13 (API 29-33) | `SurfaceControl.getPhysicalDisplayIds()` / `getPhysicalDisplayToken(id)` - every physical display (a foldable's two) |
| 14+ (API 34+) | `com.android.server.display.DisplayControl` (the same two methods), loaded from `$SYSTEMSERVERCLASSPATH` with `ClassLoaderFactory.createClassLoader` and its native library `android_servers` - where SurfaceControl no longer has them |

This changes the panel only. For Android the phone stays awake: the
screen timeout, the lock and the companion's screen capture go on as
before (so the computer's "Keep the screen on" is worth turning on too).

Not used: Android 15's `DisplayManager.requestDisplayPower` (also behind
`cmd display power-off <id>` / `power-on` / `power-reset`). scrcpy keeps it
off (its issue 5530: other signatures on some phones, a display that would
not come back), and a display turned off that way has nobody to turn it
on again when the computer is gone.

## Start

```
CLASSPATH=/data/local/tmp/axross-adb-display-<16 hex>.jar app_process / io.github.c0decave.axross.display.Main \
    version=<v> cleanup=<the jar's path>
```

started through adbd's `exec:` service (stdin and stdout, no terminal).
The helper:

1. checks its arguments (`Args`): `version` must be its own (else `ERROR
   version <its own>`), `cleanup` must be its own jar in /data/local/tmp
   (`axross-adb-display-<16 lowercase hex>.jar`) - nothing else is ever
   deleted; anything else is `ERROR args`. Before Android 8: `ERROR
   android <sdk>`;
2. starts the **guard** (below) and waits for its `ready` (10 s);
3. deletes its jar;
4. prints `READY 1 <way>` (protocol 1; the way: `built-in`,
   `surface-control` or `display-control`) - or `ERROR guard` and exits,
   when the guard did not start: without it a crash could leave the
   display off, so the helper refuses to run.

On stdout only these lines; on stderr only short failure lines with an
exception's class name, never data.

Since 0.4.0 the buddy may instead run the helper from the installed
companion APK, which carries the same classes: `CLASSPATH=<the APK>`,
the APK's SHA-256 checked again in the same command, no `cleanup=`;
the guard is then started from `$CLASSPATH`, the APK. The buddy adds
`apk_sha256=<64 lowercase hex>`: the helper hashes the APK again right
before it starts the guard, and prints `ERROR companion-apk` (and starts
nothing) when it differs ([HELPERS-IN-APK.md](HELPERS-IN-APK.md)).

## Lines

One word per line on stdin, one answer line each:

| Sent | Answer |
|---|---|
| `off` | `OK off <displays>` or `ERROR off <exception class>` |
| `on` | `OK on` or `ERROR on <exception class>` |
| `state` | `STATE off` or `STATE on` |
| `quit` | the display on again if it was off, `BYE`, exit |
| anything else | `ERROR command` |

And on its own:

- `EVENT woke`: the phone's user pressed the power button while the
  display was off - Android put the phone to sleep and, on waking, turned
  the display on. The helper leaves it on (the user wanted it) and says
  so; the computer shows its switch as on.

`on` while the phone sleeps changes nothing on the panel (lighting it then
would show a screen Android thinks is off); the next wake lights it.

## Restore

The display must come back however the session ends:

- **The live view ends, the switch is turned off:** the computer sends
  `on` (or `quit`).
- **The computer quits, crashes, or the cable goes:** adbd closes the
  helper's stdin; at its end the helper turns the display on and exits.
- **The helper itself dies** (killed, a crash in the platform): the
  **guard** does it. The guard is a second `app_process`
  (`io.github.c0decave.axross.display.Guard <way>`) the helper starts
  before it deletes its jar. It calls `setsid()` - adbd ending the
  helper's process group does not end it - says `ready` once and then only
  reads its stdin, a pipe from the helper: one byte per change, `1` off,
  `0` on (`GuardState`, unit-tested). The helper writes `1` *before* it
  turns the display off. When the pipe ends and the last byte was `1`,
  the guard turns the display on (unless the phone sleeps) and exits. Its
  stderr is /dev/null; it writes nothing after `ready`.
- **Last resort, on the phone:** the power button twice. The first puts
  the phone to sleep; on the second Android's power manager turns the
  display on itself.

What it can't do: if the whole phone's system server restarts while the
display is off, Android sets the display up anew (on). If both the helper
and the guard are killed at once (e.g. `kill -9` of both by hand, or a
low-memory killer taking both), nobody restores - the power button does.

## Security

- No socket, no file, no permission: it talks only through the stdin and
  stdout adbd gives the computer that started it.
- It runs as the shell (uid 2000), which can turn the display off anyway
  (`input keyevent`, `cmd display`); it adds no right.
- It deletes its jar at once; buddy deletes it again at the end in case
  the helper never got that far.
