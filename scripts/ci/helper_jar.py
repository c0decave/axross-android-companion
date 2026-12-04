#!/usr/bin/env python3
"""The release jar of an app_process helper (axross-adb-audio; the fast
mode's axross-adb-mirror alike) from its module's APK.

    python3 -I scripts/ci/helper_jar.py APK OUT.jar

The jar is a zip with exactly one entry, classes.dex (the APK's, which
must be its only dex), written the same way every time: stored (not
compressed, so no zlib version matters), dated 1980-01-01 00:00, Unix
permissions 0644, no extra fields, no comment. Prints its SHA-256. Exits 1
when the APK is not as expected.
"""
import hashlib
import os
import re
import sys
import zipfile

FIXED_TIME = (1980, 1, 1, 0, 0, 0)


def fail(message):
    print(f"helper_jar: {message}", file=sys.stderr)
    sys.exit(1)


def main():
    if len(sys.argv) != 3:
        fail("usage: helper_jar.py APK OUT.jar")
    apk, out = sys.argv[1], sys.argv[2]
    with zipfile.ZipFile(apk) as z:
        dexes = sorted(n for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n))
        if dexes != ["classes.dex"]:
            fail(f"expected exactly classes.dex in the APK, found {dexes}")
        dex = z.read("classes.dex")
    if not dex.startswith(b"dex\n"):
        fail("classes.dex is not a dex file")

    info = zipfile.ZipInfo("classes.dex", date_time=FIXED_TIME)
    info.compress_type = zipfile.ZIP_STORED
    info.create_system = 3  # Unix
    info.external_attr = (0o100644 & 0xFFFF) << 16
    tmp = out + ".tmp"
    with open(tmp, "wb") as f:
        with zipfile.ZipFile(f, "w") as z:
            z.writestr(info, dex)

    # what was written is what was meant
    with zipfile.ZipFile(tmp) as z:
        entries = z.infolist()
        if [e.filename for e in entries] != ["classes.dex"]:
            fail("the jar does not hold exactly classes.dex")
        e = entries[0]
        if e.extra or e.comment or e.date_time != FIXED_TIME or e.compress_type != zipfile.ZIP_STORED:
            fail("the jar's entry is not written as fixed")
        if z.read("classes.dex") != dex or z.comment:
            fail("the jar does not read back")
    os.replace(tmp, out)
    with open(out, "rb") as f:
        digest = hashlib.sha256(f.read()).hexdigest()
    print(f"{digest}  {os.path.basename(out)}")


if __name__ == "__main__":
    main()
