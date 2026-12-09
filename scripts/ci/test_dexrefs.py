#!/usr/bin/env python3
"""scripts/ci/dexrefs.py and check_helpers_in_apk.py against crafted dex
files - what d8 never writes but a tampered build step could:

    python3 -I scripts/ci/test_dexrefs.py

Each case builds a small dex (a header, the string, type, field and method
tables, class definitions, code) and checks that the reader sees it and
that the helpers' rules refuse what they must - and take what the helpers
really do. Exits 1 on the first case that does not hold.
"""
import os
import warnings
import struct
import sys
import tempfile
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_helpers_in_apk as chk  # noqa: E402
import dexrefs  # noqa: E402

P = "Lio/github/c0decave/axross/"


def uleb(n):
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def build(classes):
    """A dex of *classes*: [(descriptor, [(method name, flags, [units])])].
    A unit that is a tuple ("method", "Lc;", "name"), ("type", "Lt;"),
    ("string", "s") or ("field", "Lc;", "Lt;", "name") is the index of
    that item (16 bits); the opcode comes before it as a plain unit."""
    strings, types, methods, fields = set(), set(), set(), set()
    for cls, ms in classes:
        types.add(cls)
        types.add("Ljava/lang/Object;")
        for name, _flags, units in ms:
            methods.add((cls, name))
            for u in units or ():
                if isinstance(u, tuple):
                    if u[0] == "method":
                        methods.add((u[1], u[2]))
                    elif u[0] == "type":
                        types.add(u[1])
                    elif u[0] == "string":
                        strings.add(u[1])
                    elif u[0] == "field":
                        fields.add((u[1], u[2], u[3]))
    for c, _ in methods:
        types.add(c)
    for c, t, _ in fields:
        types.update((c, t))
    strings |= types | {m for _, m in methods} | {n for _, _, n in fields} | {"V"}
    strings = sorted(strings)
    types = sorted(types)
    methods = sorted(methods)
    fields = sorted(fields)
    si = {s: i for i, s in enumerate(strings)}
    ti = {t: i for i, t in enumerate(types)}
    mi = {m: i for i, m in enumerate(methods)}
    fi = {f: i for i, f in enumerate(fields)}

    def unit(u):
        if not isinstance(u, tuple):
            return u
        if u[0] == "method":
            return mi[(u[1], u[2])]
        if u[0] == "type":
            return ti[u[1]]
        if u[0] == "string":
            return si[u[1]]
        return fi[(u[1], u[2], u[3])]

    off = 0x70
    off_strings = off
    off += 4 * len(strings)
    off_types = off
    off += 4 * len(types)
    off_protos = off
    off += 12
    off_fields = off
    off += 8 * len(fields)
    off_methods = off
    off += 8 * len(methods)
    off_classes = off
    off += 32 * len(classes)
    data = bytearray()
    string_offs = []
    for s in strings:
        string_offs.append(off + len(data))
        data += uleb(len(s)) + s.encode() + b"\0"
    while len(data) % 4:
        data.append(0)
    class_data_offs = []
    for cls, ms in classes:
        code_offs = []
        for _name, _flags, units in ms:
            if units is None:
                code_offs.append(0)
                continue
            while (off + len(data)) % 4:
                data.append(0)
            code_offs.append(off + len(data))
            insns = [unit(u) for u in units]
            data += struct.pack("<HHHHII", 4, 0, 2, 0, 0, len(insns))
            data += b"".join(struct.pack("<H", u) for u in insns)
        class_data_offs.append(off + len(data))
        order = sorted(range(len(ms)), key=lambda k: mi[(cls, ms[k][0])])
        data += uleb(0) + uleb(0) + uleb(len(ms)) + uleb(0)
        last = 0
        for k in order:
            idx = mi[(cls, ms[k][0])]
            data += uleb(idx - last) + uleb(ms[k][1]) + uleb(code_offs[k])
            last = idx
    head = bytearray(0x70)
    head[0:8] = b"dex\n035\0"
    struct.pack_into("<12I", head, 0x38, len(strings), off_strings, len(types), off_types,
                     1, off_protos, len(fields), off_fields if fields else 0,
                     len(methods), off_methods, len(classes), off_classes)
    tables = bytearray()
    tables += b"".join(struct.pack("<I", o) for o in string_offs)
    tables += b"".join(struct.pack("<I", si[t]) for t in types)
    tables += struct.pack("<III", si["V"], ti["Ljava/lang/Object;"], 0)
    tables += b"".join(struct.pack("<HHI", ti[c], ti[t], si[n]) for c, t, n in fields)
    tables += b"".join(struct.pack("<HHI", ti[c], 0, si[n]) for c, n in methods)
    for (cls, _), cd in zip(classes, class_data_offs):
        tables += struct.pack("<8I", ti[cls], 1, ti["Ljava/lang/Object;"], 0,
                              0xFFFFFFFF, 0, cd, 0)
    return bytes(head + tables + data)


RET = 0x0E  # return-void


def invoke(cls, name):
    return [0x71, ("method", cls, name), 0, RET]  # invoke-static


def apk(*dexes, extra=()):
    fd, path = tempfile.mkstemp(suffix=".apk")
    os.close(fd)
    with zipfile.ZipFile(path, "w") as z:
        for k, d in enumerate(dexes):
            z.writestr("classes.dex" if k == 0 else f"classes{k + 1}.dex", d)
        for name, d in extra:
            z.writestr(name, d)
    return path


def findings(classes):
    return chk.check_classes("t", dexrefs.Dex(build(classes)).classes())


FAILED = []


def case(name, cond, detail=""):
    print(("ok   " if cond else "FAIL ") + name + (f": {detail}" if not cond and detail else ""))
    if not cond:
        FAILED.append(name)


def refused(name, classes, word):
    f = findings(classes)
    case(name, any(word in x for x in f), f"findings {f}")


def main():
    warnings.simplefilter("ignore", UserWarning)  # (the archive with an entry twice, on purpose)
    benign = [(P + "mirror/Main;", [("main", 9, invoke("Landroid/util/Log;", "d"))])]
    case("a benign helper class", findings(benign) == [], findings(benign))
    # the reader: what an instruction names is attributed, per method too
    c = dexrefs.Dex(build(benign)).classes()[P + "mirror/Main;"]
    case("a call is attributed", "Landroid/util/Log;->d" in c.members
         and "Landroid/util/Log;->d" in c.methods["main"].members)
    # N1: a class twice - in two dex files, and in one
    evil = [(P + "mirror/Main;", [("main", 9, invoke("Ljava/net/Socket;", "connect"))])]
    a = apk(build(evil), build(benign))
    try:
        dexrefs.classes_of(a)
        case("a class in two dex files is refused", False)
    except ValueError as e:
        case("a class in two dex files is refused", "twice" in str(e))
    a2 = apk(build(benign), extra=[("classes.dex", build(evil))])
    try:
        dexrefs.classes_of(a2)
        case("a dex entry named twice is refused", False)
    except ValueError as e:
        case("a dex entry named twice is refused", "twice" in str(e))
    for p in (a, a2):
        os.unlink(p)
    case("ART's order of the dex files",
         sorted(["classes10.dex", "classes2.dex", "classes.dex"], key=dexrefs._dex_number)
         == ["classes.dex", "classes2.dex", "classes10.dex"])
    # N2: method handles, call sites, invoke-polymorphic; unused opcodes
    for op, word in ((0xFE, "const-method-handle"), (0xFC, "invoke-custom"),
                     (0xFA, "invoke-polymorphic"), (0xFF, "const-method-type")):
        units = {0xFE: [0xFE, 0, RET], 0xFF: [0xFF, 0, RET], 0xFC: [0xFC, 0, 0, RET],
                 0xFA: [0xFA, ("method", "Ljava/lang/invoke/MethodHandle;", "invokeExact"), 0, 0, RET]}[op]
        refused(f"{word} in a helper class", [(P + "audio/X;", [("m", 1, units)])], word)
    try:
        dexrefs.Dex(build([(P + "audio/X;", [("m", 1, [0x73, RET])])])).classes()
        case("an unused opcode is refused", False)
    except ValueError as e:
        case("an unused opcode is refused", "unused opcode" in str(e))
    # N3: process, native code, class loading, network by system services
    refused("Os.execve", [(P + "audio/X;", [("m", 1, invoke("Landroid/system/Os;", "execve"))])],
            "starts a process")
    refused("Runtime.exec", [(P + "audio/X;", [("m", 1, invoke("Ljava/lang/Runtime;", "exec"))])],
            "starts a process")
    refused("ProcessBuilder in another method of an allowed class",
            [(P + "mirror/AppDisplay;", [("other", 1, invoke("Ljava/lang/ProcessBuilder;", "start"))])],
            "starts a process")
    pb_ok = [(P + "mirror/AppDisplay;", [("launch", 1, invoke("Ljava/lang/ProcessBuilder;", "start"))]),
             (P + "display/Main;", [("startGuard", 1, invoke("Ljava/lang/ProcessBuilder;", "<init>"))])]
    case("ProcessBuilder where the helpers start their one command", findings(pb_ok) == [], findings(pb_ok))
    refused("System.loadLibrary", [(P + "audio/X;", [("m", 1, invoke("Ljava/lang/System;", "loadLibrary"))])],
            "native code")
    refused("Runtime.load", [(P + "audio/X;", [("m", 1, invoke("Ljava/lang/Runtime;", "load"))])],
            "native code")
    refused("a native method", [(P + "audio/X;", [("n", 0x100 | 1, None)])], "native method")
    refused("DexClassLoader", [(P + "audio/X;", [("m", 1, [0x22, ("type", "Ldalvik/system/DexClassLoader;"), RET])])],
            "loads code")
    refused("InMemoryDexClassLoader", [(P + "audio/X;", [("m", 1, invoke("Ldalvik/system/InMemoryDexClassLoader;", "<init>"))])],
            "loads code")
    refused("DownloadManager", [(P + "audio/X;", [("m", 1, invoke("Landroid/app/DownloadManager;", "enqueue"))])],
            "network")
    refused("MediaPlayer.setDataSource", [(P + "audio/X;", [("m", 1, invoke("Landroid/media/MediaPlayer;", "setDataSource"))])],
            "network")
    refused("a URL string", [(P + "audio/X;", [("m", 1, [0x1A, ("string", "https://example.org/x"), RET])])],
            "network")
    refused("java.net", [(P + "audio/X;", [("m", 1, invoke("Ljava/net/Socket;", "<init>"))])], "network")
    # display's Power: the reflective load of the system's android_servers
    power = [(P + "display/Power;", [("displayControl", 1, [0x1A, ("string", "loadLibrary0"), 0x1A,
                                                            ("string", "createClassLoader"), RET])])]
    case("Power.displayControl may name loadLibrary0", findings(power) == [], findings(power))
    refused("loadLibrary0 named elsewhere", [(P + "display/X;", [("m", 1, [0x1A, ("string", "loadLibrary0"), RET])])],
            "native code")
    refused("a class loader named elsewhere",
            [(P + "mirror/X;", [("m", 1, [0x1A, ("string", "dalvik.system.PathClassLoader"), RET])])],
            "native code")
    # the app never refers to a helper
    refused("the app calls a helper", [("Lio/github/c0decave/axross/companion/A;", [("m", 1, invoke(P + "display/Main;", "main"))])],
            "never runs the helpers")
    if FAILED:
        print(f"{len(FAILED)} case(s) failed: {FAILED}")
        for f in FAILED:
            print(f"::error title=test_dexrefs::{f}")
        return 1
    print("test_dexrefs: ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
