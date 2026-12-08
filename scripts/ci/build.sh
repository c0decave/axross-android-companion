#!/usr/bin/env bash
# The CI's build job (ci.yml calls it; the logic lives here so that changing
# it needs no change of the workflow):
#
#   bash scripts/ci/build.sh
#
# - the JVM unit tests (the app's and the ADB helpers': axross-adb-audio,
#   axross-adb-mirror, axross-adb-display) and the debug APK;
# - the release APK, unsigned, built twice from clean and compared (it
#   carries the helpers' code: docs/HELPERS-IN-APK.md);
# - each helper's jar, built twice from clean and compared
#   (scripts/ci/build_helper.sh; its SHA-256 as a notice);
# - lint, reported (its errors and first warnings as annotations), not fatal;
# - the APK: its contents, its permissions (no network) and the merged
#   manifest's rules (scripts/ci/check_manifest.py); the ADB helpers'
#   classes in its dex and never called by the app
#   (scripts/ci/check_helpers_in_apk.py, docs/HELPERS-IN-APK.md);
# - while android/gradle/verification-metadata.xml is not committed: the file
#   Gradle would write for this build (tests, debug and release APK, lint),
#   to android/gradle/ (uploaded as an artifact) and - because artifacts and
#   logs may be out of reach - xz + base64 in notice annotations
#   ("verification-metadata i/n"; GitHub cuts an annotation at 4096
#   characters and keeps 10 a step), which
#   `gh api .../check-runs/<job>/annotations` reads. Decode: concatenate the
#   parts in order, base64 -d | xz -d.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT"
GRADLE=(gradle --no-daemon -p android)
METADATA=android/gradle/verification-metadata.xml

annotate() { # level title message (message: newlines kept)
    local msg=${3//'%'/'%25'}
    msg=${msg//$'\r'/'%0D'}
    msg=${msg//$'\n'/'%0A'}
    echo "::$1 title=$2::$msg"
}

# One error annotation per failing JUnit test (name + the first lines of the
# failure), read from the XML reports: the HTML report and the job log may be
# out of reach.
annotate_test_failures() {
    python3 -I - android/app/build/test-results/testDebugUnitTest \
        android/audio/build/test-results/testDebugUnitTest \
        android/mirror/build/test-results/testDebugUnitTest \
        android/display/build/test-results/testDebugUnitTest <<'PY' || true
import glob, os, sys, xml.etree.ElementTree as ET
n = 0
for f in sorted(f for d in sys.argv[1:] for f in glob.glob(os.path.join(d, "*.xml"))):
    for tc in ET.parse(f).getroot().iter("testcase"):
        for bad in list(tc.findall("failure")) + list(tc.findall("error")):
            n += 1
            if n > 40:
                continue
            text = (bad.get("message") or "") + "\n" + (bad.text or "")
            text = "\n".join(text.strip().splitlines()[:25])[:3500]
            text = text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
            print(f"::error title=test {tc.get('classname','')}.{tc.get('name','')}::{text}")
print(f"::notice title=failing tests::{n}")
PY
}

# Gradle, with what went wrong as an annotation when it fails (logs may be
# out of reach). gradle_run NAME FATAL ARGS...
gradle_run() {
    local name=$1 fatal=$2 log="$RUNNER_TEMP/gradle-$1.log"
    shift 2
    set +e
    "${GRADLE[@]}" "$@" 2>&1 | tee "$log"
    local status=${PIPESTATUS[0]}
    set -e
    if [ "$status" -ne 0 ]; then
        local why
        why=$(awk '/^\* What went wrong:/{on=1} /^\* Try:/{on=0} on' "$log" | head -c 3800)
        [ -n "$why" ] || why=$(grep -E 'FAILED|error:|Error' "$log" | tail -30 | head -c 3800)
        annotate "$([ "$fatal" = 1 ] && echo error || echo warning)" "gradle $name" "$why"
        [ "$name" = tests ] && annotate_test_failures
        [ "$fatal" = 1 ] && exit "$status"
    fi
    return 0
}

if [ -f "$METADATA" ]; then
    echo "dependency verification: $METADATA (enforced)"
else
    echo "dependency verification: no $METADATA yet (written at the end of this job)"
fi

# the release's SHA256SUMS rules (its version line), no key needed
python3 -I scripts/ci/test_sign_release.py
gradle_run tests 1 testDebugUnitTest
# The release APK, reproducibly (docs/HELPERS-IN-APK.md, "Reproducible"):
# unsigned (no key in CI), built twice from clean - the two must be the same
# bytes, the helpers' code in its dex included (as each helper's jar below).
# Before the debug APK: :app:clean would take that away.
APK_TWICE="${RUNNER_TEMP:-build}/apk-twice"
mkdir -p "$APK_TWICE"
for round in 1 2; do
    gradle_run "release-apk-$round" 1 :app:clean :app:assembleRelease
    BUILT=$(find android/app/build/outputs/apk/release -name '*.apk' -print -quit)
    if [ -z "$BUILT" ]; then
        annotate error "release APK" "round $round built no release APK"
        exit 1
    fi
    cp "$BUILT" "$APK_TWICE/round-$round.apk"
done
FIRST=$(sha256sum "$APK_TWICE/round-1.apk" | cut -d' ' -f1)
SECOND=$(sha256sum "$APK_TWICE/round-2.apk" | cut -d' ' -f1)
if [ "$FIRST" != "$SECOND" ]; then
    annotate error "release APK" "not reproducible: $FIRST, then $SECOND"
    python3 -I scripts/ci/helper_diff.py "axross-android-companion (release, unsigned)" \
        "$APK_TWICE/round-1.apk" "$APK_TWICE/round-2.apk" || true
    exit 1
fi
RELEASE_UNSIGNED="$APK_TWICE/axross-android-companion-release-unsigned.apk"
cp "$APK_TWICE/round-1.apk" "$RELEASE_UNSIGNED"
annotate notice "release APK" "unsigned, built twice from clean, the same bytes: sha256 $FIRST ($(wc -c < "$RELEASE_UNSIGNED") bytes)"
gradle_run apk 1 assembleDebug
# the ADB helpers: each one's tests, its jar built twice from clean and
# compared (docs/ADB-AUDIO.md, ADB-MIRROR.md, ADB-DISPLAY.md)
for helper in audio mirror display; do
    bash scripts/ci/build_helper.sh "$helper" "${RUNNER_TEMP:-build}/$helper"
done
gradle_run lint 0 lintDebug
LINT_XML=$(find android/app/build/reports -name 'lint-results-debug.xml' -print -quit)
if [ -n "$LINT_XML" ]; then
    python3 -I - "$LINT_XML" <<'EOF'
import sys
import xml.etree.ElementTree as ET
issues = ET.parse(sys.argv[1]).getroot().findall("issue")
order = {"Fatal": 0, "Error": 1, "Warning": 2, "Information": 3}
issues.sort(key=lambda i: order.get(i.get("severity"), 9))
counts = {}
for i in issues:
    counts[i.get("severity")] = counts.get(i.get("severity"), 0) + 1
print("lint: " + (", ".join(f"{n} {s}" for s, n in counts.items()) or "no issues"))
lines = []
for i in issues[:40]:
    loc = i.find("location")
    where = ""
    if loc is not None:
        where = loc.get("file", "").split("/app/")[-1] + ":" + loc.get("line", "?")
    lines.append(f"{i.get('severity')} {i.get('id')} {where}: {i.get('message')}")
if lines:
    msg = "\n".join(lines).replace("%", "%25").replace("\r", "").replace("\n", "%0A")
    level = "warning" if counts.get("Error") or counts.get("Fatal") else "notice"
    print(f"::{level} title=lint ({', '.join(f'{n} {s}' for s, n in counts.items())})::{msg}")
EOF
fi

APK=android/app/build/outputs/apk/debug/app-debug.apk
ls -l "$APK"
unzip -l "$APK"
sha256sum "$APK"
AAPT2=$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | sort -V | tail -1)
"$AAPT2" dump permissions "$APK" | tee "$RUNNER_TEMP/permissions.txt"
if grep -q -E 'INTERNET|NETWORK_STATE' "$RUNNER_TEMP/permissions.txt"; then
    annotate error "permissions" "the APK asks for network access"
    exit 1
fi
MERGED=$(find android/app/build/intermediates -path '*debug*' -name AndroidManifest.xml -path '*merged_manifest*' -print -quit)
if [ -z "$MERGED" ]; then
    annotate error "manifest" "no merged manifest found"
    exit 1
fi
python3 -I scripts/ci/check_manifest.py "$MERGED"
# the ADB helpers inside the APKs and jars (docs/HELPERS-IN-APK.md), read
# from their dex: the entry classes there, no network API and no process
# start but the two allowed in the helpers, no reference from the app's own
# classes to them; a notice with the sizes
VERSION=$(sed -n 's/^companion\.version=//p' android/gradle.properties | head -1)
python3 -I scripts/ci/check_helpers_in_apk.py "$APK" "$RELEASE_UNSIGNED" \
    "${RUNNER_TEMP:-build}/audio/axross-adb-audio-$VERSION.jar" \
    "${RUNNER_TEMP:-build}/mirror/axross-adb-mirror-$VERSION.jar" \
    "${RUNNER_TEMP:-build}/display/axross-adb-display-$VERSION.jar"

if [ ! -f "$METADATA" ]; then
    # (the release variant too: the release job resolves it)
    "${GRADLE[@]}" --write-verification-metadata sha256 testDebugUnitTest assembleDebug assembleRelease lintDebug
    test -s "$METADATA"
    echo "verification metadata: $(wc -c < "$METADATA") bytes, sha256 $(sha256sum "$METADATA" | cut -d' ' -f1)"
    ENCODED=$(xz -9e < "$METADATA" | base64 -w0)
    CHUNK=4000
    PARTS=$(( (${#ENCODED} + CHUNK - 1) / CHUNK ))
    if [ "$PARTS" -gt 10 ]; then
        echo "::warning title=verification-metadata::$PARTS parts are more than the 10 notices a step keeps"
    fi
    for ((i = 0; i < PARTS; i++)); do
        echo "::notice title=verification-metadata $((i + 1))/$PARTS sha256 $(sha256sum "$METADATA" | cut -c1-16)::${ENCODED:$((i * CHUNK)):$CHUNK}"
    done
fi
