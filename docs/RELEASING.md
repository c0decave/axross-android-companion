# Signing and releasing

Two keys, both made and kept by you:

| Key | Signs | Where it lives |
|---|---|---|
| APK signing key (keystore) | the APK, for Android | the GitHub environment **release** ([Signing](#signing)) |
| companion release key (Ed25519) | `SHA256SUMS`, for the computer | your own machine only ([Releasing](#releasing)) |

Overview: [README-full.md](README-full.md). Building and CI:
[BUILDING.md](BUILDING.md).

## Contents

- [Signing](#signing)
- [Releasing](#releasing)
- [Checking a release](#checking-a-release)

## Signing

- **No script here generates the key**, and none belongs in the repository
  (`.gitignore` refuses the usual file names).
- **Keep it safe**: an app can only be updated by an APK signed with the same
  key.
- The release workflow signs the APK with it.

```sh
keytool -genkeypair -v -keystore axross-companion-release.jks -storetype PKCS12 \
  -alias axross-companion -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 axross-companion-release.jks        # the value of COMPANION_KEYSTORE_BASE64
keytool -list -v -keystore axross-companion-release.jks -alias axross-companion | grep SHA256
```

**Environment secrets** (GitHub: Settings → Environments → **release**;
create it, consider "Required reviewers"):

| Secret | What it is |
|---|---|
| `COMPANION_KEYSTORE_BASE64` | the keystore file (PKCS12 or JKS), base64 in one line |
| `COMPANION_KEYSTORE_PASSWORD` | the keystore's password |
| `COMPANION_KEY_ALIAS` | the key's alias (`axross-companion` above) |
| `COMPANION_KEY_PASSWORD` | the key's password (with PKCS12: the keystore's) |

**Repository variable** (Settings → Secrets and variables → Actions →
Variables):

| Variable | What it is |
|---|---|
| `COMPANION_CERT_SHA256` | the certificate's SHA-256 (from `keytool -list -v`, with or without colons). The release fails if the APK is signed by any other certificate; axross can pin the same value |

## Releasing

- **The companion release key** (Ed25519) signs `SHA256SUMS`; the buddy and
  axross trust a release only with a valid `SHA256SUMS.sig` by a key they pin.
- **It never goes to CI or into a repository**; only its public half is
  pinned, in [security/release-keys.txt](../security/release-keys.txt)
  (`release.yml` refuses to build while none is).

```sh
python3 scripts/sign_release.py pubkey --key PATH/companion-release-key   # the line to pin
python3 scripts/sign_release.py self-test                                  # needs `cryptography`
```

1. **Version**: set `companion.version` and `companion.versionCode` in
   `android/gradle.properties`, give
   `CHANGELOG.md` its dated `## X.Y.Z (date)` section (not "unreleased"),
   write the store's short changelog
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` (500
   characters at most; `scripts/check_pins.py` checks it is there), tag
   `vX.Y.Z` and push the tag.
2. **CI draft**: `release.yml` runs the whole CI, then:
   - builds, signs and verifies the APK (and that it asks for no network permission but INTERNET, which is held to the relay's loopback connect);
   - builds the four helpers' jars (`scripts/ci/build_helper.sh`), each twice from clean, the same bytes;
   - writes `SHA256SUMS` over the APK and the four jars only, first line
     `# axross-android-companion X.Y.Z` (its only comment; the buddy and axross
     require it, and `sign_release.py` refuses one without it or with another
     version than the tag);
   - attests the provenance and makes a **draft** release with the files.
3. **Sign** on your own machine:
   `python3 scripts/sign_release.py release vX.Y.Z --key PATH/companion-release-key`
   downloads the draft's `SHA256SUMS`, checks every file of the draft against
   it, signs it and uploads `SHA256SUMS.sig`. `--publish` publishes the draft
   afterwards (or publish by hand).
4. **Pin** the new APK's and jars' SHA-256 in axross-android-buddy
   (`buddy_companion::setup::PINNED`; `PINNED` in `src/audio/helper.rs`,
   `src/fastmode.rs`, `src/display.rs` and `src/clipboard/helper.rs`) and in axross.

## Checking a release

Anyone can: `python3 scripts/sign_release.py verify SHA256SUMS` (with
`SHA256SUMS.sig` beside it), then `sha256sum -c SHA256SUMS`.
