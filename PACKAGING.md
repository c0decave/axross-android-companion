# Packaging axross-android-companion

For F-Droid and anyone who builds the APK from source. The target is
F-Droid's main repository (fdroiddata); the app is not a desktop package.

## Licence

- Apache-2.0: [LICENSE](LICENSE) is the verbatim licence text, the copyright
  line is in [NOTICE](NOTICE). The APK carries both (`assets/licenses/`).
- No third-party code in the APK: Java only, on the Android framework.

## Build

Needs JDK 17, Gradle 8.14.6 and the Android SDK (platform 36, build-tools).

```sh
gradle -p android assembleRelease        # android/app/build/outputs/apk/release/app-release-unsigned.apk
gradle -p android testDebugUnitTest      # JVM unit tests (app and helpers): no device, no network
```

- **Gradle version**: `android/gradle/wrapper/gradle-wrapper.properties`
  (version and SHA-256; no wrapper jar or scripts in the repository).
  F-Droid's `gradlew-fdroid` reads it; `scripts/check_pins.py` keeps it equal
  to CI's.
- **Dependencies**: the Android Gradle Plugin 8.13.2 (Google's Maven) and,
  for the tests only, JUnit 4.13.2 (Maven Central). No AndroidX, no Google
  Play Services, no Firebase, no other library. Repositories: `google()`,
  `mavenCentral()`, the Gradle plugin portal.
- **Dependency verification**: `android/gradle/verification-metadata.xml`
  pins every artifact Gradle fetches by SHA-256 (`verify-metadata` on). After
  a version change it is regenerated with
  `gradle -p android --write-verification-metadata sha256 help assembleRelease testDebugUnitTest`
  and reviewed; never switched off.
- **Offline**: once the Gradle cache holds the plugin, `gradle --offline`
  builds and runs the unit tests without network.
- **Tests that need a device**: `scripts/smoke_test.sh` (an emulator or a
  phone over ADB). Not part of a package build.
- **Signing**: a release build without `COMPANION_KEYSTORE_FILE` in the
  environment stays unsigned ([docs/RELEASING.md](docs/RELEASING.md),
  "Signing"); F-Droid signs it, or uses ours (below).

## Network and updates

- The app talks to no server and opens no listening network port. It asks for INTERNET for one thing, the sealed adb relay's connect to the phone's own 127.0.0.1 (off until the user turns the switch "adb relay" on; CI checks the sources, the compiled classes and the merged manifest: `scripts/ci/check_loopback_only.py`, `scripts/ci/check_app_dex.py`, `scripts/ci/check_manifest.py`; checks against accidents, not a proof). adb's own port 5555 stays plaintext and open while `adb tcpip` is on; the app cannot change that.
- It has **no update check**: axross and axross-android-buddy install new
  versions over ADB. Nothing to turn off for a store build.

## F-Droid

- **Store texts**: [fastlane/metadata/android/en-US/](fastlane/metadata/android/en-US/):
  title, short and full description, `changelogs/<versionCode>.txt`,
  `images/icon.png` (made by `scripts/store/icon.py` from the launcher
  icon's shapes). `scripts/check_pins.py` checks F-Droid's length limits and
  that the current version has its changelog.
- **No screenshots yet** (`images/phoneScreenshots/`): proposal below.
- **Versions**: `companion.version` in `android/gradle.properties`;
  `versionCode` = major * 10000 + minor * 100 + patch (0.4.1 is 401),
  written out as `companion.versionCode` beside it for F-Droid's
  `checkupdates` (the build and `scripts/check_pins.py` fail when the two
  disagree). Tags are `vX.Y.Z`.
- **Recipe draft** (fdroiddata `metadata/io.github.c0decave.axross.companion.yml`):

  ```yaml
  Builds:
    - versionName: 0.4.1
      versionCode: 401
      commit: <the tag's full commit hash>
      subdir: android/app
      gradle:
        - yes

  AutoUpdateMode: Version
  UpdateCheckMode: Tags ^v[0-9]+\.[0-9]+\.[0-9]+$
  UpdateCheckData: android/gradle.properties|companion\.versionCode=(\d+)|.|companion\.version=([0-9.]+)
  ```

  (Not yet run through `fdroid checkupdates`.)

## Reproducible builds

- **On CI, every push** (`scripts/ci/build.sh`): the unsigned release APK
  is built twice from clean, the second time from a copy at another path,
  with another time zone, locale and umask; CI fails unless the two are the
  same bytes. The helper jars are built twice and compared too.
- **On a release** (`scripts/ci/verify_release.sh`): every entry of the
  signed APK is compared with the rebuild's; only the signature may differ.
- **Not yet done**: a rebuild on a different machine (F-Droid's build server
  or `fdroid build` locally) compared with a release (`apksigcopier compare`).
  Once that passes, the recipe can carry our signature:

  ```yaml
  Binaries: https://github.com/c0decave/axross-android-companion/releases/download/v%v/axross-android-companion-%v.apk
  AllowedAPKSigningKeys: fa7336c9bd014dc7f9e88f01d28cd7c0b928f9f5f2e2af3edf7d6315187b110d
  ```

  Without it F-Droid signs with its own key, and the F-Droid APK and ours
  cannot replace each other without an uninstall. axross-android-buddy pins
  our certificate for the companion it installs.

## Proposals (not done)

- Phone screenshots for `images/phoneScreenshots/` from the emulator smoke
  test (`adb exec-out screencap -p`), as axross-amp-android does.
- A German store text (`de-DE/`) once the app has German strings.
