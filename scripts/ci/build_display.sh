#!/usr/bin/env bash
# axross-adb-display's release jar (docs/ADB-DISPLAY.md), reproducibly:
#
#   bash scripts/ci/build_display.sh [OUTDIR]      (default: build/display)
#
# - Main.VERSION must be android/gradle.properties' companion.version;
# - :display:assembleRelease from clean, twice; each time the APK's
#   classes.dex becomes a jar (scripts/ci/helper_jar.py: one entry, stored,
#   fixed date and permissions); the two jars must be the same bytes, or the
#   build fails;
# - OUTDIR/axross-adb-display-<version>.jar, its SHA-256 printed (and as a
#   notice annotation: logs may be out of reach).
#
# build.sh (ci.yml) and release.yml call it; changing it needs no change of
# the workflows.
set -euo pipefail
trap 'echo "::error title=build_display.sh::line $LINENO: $BASH_COMMAND (exit $?)"' ERR

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT"
OUT=${1:-build/display}
GRADLE=(gradle --no-daemon -p android)

VERSION=$(sed -n 's/^companion\.version=//p' android/gradle.properties | head -1)
MAIN=android/display/src/main/java/io/github/c0decave/axross/display/Main.java
CONSTANT=$(sed -n -E 's/^.*static final String VERSION = "([^"]+)";.*$/\1/p' "$MAIN" | head -1)
if [ -z "$VERSION" ] || [ "$CONSTANT" != "$VERSION" ]; then
    echo "::error title=axross-adb-display::Main.VERSION is '$CONSTANT', companion.version is '$VERSION'"
    exit 1
fi

mkdir -p "$OUT"
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
for round in 1 2; do
    "${GRADLE[@]}" :display:clean :display:assembleRelease
    APK=$(find android/display/build/outputs/apk/release -name '*.apk' -print -quit)
    if [ -z "$APK" ]; then
        echo "::error title=axross-adb-display::no release APK of :display was built"
        ls -R android/display/build/outputs || true
        exit 1
    fi
    python3 -I scripts/ci/helper_jar.py "$APK" "$TMP/round-$round.jar"
done
FIRST=$(sha256sum "$TMP/round-1.jar" | cut -d' ' -f1)
SECOND=$(sha256sum "$TMP/round-2.jar" | cut -d' ' -f1)
if [ "$FIRST" != "$SECOND" ]; then
    echo "::error title=axross-adb-display::not reproducible: $FIRST, then $SECOND"
    exit 1
fi
JAR="$OUT/axross-adb-display-$VERSION.jar"
cp "$TMP/round-1.jar" "$JAR"
ls -l "$JAR"
echo "$FIRST  $(basename "$JAR")"
echo "::notice title=axross-adb-display::sha256 $FIRST  $(basename "$JAR") (built twice from clean, the same bytes)"
