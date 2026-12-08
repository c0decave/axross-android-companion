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
  argument checks. `scripts/ci/check_helpers_in_apk.py` checks this from
  the compiled dex of the APKs and jars, not from names in the sources
  (`scripts/ci/dexrefs.py` reads what each class's bytecode refers to): no
  helper class refers to `java.net`, `javax.net`, `java.nio.channels` or
  `android.net` beyond the local sockets - as a type, a member or a string
  for reflection; only mirror's `AppDisplay` (`am start`) and display's
  `Main` (its guard) start a process; and no class of the app's own refers
  to a helper's type or names a helper package. Run from the APK the buddy passes no `cleanup=`: there is
  no jar to delete, and the helpers only ever delete their own
  `/data/local/tmp/axross-adb-<name>-<16 hex>.jar` anyway. axross-adb-display
  starts its guard from `$CLASSPATH`, which is then the APK.
- **One version.** `companion.version` is the app's and every helper's
  `Main.VERSION`; the buddy passes the version of the APK it checked.
- **Reproducible.** The jars are built twice from clean and compared, as
  before. The APK now carries code that runs as the shell, so it is
  checked too: CI (`scripts/ci/build.sh`) builds the release APK, unsigned,
  twice from clean and fails unless the two are the same bytes; at a
  release, `scripts/ci/verify_release.sh` rebuilds it without the key and
  fails unless every entry of the signed APK - its `classes*.dex` included -
  is the same as the rebuild's (the signature is the only difference).
- **The smoke test** (`scripts/smoke_test.sh`, API 34 and 26) starts each
  helper's `Main` from the installed APK with the buddy's exact command and
  a wrong version (only the helper's code answers `ERROR version <v>`), and
  checks that a wrong APK digest runs nothing.

## The buddy side

### Trust

Before it runs anything from the installed APK, the buddy checks:

1. `pm path io.github.c0decave.axross.companion` names exactly one
   `base.apk`, at a path of PackageManager's shape (`/`, letters, digits,
   `._+-`; `~` only as a directory's leading `~~`, `=` only as a
   directory's trailing base64 padding) - the only package taken; the
   `.debug` build never is;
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

The version is also checked per helper: at least the release of the jar
that buddy pins for that helper (the rule its signed-release jars follow,
`companion_update::min_helper`). When a helper's pin moves on for a fix, an
older companion's helper is not run; the pinned jar is pushed instead.
And when a helper started from the APK refuses its arguments or speaks
another protocol (a newer companion), the jar is pushed instead of failing.

### The start, and the time between the check and the run

The APK's path could change between the check and the start (an update
installs to a new directory; on Android 8-10 a path such as
`/data/app/<package>-1/base.apk` can even come back after two installs).
So the check is made again in the very shell command that starts the
helper, right before `exec`:

```
[ "$(sha256sum -- '<apk>' 2>/dev/null || toybox sha256sum -- '<apk>' 2>/dev/null)" = '<sha256>  <apk>' ] \
  && CLASSPATH='<apk>' exec app_process / <entry class> version=<release> <args> \
  || echo ERROR companion-apk
```

The path is single-quoted, and only a path of PackageManager's shape is
taken. When the buddy reads `ERROR companion-apk` it pushes the jar
instead (never a second try from the APK).

What the check does not close, exactly:

- after `exec`, ART first creates the VM (the boot image, the runtime:
  some 100-500 ms on a phone) and only then opens the CLASSPATH - the APK
  is read after that time, not at the moment of the check;
- ART may run the code installd compiled for the APK
  (`oat/<isa>/base.odex`, `.vdex`) - the digest covers the APK, not those
  files;
- axross-adb-display starts its guard from `$CLASSPATH` again, some
  0.3-1 s later. The buddy passes it `apk_sha256=<digest>`, and the helper
  hashes the APK once more right before it starts the guard; it prints
  `ERROR companion-apk` and starts nothing when it differs (the window
  is then again the guard's VM start).

None of these can be used without the system's rights: only the package
manager and installd write under `/data/app`, and an update must be
signed with the same certificate - a change in the window brings another
genuine companion build. The one theoretical case is Android 8-10, whose
paths (`/data/app/<package>-1/base.apk`) can come back: a party that can
uninstall and install silently (the system, a device owner) could put an
APK of another signer at the same path within the window and have it run
as the shell. The residual risk is accepted.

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
