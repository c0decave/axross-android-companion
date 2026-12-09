#!/usr/bin/env python3
"""What each class of a dex file refers to - read from the bytecode itself.

    python3 -I scripts/ci/dexrefs.py FILE.dex|FILE.apk|FILE.jar [CLASS-PREFIX]

A small reader of the dex format (source.android.com/docs/core/runtime/dex-
format), standard library only: the string, type, field and method tables,
each class definition (its superclass, interfaces, fields) and the code of
each of its methods, instruction by instruction - every type, field, method
and string an instruction names is attributed to the class whose code it is.
What scripts/ci/check_helpers_in_apk.py checks the ADB helpers and the app
with (no name in the sources needed: what is compiled is what is checked).

As a program it prints, per class (optionally only those whose descriptor
starts with CLASS-PREFIX, e.g. Lio/github/c0decave/axross/audio/), the
types and methods it refers to.
"""
import struct
import sys
import zipfile

# Instruction length in 16-bit code units and what its index names, per
# opcode (dex-format "Dalvik bytecode"; 0x3e-0x43, 0x73, 0x79-0x7a and
# 0xe3-0xf9 are unused: one unit).
_LEN = [1] * 256
_REF = [None] * 256


def _set(ops, length, ref=None):
    for op in ops:
        _LEN[op] = length
        _REF[op] = ref


_set([0x02, 0x05, 0x08], 2)
_set([0x03, 0x06, 0x09], 3)
_set([0x13, 0x15, 0x16, 0x19], 2)
_set([0x14, 0x17], 3)
_set([0x18], 5)
_set([0x1a], 2, "string")
_set([0x1b], 3, "string32")
_set([0x1c, 0x1f, 0x20, 0x22, 0x23], 2, "type")
_set([0x24, 0x25], 3, "type")
_set([0x26, 0x2b, 0x2c, 0x2a], 3)
_set([0x29], 2)
_set(range(0x2d, 0x3e), 2)
_set(range(0x44, 0x52), 2)
_set(range(0x52, 0x6e), 2, "field")
_set(range(0x6e, 0x73), 3, "method")
_set(range(0x74, 0x79), 3, "method")
_set(range(0x90, 0xb0), 2)
_set(range(0xd0, 0xe3), 2)
_set([0xfa, 0xfb], 4, "method")
_set([0xfc, 0xfd], 3)
_set([0xfe], 2)
_set([0xff], 2)
# Opcodes no dex file may hold (unused in every dex version; 0xe3-0xf9 were
# the old odex-only ones): refused, not read as one unit.
_UNUSED = set(range(0x3E, 0x44)) | {0x73, 0x79, 0x7A} | set(range(0xE3, 0xFA))
# invoke-polymorphic, invoke-custom, const-method-handle, const-method-type:
# what they reach goes through the method-handle, call-site and proto
# tables - recorded (References.special) so a check can refuse them.
_SPECIAL = {0xFA: "invoke-polymorphic", 0xFB: "invoke-polymorphic/range",
            0xFC: "invoke-custom", 0xFD: "invoke-custom/range",
            0xFE: "const-method-handle", 0xFF: "const-method-type"}
ACC_NATIVE = 0x100


def _uleb(b, i):
    result = shift = 0
    while True:
        byte = b[i]
        i += 1
        result |= (byte & 0x7F) << shift
        if byte < 0x80:
            return result, i
        shift += 7


class Dex:
    """One dex file's tables and its classes' references."""

    def __init__(self, data):
        if data[:4] != b"dex\n":
            raise ValueError("not a dex file")
        self.b = data
        u32 = lambda off: struct.unpack_from("<I", data, off)[0]
        (self.n_strings, self.off_strings, self.n_types, self.off_types,
         self.n_protos, self.off_protos, self.n_fields, self.off_fields,
         self.n_methods, self.off_methods, self.n_classes, self.off_classes) = (
            u32(0x38 + 4 * k) for k in range(12))
        self._strings = {}

    def string(self, idx):
        if idx not in self._strings:
            off = struct.unpack_from("<I", self.b, self.off_strings + 4 * idx)[0]
            _, i = _uleb(self.b, off)
            end = self.b.index(b"\0", i)
            self._strings[idx] = self.b[i:end].decode("utf-8", "replace")
        return self._strings[idx]

    def type(self, idx):
        return self.string(struct.unpack_from("<I", self.b, self.off_types + 4 * idx)[0])

    def field(self, idx):
        cls, typ, name = struct.unpack_from("<HHI", self.b, self.off_fields + 8 * idx)
        return self.type(cls), self.type(typ), self.string(name)

    def method(self, idx):
        cls, _proto, name = struct.unpack_from("<HHI", self.b, self.off_methods + 8 * idx)
        return self.type(cls), self.string(name)

    def classes(self):
        """{class descriptor: References}."""
        out = {}
        for k in range(self.n_classes):
            (cls, _flags, sup, ifs, _src, _ann, data_off, _static) = struct.unpack_from(
                "<8I", self.b, self.off_classes + 32 * k)
            r = References()
            name = self.type(cls)
            if name in out:
                # (ART takes the first definition, a check might read the
                # other: refused)
                raise ValueError(f"the class {name} is defined twice in one dex file")
            if sup != 0xFFFFFFFF:
                r.types.add(self.type(sup))
            if ifs:
                n = struct.unpack_from("<I", self.b, ifs)[0]
                for j in range(n):
                    r.types.add(self.type(struct.unpack_from("<H", self.b, ifs + 4 + 2 * j)[0]))
            r.declared = set(r.types)
            if data_off:
                self._class_data(data_off, r)
            out[name] = r
        return out

    def _class_data(self, off, r):
        b = self.b
        sizes = []
        i = off
        for _ in range(4):
            n, i = _uleb(b, i)
            sizes.append(n)
        for count in sizes[:2]:
            idx = 0
            for _ in range(count):
                d, i = _uleb(b, i)
                _, i = _uleb(b, i)
                idx += d
                cls, typ, _name = self.field(idx)
                r.types.update((cls, typ))
                r.declared.update((cls, typ))
        for count in sizes[2:]:
            idx = 0
            for _ in range(count):
                d, i = _uleb(b, i)
                flags, i = _uleb(b, i)
                code, i = _uleb(b, i)
                idx += d
                _cls, mname = self.method(idx)
                if flags & ACC_NATIVE:
                    r.native.add(mname)
                m = r.method(mname)
                if code:
                    self._code(code, (r, m))

    def _code(self, off, rs):
        """The code item at *off*: what it refers to, into each of *rs*."""
        b = self.b
        n_units = struct.unpack_from("<I", b, off + 12)[0]
        base = off + 16
        pc = 0
        while pc < n_units:
            unit = struct.unpack_from("<H", b, base + 2 * pc)[0]
            op = unit & 0xFF
            if op == 0x00 and unit in (0x0100, 0x0200, 0x0300):
                # (the data of a switch or an array, not an instruction)
                if unit == 0x0100:
                    size = struct.unpack_from("<H", b, base + 2 * pc + 2)[0]
                    pc += 4 + size * 2
                elif unit == 0x0200:
                    size = struct.unpack_from("<H", b, base + 2 * pc + 2)[0]
                    pc += 2 + size * 4
                else:
                    width, size = struct.unpack_from("<HI", b, base + 2 * pc + 2)
                    pc += 4 + (size * width + 1) // 2
                continue
            if op in _UNUSED:
                raise ValueError(f"code at {off:#x}: an unused opcode {op:#04x} at unit {pc}")
            if op in _SPECIAL:
                for r in rs:
                    r.special.add(_SPECIAL[op])
            ref = _REF[op]
            if ref:
                if ref == "string32":
                    idx = struct.unpack_from("<I", b, base + 2 * pc + 2)[0]
                else:
                    idx = struct.unpack_from("<H", b, base + 2 * pc + 2)[0]
                for r in rs:
                    if ref in ("string", "string32"):
                        r.strings.add(self.string(idx))
                    elif ref == "type":
                        r.types.add(self.type(idx))
                    elif ref == "field":
                        cls, typ, name = self.field(idx)
                        r.types.update((cls, typ))
                        r.members.add(f"{cls}->{name}")
                    elif ref == "method":
                        cls, name = self.method(idx)
                        r.types.add(cls)
                        r.members.add(f"{cls}->{name}")
            pc += _LEN[op]
        if pc != n_units:
            # (an instruction read with a wrong length: refuse rather than
            # miss what the rest refers to)
            raise ValueError(f"code at {off:#x}: read {pc} units of {n_units}")


class References:
    """What one class (or one of its methods) refers to: type descriptors,
    `Lclass;->member` names, string constants, the special opcodes it uses
    (invoke-polymorphic, invoke-custom, method handles and types); for a
    class also the types its declaration names (superclass, interfaces,
    fields), its native methods, and each method's own References."""

    def __init__(self):
        self.types = set()
        self.members = set()
        self.strings = set()
        self.special = set()
        self.declared = set()
        self.native = set()
        self.methods = {}

    def method(self, name):
        """The References of the method *name* (its overloads together)."""
        return self.methods.setdefault(name, References())


def _dex_number(name):
    """classes.dex 1, classesN.dex N (ART's order); None for another name."""
    if name == "classes.dex":
        return 1
    if name.startswith("classes") and name.endswith(".dex"):
        n = name[len("classes"):-len(".dex")]
        if n.isdigit() and not n.startswith("0") and int(n) >= 2:
            return int(n)
    return None


def dex_files(path):
    """(name, bytes) of every classes*.dex in an APK or jar, in ART's order
    (classes.dex, classes2.dex, ... classes10.dex), or the file itself. An
    archive with an entry name twice is refused."""
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as z:
            names = z.namelist()
            twice = sorted({n for n in names if names.count(n) > 1})
            if twice:
                raise ValueError(f"entries named twice: {twice}")
            dex = sorted((n for n in names if "/" not in n and _dex_number(n)), key=_dex_number)
            return [(n, z.read(n)) for n in dex]
    with open(path, "rb") as f:
        return [(path, f.read())]


def classes_of(path):
    """{class descriptor: References} over every dex file of *path*. A
    class defined in two of them is refused: ART loads the first, and a
    check must not read the other."""
    out = {}
    for name, data in dex_files(path):
        for cls, r in Dex(data).classes().items():
            if cls in out:
                raise ValueError(f"the class {cls} is defined twice ({name} and an earlier dex)")
            out[cls] = r
    return out


def main(argv):
    if not argv:
        print(__doc__)
        return 2
    prefix = argv[1] if len(argv) > 1 else ""
    for cls, r in sorted(classes_of(argv[0]).items()):
        if not cls.startswith(prefix):
            continue
        print(cls)
        for t in sorted(r.types):
            print("  type", t)
        for m in sorted(r.members):
            print("  ref ", m)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
