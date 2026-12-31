#!/usr/bin/env bash
# One ADB helper's release jar, reproducibly - axross-adb-audio,
# axross-adb-mirror, axross-adb-display or axross-adb-clipboard
# (docs/ADB-AUDIO.md, ADB-MIRROR.md, ADB-DISPLAY.md, ADB-CLIPBOARD.md):
#
#   bash scripts/ci/build_helper.sh NAME [OUTDIR]    (NAME: audio, mirror,
#                                                     display or clipboard; default OUTDIR:
#                                                     build/NAME)
#
# - android/NAME's Main.VERSION must be android/gradle.properties'
#   companion.version;
# - :NAME:testDebugUnitTest, each failing test as an annotation;
# - :NAME:assembleRelease from clean, twice; each time the APK's
#   classes.dex becomes a jar (scripts/ci/helper_jar.py: one entry, stored,
#   fixed date and permissions); the two jars must be the same bytes, or the
#   build fails;
# - OUTDIR/axross-adb-NAME-<version>.jar, its SHA-256 printed (and as a
#   notice annotation: logs may be out of reach).
#
# build.sh (ci.yml) and release.yml call it (build_audio.sh,
# build_mirror.sh, build_display.sh and build_clipboard.sh are this with their NAME); a new
# helper is a module under android/ with a Main.VERSION, its NAME in HELPERS
# below, in build.sh's loop and in release.yml's helper matrix and file list.
set -euo pipefail

HELPERS="audio mirror display clipboard"
NAME=${1:?usage: build_helper.sh NAME [OUTDIR] - NAME one of: $HELPERS}
case " $HELPERS " in
    *" $NAME "*) ;;
    *) echo "::error title=build_helper.sh::no helper '$NAME' (one of: $HELPERS)"; exit 1 ;;
esac
TITLE="axross-adb-$NAME"
trap 'echo "::error title=build_helper.sh $NAME::line $LINENO: $BASH_COMMAND (exit $?)"' ERR

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT"
OUT=${2:-build/$NAME}
GRADLE=(gradle --no-daemon -p android)

VERSION=$(sed -n 's/^companion\.version=//p' android/gradle.properties | head -1)
MAIN=android/$NAME/src/main/java/io/github/c0decave/axross/$NAME/Main.java
CONSTANT=$(sed -n -E 's/^.*static final String VERSION = "([^"]+)";.*$/\1/p' "$MAIN" | head -1)
if [ -z "$VERSION" ] || [ "$CONSTANT" != "$VERSION" ]; then
    echo "::error title=$TITLE::Main.VERSION is '$CONSTANT', companion.version is '$VERSION'"
    exit 1
fi

# One Gradle run, its output kept: a failure is annotated with Gradle's own
# "What went wrong" (the job log may be out of reach), and a download that
# Maven Central or Google's Maven refused for its rate (HTTP 429) or a
# connection that broke is tried again, at most three times in all.
gradle_do() { # what, then Gradle's arguments
    local what=$1 log attempt status why
    shift
    log=$(mktemp)
    for attempt in 1 2 3; do
        set +e
        "${GRADLE[@]}" "$@" 2>&1 | tee "$log"
        status=${PIPESTATUS[0]}
        set -e
        if [ "$status" -eq 0 ]; then
            rm -f "$log"
            return 0
        fi
        if [ "$attempt" -lt 3 ] && grep -Eq 'status code 429|Too Many Requests|Connection reset|Read timed out|Could not GET' "$log"; then
            echo "::warning title=$TITLE gradle $what::a repository refused or dropped a download (attempt $attempt): again in $((attempt * 60)) s"
            sleep $((attempt * 60))
            continue
        fi
        why=$(awk '/^\* What went wrong:/{on=1} /^\* Try:/{on=0} on' "$log" | head -c 3500)
        [ -n "$why" ] || why=$(grep -E 'FAILED|error:|Error' "$log" | tail -30 | head -c 3500)
        why=${why//'%'/'%25'}
        why=${why//$'\r'/'%0D'}
        why=${why//$'\n'/'%0A'}
        echo "::error title=$TITLE gradle $what::$why"
        rm -f "$log"
        return "$status"
    done
}

# The helper's JVM tests; a failure annotated per test (the HTML report and
# the job log may be out of reach).
if ! gradle_do tests ":$NAME:testDebugUnitTest"; then
    python3 -I - "android/$NAME/build/test-results/testDebugUnitTest" "$TITLE" <<'PY' || true
import glob, os, sys, xml.etree.ElementTree as ET
n = 0
for f in sorted(glob.glob(os.path.join(sys.argv[1], "*.xml"))):
    for tc in ET.parse(f).getroot().iter("testcase"):
        for bad in list(tc.findall("failure")) + list(tc.findall("error")):
            n += 1
            if n > 40:
                continue
            text = (bad.get("message") or "") + "\n" + (bad.text or "")
            text = "\n".join(text.strip().splitlines()[:25])[:3500]
            text = text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
            print(f"::error title=test {tc.get('classname','')}.{tc.get('name','')}::{text}")
print(f"::notice title={sys.argv[2]} failing tests::{n}")
PY
    exit 1
fi

mkdir -p "$OUT"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
for round in 1 2; do
    gradle_do "release, round $round" ":$NAME:clean" ":$NAME:assembleRelease"
    APK=$(find "android/$NAME/build/outputs/apk/release" -name '*.apk' -print -quit)
    if [ -z "$APK" ]; then
        echo "::error title=$TITLE::no release APK of :$NAME was built"
        ls -R "android/$NAME/build/outputs" || true
        exit 1
    fi
    cp "$APK" "$TMP/round-$round.apk"
    python3 -I scripts/ci/helper_jar.py "$APK" "$TMP/round-$round.jar"
done
FIRST=$(sha256sum "$TMP/round-1.jar" | cut -d' ' -f1)
SECOND=$(sha256sum "$TMP/round-2.jar" | cut -d' ' -f1)
if [ "$FIRST" != "$SECOND" ]; then
    echo "::error title=$TITLE::not reproducible: $FIRST, then $SECOND"
    # (what differs: each APK's and jar's entries with size, CRC and
    # SHA-256, and in a dex the first differing offset and its section)
    python3 -I scripts/ci/helper_diff.py "$TITLE" "$TMP/round-1.apk" "$TMP/round-2.apk" "$TMP/round-1.jar" "$TMP/round-2.jar" || true
    exit 1
fi
JAR="$OUT/$TITLE-$VERSION.jar"
cp "$TMP/round-1.jar" "$JAR"
ls -l "$JAR"
echo "$FIRST  $(basename "$JAR")"
echo "::notice title=$TITLE::sha256 $FIRST  $(basename "$JAR") (built twice from clean, the same bytes)"
