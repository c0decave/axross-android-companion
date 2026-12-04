#!/usr/bin/env bash
# axross-adb-audio's release jar (docs/ADB-AUDIO.md), reproducibly:
#
#   bash scripts/ci/build_audio.sh [OUTDIR]      (default: build/audio)
#
# The steps are scripts/ci/build_helper.sh's, shared by every ADB helper.
set -euo pipefail
exec bash "$(dirname "$0")/build_helper.sh" audio "$@"
