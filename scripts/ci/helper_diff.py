#!/usr/bin/env python3
"""What differs between two builds of an ADB helper (build_helper.sh, when
its two jars are not the same bytes), as annotations - the job log may be
out of reach:

    python3 -I scripts/ci/helper_diff.py TITLE A.apk B.apk A.jar B.jar
    python3 -I scripts/ci/helper_diff.py TITLE A.apk B.apk    (the companion's APK)

Per archive: every entry with its size, CRC and SHA-256 on both sides, the
ones that differ marked; in a differing .dex the first differing offset and
the map section it falls in.
"""
import hashlib
import struct
import sys
import zipfile

MAP_TYPES = {
    0x0000: "header", 0x0001: "string_ids", 0x0002: "type_ids", 0x0003: "proto_ids",
    0x0004: "field_ids", 0x0005: "method_ids", 0x0006: "class_defs", 0x0007: "call_site_ids",
    0x0008: "method_handles", 0x1000: "map_list", 0x1001: "type_list",
    0x1002: "annotation_set_ref_list", 0x1003: "annotation_set", 0x2000: "class_data",
    0x2001: "code", 0x2002: "string_data", 0x2003: "debug_info", 0x2004: "annotation",
    0x2005: "encoded_array", 0x2006: "annotations_directory", 0xF000: "hiddenapi_class_data",
}


def esc(text):
    return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def entries(path):
    out = {}
    with zipfile.ZipFile(path) as z:
        for i in z.infolist():
            data = z.read(i)
            out[i.filename] = (i.file_size, f"{i.CRC:08x}", hashlib.sha256(data).hexdigest(), data,
                               i.date_time, i.compress_type)
    return out


def dex_section(dex, offset):
    try:
        map_off = struct.unpack_from("<I", dex, 0x34)[0]
        (size,) = struct.unpack_from("<I", dex, map_off)
        items = []
        for k in range(size):
            t, _, _, off = struct.unpack_from("<HHII", dex, map_off + 4 + 12 * k)
            items.append((off, MAP_TYPES.get(t, f"type {t:#x}")))
        items.sort()
        name = "header"
        for off, n in items:
            if off <= offset:
                name = n
        return name
    except (struct.error, IndexError):
        return "?"


def compare(title, a, b):
    ea, eb = entries(a), entries(b)
    lines, notes = [], []
    for name in sorted(set(ea) | set(eb)):
        x, y = ea.get(name), eb.get(name)
        if x and y and x[2] == y[2] and x[4] == y[4] and x[5] == y[5]:
            lines.append(f"  same  {name} {x[0]} {x[1]}")
            continue
        fmt = lambda e: "absent" if e is None else f"{e[0]} B crc {e[1]} sha256 {e[2][:16]} {e[4]} m{e[5]}"
        lines.append(f"  DIFF  {name}: {fmt(x)} | {fmt(y)}")
        if x and y and name.endswith(".dex") and x[3] != y[3]:
            da, db = x[3], y[3]
            n = next((i for i in range(min(len(da), len(db))) if da[i] != db[i]), min(len(da), len(db)))
            notes.append(f"{name}: first difference at {n:#x} of {len(da)}/{len(db)} bytes, in "
                         f"{dex_section(da, n)}; {da[n:n+24].hex()} | {db[n:n+24].hex()}")
    kind = "jar" if a.endswith(".jar") else "apk"
    print(f"::error title={title} {kind}s differ::{esc(chr(10).join(lines[:120] + notes))}")


def main():
    # (TITLE A B: one pair - the companion's APK, build.sh)
    if len(sys.argv) == 4:
        compare(*sys.argv[1:4])
        return
    title, a_apk, b_apk, a_jar, b_jar = sys.argv[1:6]
    compare(title, a_apk, b_apk)
    compare(title, a_jar, b_jar)


if __name__ == "__main__":
    main()
