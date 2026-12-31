#!/usr/bin/env bash
# axross-adb-clipboard's release jar (docs/ADB-CLIPBOARD.md), reproducibly:
#
#   bash scripts/ci/build_clipboard.sh [OUTDIR]      (default: build/clipboard)
#
# The steps are scripts/ci/build_helper.sh's, shared by every ADB helper.
set -euo pipefail
exec bash "$(dirname "$0")/build_helper.sh" clipboard "$@"
