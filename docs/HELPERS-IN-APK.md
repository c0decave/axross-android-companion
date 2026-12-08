# The ADB helpers inside the companion's APK

From 0.4.0 the companion's APK carries the code of the three ADB helpers
that axross-android-buddy starts with `app_process` as the shell:

| Helper | Entry class | What it does | Details |
|---|---|---|---|
| axross-adb-audio | `io.github.c0decave.axross.audio.Main` | the phone's sound on the computer | [ADB-AUDIO.md](ADB-AUDIO.md) |
| axross-adb-mirror | `io.github.c0decave.axross.mirror.Main` | the fast screen mirror, camera, app window, HID | [ADB-MIRROR.md](ADB-MIRROR.md) |
| axross-adb-display | `io.github.c0decave.axross.display.Main` (and its `Guard`) | the screen off while it is mirrored | [ADB-DISPLAY.md](ADB-DISPLAY.md) |

A phone with the companion installed then needs no jar pushed: the buddy
starts the helper from the installed APK. Without the companion (or with an
older one, or when a check below fails) the buddy pushes the helper's jar as
before - mirroring a phone without installing anything on it stays possible,
which matters for privacy. The jars therefore stay release assets.

## The companion side

- **Where the code goes.** `android/app/build.gradle.kts` adds each
  helper's `src/main/java` to the app's main source set: the helper classes
  are compiled into the app's `classes*.dex` next to the app's own. Minify
  (R8) stays off - nothing in the app calls the helpers, so R8 would drop
  them. The helper modules (`android/audio`, `android/mirror`,
  `android/display`) stay as they are: their unit tests run there and their
  jars are still built, twice from clean and compared
  (`scripts/ci/build_helper.sh`).
- **Nothing new in the app.** Only the Java sources are shared: the
  helpers' manifests are not merged, so no component, permission or
  resource is added and nothing new is exported (`check_manifest.py`
  checks the merged manifest as before). The app's own code never names a
  helper package - it never runs them; `scripts/ci/check_helpers_in_apk.py`
  fails the build if it does, if a helper names a network API, or if a
  helper's entry class is missing from the APK's dex.
- **Same behaviour.** The helper code is the same code as in the jars: no
  network (abstract local sockets and stdio only), the peer-uid check, the
  argument checks. Run from the APK the buddy passes no `cleanup=`: there is
  no jar to delete, and the helpers only ever delete their own
  `/data/local/tmp/axross-adb-<name>-<16 hex>.jar` anyway. axross-adb-display
  starts its guard from `$CLASSPATH`, which is then the APK.
- **One version.** `companion.version` is the app's and every helper's
  `Main.VERSION`; the buddy passes the version of the APK it checked.
- **Reproducible.** The jars are checked as before; the APK's build does
  not change in kind (more classes in the same dex, no new dependency).
- **The smoke test** (`scripts/smoke_test.sh`, API 34 and 26) starts each
  helper's `Main` from the installed APK with the buddy's exact command and
  a wrong version (only the helper's code answers `ERROR version <v>`), and
  checks that a wrong APK digest runs nothing.

## The buddy side

### Trust

Before it runs anything from the installed APK, the buddy checks:

1. `pm path io.github.c0decave.axross.companion` names exactly one
   `base.apk`, at a path of plain characters (`/`, letters, digits,
   `._~=+-`) - the only package taken; the `.debug` build never is;
2. the APK's SHA-256 - on the phone (`sha256sum`, else `toybox sha256sum`) -
   is a known companion release: pinned in the buddy
   (`buddy_companion::setup::PINNED`) or listed in a companion release's
   `SHA256SUMS` signed with the companion release key; that release - not
   the phone's `versionName` - is the version;
3. that version is at least the first with the helpers inside (0.4.0);
4. the APK's signing certificate (APK Signature Scheme v2/v3, its
   signature verified) is the pinned companion certificate. For that the
   APK is read back once per digest and run; the bytes read must have the
   digest the phone gave.

If any of these fails the APK is not used, and the jar is pushed instead.

### The start, and the time between the check and the run

The APK's path could change between the check and the start (an update
installs to a new directory; on Android 8-10 a path such as
`/data/app/<package>-1/base.apk` can even come back after two installs).
So the check is made again in the very shell command that starts the
helper, right before `exec`:

```
[ "$(sha256sum -- <apk> 2>/dev/null || toybox sha256sum -- <apk> 2>/dev/null)" = "<sha256>  <apk>" ] \
  && CLASSPATH=<apk> exec app_process / <entry class> version=<release> <args> \
  || echo ERROR companion-apk
```

What runs is the file whose digest was just checked; the window left is
the moment between `sha256sum` and `app_process` opening the file, and
only the package manager writes under `/data/app`. When the buddy reads
`ERROR companion-apk` it pushes the jar instead (never a second try from
the APK).

### What the window says

Each helper's view says how its helper got there: "helper: from companion
0.4.0" or "helper: pushed".

### Dropping the jars later

The push stays the fallback while the buddy's `JAR_FALLBACK` is true. Set
to false, a phone without a checked companion is told so and nothing is
pushed; the jars can then leave the releases.

## The buddy's pins after a release

The buddy's pins of a companion release (its APK's SHA-256 in
`setup::PINNED`, the certificate in `setup::CERT_SHA256`) are added after
the release, as for every companion release; a buddy that does not pin
0.4.0 still runs the helpers from a 0.4.0 APK when that release's signed
`SHA256SUMS` is known to it, and pushes the jar otherwise.
