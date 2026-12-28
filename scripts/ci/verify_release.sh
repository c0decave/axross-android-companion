#!/usr/bin/env bash
# The release job's check of the signed APK (release.yml calls it):
#   bash scripts/ci/verify_release.sh VERSION
# Signed (apksigner), by the certificate $EXPECTED names when it is set
# (the repository variable COMPANION_CERT_SHA256), asking for no network
# permission but INTERNET, which it must ask for (the sealed relay's connect to
# 127.0.0.1; that it stays loopback is held by check_loopback_only.py and
# check_app_dex.py, not by the permission); copied to release/axross-android-companion-VERSION.apk; its
# entries the same as an unsigned rebuild's, and the ADB helpers in its dex
# checked (scripts/ci/check_helpers_in_apk.py).
set -euo pipefail
# (what failed, as an annotation: logs may be out of reach)
trap 'echo "::error title=verify_release.sh::line $LINENO: $BASH_COMMAND (exit $?)"' ERR
VERSION=${1:?the version}
mkdir -p release
BUILT=android/app/build/outputs/apk/release/app-release.apk
test -f "$BUILT" || { echo "::error::no signed APK (app-release.apk) was built"; ls android/app/build/outputs/apk/release || true; exit 1; }
# (the newest apksigner that runs on this JDK: a newer build-tools' may want
# a newer Java than the build's 17)
APKSIGNER=""
for candidate in $(ls "$ANDROID_HOME"/build-tools/*/apksigner | sort -Vr); do
    if "$candidate" version > /dev/null 2>&1; then
        APKSIGNER=$candidate
        break
    fi
    echo "::notice title=apksigner::$candidate does not run here; trying an older one"
done
test -n "$APKSIGNER" || { echo "::error::no apksigner runs here"; exit 1; }
echo "apksigner: $APKSIGNER ($("$APKSIGNER" version))"
set +e
"$APKSIGNER" verify --verbose --print-certs "$BUILT" > "$RUNNER_TEMP/verify.txt" 2>&1
STATUS=$?
set -e
cat "$RUNNER_TEMP/verify.txt"
if [ "$STATUS" -ne 0 ]; then
    MSG=$(head -c 3500 "$RUNNER_TEMP/verify.txt" | sed 's/%/%25/g' | sed ':a;N;$!ba;s/\n/%0A/g')
    echo "::error title=apksigner (exit $STATUS)::$MSG"
    exit 1
fi
# ("Signer #1 certificate SHA-256 digest: ..." from older apksigners, "V3.0
# Signer: certificate SHA-256 digest: ..." per scheme from newer ones: every
# such line must name the one certificate)
DIGESTS=$(sed -n -E 's/^.*[Ss]igner[^:]*:? certificate SHA-256 digest: ([0-9a-f]{64})$/\1/p' "$RUNNER_TEMP/verify.txt" | sort -u)
SIGNERS=$(sed -n 's/^Number of signers: //p' "$RUNNER_TEMP/verify.txt")
if [ "$(printf '%s\n' "$DIGESTS" | grep -c .)" -ne 1 ] || [ "${SIGNERS:-1}" != 1 ]; then
    echo "::error title=apksigner::expected one signer with one certificate, got $SIGNERS signer(s): $(echo $DIGESTS)"
    exit 1
fi
GOT=$DIGESTS
if [ -z "$GOT" ]; then
    MSG=$(grep -i -E 'signer|digest|verified' "$RUNNER_TEMP/verify.txt" | head -20 | sed ':a;N;$!ba;s/\n/%0A/g')
    echo "::error title=apksigner::no signer digest in its output: $MSG"
    exit 1
fi
echo "::notice title=signer::the APK is signed by the certificate $GOT"
if [ -n "${EXPECTED:-}" ]; then
    WANT=$(printf '%s' "$EXPECTED" | tr -d ': ' | tr 'A-F' 'a-f')
    [ "$GOT" = "$WANT" ] || { echo "::error::signed by $GOT, expected $WANT"; exit 1; }
else
    echo "::warning::no COMPANION_CERT_SHA256 variable: the certificate is not checked against an expected one"
fi
AAPT2=$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | sort -V | tail -1)
# (INTERNET itself is the sealed relay's connect to 127.0.0.1, held to that by
# check_loopback_only.py and check_app_dex.py - the permission cannot say it;
# it must be there, any other network permission is an error)
if ! "$AAPT2" dump permissions "$BUILT" | grep -q 'android\.permission\.INTERNET'; then
    echo "::error::the APK does not ask for INTERNET (the sealed relay needs it)"; exit 1
fi
# (the permissions of the signed APK are exactly check_manifest.py's allow-list: any other, ACCESS_LOCAL_NETWORK
# and the like included, fails)
"$AAPT2" dump permissions "$BUILT" > "$RUNNER_TEMP/relay-permissions.txt"
if ! python3 -I scripts/ci/check_manifest.py --permissions "$RUNNER_TEMP/relay-permissions.txt"; then
    echo "::error::the APK's permissions are not exactly the allowed list (scripts/ci/check_manifest.py)"; exit 1
fi
OUT="release/axross-android-companion-$VERSION.apk"
cp "$BUILT" "$OUT"
echo "::notice title=release APK::$(sha256sum "$OUT")"
# The signed APK is the reproducible build (build.sh, run by ci.yml before
# this job, builds the unsigned release APK twice from clean and compares
# the bytes): built here once more without the key, every entry - the
# helpers' dex too - must be the same; the signature is the only
# difference. And the helpers in it, checked from its dex
# (docs/HELPERS-IN-APK.md).
env -u COMPANION_KEYSTORE_FILE -u COMPANION_KEYSTORE_PASSWORD -u COMPANION_KEY_ALIAS -u COMPANION_KEY_PASSWORD \
    gradle --no-daemon -p android :app:clean :app:assembleRelease
UNSIGNED=$(find android/app/build/outputs/apk/release -name '*.apk' -print -quit)
test -n "$UNSIGNED" || { echo "::error::no unsigned rebuild of the release APK"; exit 1; }
python3 -I - "$OUT" "$UNSIGNED" <<'PY'
import hashlib, sys, zipfile
def entries(p):
    with zipfile.ZipFile(p) as z:
        return {i.filename: hashlib.sha256(z.read(i)).hexdigest() for i in z.infolist()}
a, b = entries(sys.argv[1]), entries(sys.argv[2])
diff = sorted(n for n in set(a) | set(b) if a.get(n) != b.get(n))
if diff:
    print("::error title=release APK::the signed APK's entries are not the reproducible build's: " + ", ".join(diff[:20]))
    sys.exit(1)
print(f"::notice title=release APK::its {len(a)} entries are the unsigned rebuild's, byte for byte")
PY
python3 -I scripts/ci/check_app_dex.py "$OUT"
python3 -I scripts/ci/check_helpers_in_apk.py "$OUT"
