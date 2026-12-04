#!/usr/bin/env bash
# axross-adb-mirror's release jar (docs/ADB-MIRROR.md), reproducibly:
#
#   bash scripts/ci/build_mirror.sh [OUTDIR]      (default: build/mirror)
#
# - Main.VERSION must be android/gradle.properties' companion.version;
# - :mirror:testDebugUnitTest (the arguments, the wire's byte vectors, the
#   send queue, sizes and pointers), each failing test as an annotation;
# - :mirror:assembleRelease from clean, twice; each time the APK's
#   classes.dex becomes a jar (scripts/ci/helper_jar.py: one entry, stored,
#   fixed date and permissions); the two jars must be the same bytes, or the
#   build fails;
# - OUTDIR/axross-adb-mirror-<version>.jar, its SHA-256 printed (and as a
#   notice annotation: logs may be out of reach).
#
# build.sh (ci.yml) and release.yml call it; changing it needs no change of
# the workflows.
set -euo pipefail
trap 'echo "::error title=build_mirror.sh::line $LINENO: $BASH_COMMAND (exit $?)"' ERR

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT"
OUT=${1:-build/mirror}
GRADLE=(gradle --no-daemon -p android)

VERSION=$(sed -n 's/^companion\.version=//p' android/gradle.properties | head -1)
MAIN=android/mirror/src/main/java/io/github/c0decave/axross/mirror/Main.java
CONSTANT=$(sed -n -E 's/^.*static final String VERSION = "([^"]+)";.*$/\1/p' "$MAIN" | head -1)
if [ -z "$VERSION" ] || [ "$CONSTANT" != "$VERSION" ]; then
    echo "::error title=axross-adb-mirror::Main.VERSION is '$CONSTANT', companion.version is '$VERSION'"
    exit 1
fi

# The helper's JVM tests; a failure annotated per test (the HTML report and
# the job log may be out of reach).
if ! "${GRADLE[@]}" :mirror:testDebugUnitTest; then
    python3 -I - android/mirror/build/test-results/testDebugUnitTest <<'PY' || true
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
print(f"::notice title=axross-adb-mirror failing tests::{n}")
PY
    exit 1
fi

mkdir -p "$OUT"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
for round in 1 2; do
    "${GRADLE[@]}" :mirror:clean :mirror:assembleRelease
    APK=$(find android/mirror/build/outputs/apk/release -name '*.apk' -print -quit)
    if [ -z "$APK" ]; then
        echo "::error title=axross-adb-mirror::no release APK of :mirror was built"
        ls -R android/mirror/build/outputs || true
        exit 1
    fi
    python3 -I scripts/ci/helper_jar.py "$APK" "$TMP/round-$round.jar"
done
FIRST=$(sha256sum "$TMP/round-1.jar" | cut -d' ' -f1)
SECOND=$(sha256sum "$TMP/round-2.jar" | cut -d' ' -f1)
if [ "$FIRST" != "$SECOND" ]; then
    echo "::error title=axross-adb-mirror::not reproducible: $FIRST, then $SECOND"
    exit 1
fi
JAR="$OUT/axross-adb-mirror-$VERSION.jar"
cp "$TMP/round-1.jar" "$JAR"
ls -l "$JAR"
echo "$FIRST  $(basename "$JAR")"
echo "::notice title=axross-adb-mirror::sha256 $FIRST  $(basename "$JAR") (built twice from clean, the same bytes)"
