#!/usr/bin/env bash
# axross-adb-mirror's release jar (docs/ADB-MIRROR.md), reproducibly:
#
#   bash scripts/ci/build_mirror.sh [OUTDIR]      (default: build/mirror)
#
# The steps are scripts/ci/build_helper.sh's, shared by every ADB helper.
set -euo pipefail
exec bash "$(dirname "$0")/build_helper.sh" mirror "$@"
