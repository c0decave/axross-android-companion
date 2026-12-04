#!/usr/bin/env python3
"""scripts/sign_release.py's SHA256SUMS rules, without a key or the
cryptography package (build.sh runs it in CI; the signing itself is in
`sign_release.py self-test`, on the maintainer's machine):

- the first line is exactly `# axross-android-companion X.Y.Z`, the only
  comment - axross-android-buddy and axross refuse a companion SHA256SUMS
  without it;
- every other line is `<sha256>  <name>`, each name once.

    python3 -I scripts/ci/test_sign_release.py
"""
import importlib.util
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
spec = importlib.util.spec_from_file_location("sign_release", ROOT / "scripts" / "sign_release.py")
sign = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sign)

A, B = b"a" * 64, b"b" * 64
GOOD = (b"# axross-android-companion 0.3.0\n"
        + b"%s  axross-android-companion-0.3.0.apk\n" % A
        + b"%s  axross-adb-audio-0.3.0.jar\n" % B)
BODY = GOOD.split(b"\n", 1)[1]


def refused(sums):
    try:
        sign.check_sums(sums)
    except SystemExit:
        return True
    return False


failures = []
if sign.sums_version(GOOD) != "0.3.0":
    failures.append("the version line is not read")
if sorted(sign.check_sums(GOOD)) != ["axross-adb-audio-0.3.0.jar", "axross-android-companion-0.3.0.apk"]:
    failures.append("the files are not listed")
for what, sums in [
    ("no version line", BODY),
    ("the version line not first", BODY + b"# axross-android-companion 0.3.0\n"),
    ("two version lines", GOOD + b"# axross-android-companion 0.3.1\n"),
    ("another comment", GOOD + b"# a note\n"),
    ("another project's line", b"# axross-release 0.3.0\n" + BODY),
    ("a version that is no version", b"# axross-android-companion 0.3\n" + BODY),
    ("a name twice", GOOD + b"%s  axross-adb-audio-0.3.0.jar\n" % A),
]:
    if not refused(sums):
        failures.append(f"{what} passed")
for f in failures:
    print(f"::error title=sign_release.py::{f}")
if failures:
    sys.exit(1)
print("sign_release.py: SHA256SUMS rules hold")
