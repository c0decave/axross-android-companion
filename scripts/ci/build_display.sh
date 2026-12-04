#!/usr/bin/env bash
# axross-adb-display's release jar (docs/ADB-DISPLAY.md), reproducibly:
#
#   bash scripts/ci/build_display.sh [OUTDIR]      (default: build/display)
#
# The steps are scripts/ci/build_helper.sh's, shared by every ADB helper.
set -euo pipefail
exec bash "$(dirname "$0")/build_helper.sh" display "$@"
