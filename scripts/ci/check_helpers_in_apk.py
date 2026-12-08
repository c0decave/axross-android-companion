#!/usr/bin/env python3
"""The ADB helpers inside the companion's APK (docs/HELPERS-IN-APK.md), checked.

    python3 -I scripts/ci/check_helpers_in_apk.py [FILE.apk|FILE.jar ...]

Always, from the sources:

- android/app/build.gradle.kts compiles each helper's sources into the app
  (audio, mirror, display) and keeps minify off (R8 would drop classes
  nothing in the app calls);
- the helpers' manifests declare no component and no permission (they are
  not merged into the app; this keeps it so should that change).

For each APK or jar given, from its compiled dex - what each class's code
actually refers to (scripts/ci/dexrefs.py), not names in the sources:

- no helper class (io.github.c0decave.axross.{audio,mirror,display})
  refers to a network API: java.net, javax.net, java.nio.channels, or
  android.net other than the local sockets (LocalSocket,
  LocalServerSocket, LocalSocketAddress, Credentials) - neither as a type,
  a method or field of one, nor as a string (reflection);
- no helper class starts a process (ProcessBuilder, Runtime.exec, or
  their names as strings) except the two that must, each for one command:
  mirror's AppDisplay (`am start` of the app on its own display) and
  display's Main (its guard, `app_process` again);
- no class outside the helper packages - the app's own - refers to a
  helper's type, method or field, or names a helper package in a string:
  the app never runs the helpers;
- an APK has each helper's entry class (display's Guard too), and a
  notice says its size and its dex entries' (and the jars' given).

Exits 1 with one line per finding (each also an error annotation).
"""
import re
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import dexrefs  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent.parent
ANDROID = ROOT / "android"
HELPERS = ("audio", "mirror", "display")
PACKAGE = "io/github/c0decave/axross/"
HELPER_PREFIXES = tuple(f"L{PACKAGE}{h}/" for h in HELPERS)
ENTRY = {
    "audio": ["Main"],
    "mirror": ["Main"],
    "display": ["Main", "Guard"],
}
NETWORK_TYPES = ("Ljava/net/", "Ljavax/net/", "Ljava/nio/channels/", "Landroid/net/")
LOCAL_SOCKETS = {
    "Landroid/net/LocalSocket;",
    "Landroid/net/LocalServerSocket;",
    "Landroid/net/LocalSocketAddress;",
    "Landroid/net/LocalSocketAddress$Namespace;",
    "Landroid/net/Credentials;",
}
NETWORK_STRINGS = re.compile(r"java[./]net[./]|javax[./]net[./]|java[./]nio[./]channels|android[./]net[./](?!Local|Credentials)")
PROCESS_STRINGS = re.compile(r"ProcessBuilder|java[./]lang[./]Runtime|\bexec\b")
# the classes that start a process, each for its one command (with their
# inner and synthetic classes: `<name>$...`)
PROCESS_ALLOWED = (f"L{PACKAGE}mirror/AppDisplay", f"L{PACKAGE}display/Main")
HELPER_NAMES = re.compile(r"io[./]github[./]c0decave[./]axross[./](audio|mirror|display)\b")


def annotate(msg):
    print(f"::error title=check_helpers_in_apk::{msg}")


def check_sources():
    bad = []
    gradle = (ANDROID / "app" / "build.gradle.kts").read_text(encoding="utf-8")
    for h in HELPERS:
        if f'"{h}/src/main/java"' not in gradle:
            bad.append(f"android/app/build.gradle.kts: the {h} helper's sources are not in the app's source set")
    if not re.search(r"isMinifyEnabled\s*=\s*false", gradle) or re.search(r"isMinifyEnabled\s*=\s*true", gradle):
        bad.append("android/app/build.gradle.kts: minify must stay off (R8 would drop the helpers)")
    for h in HELPERS:
        manifest = (ANDROID / h / "src" / "main" / "AndroidManifest.xml").read_text(encoding="utf-8")
        body = re.sub(r"<!--.*?-->", "", manifest, flags=re.S)
        for tag in ("uses-permission", "permission", "activity", "service", "receiver", "provider"):
            if re.search(r"<" + tag + r"\b", body):
                bad.append(f"android/{h}/src/main/AndroidManifest.xml: a <{tag}> (a helper has none)")
    return bad


def is_helper(cls):
    return cls.startswith(HELPER_PREFIXES)


def may_start_processes(cls):
    return any(cls == p + ";" or cls.startswith(p + "$") for p in PROCESS_ALLOWED)


def check_classes(where, classes):
    bad = []
    for cls, r in sorted(classes.items()):
        owners = r.types | {m.split("->", 1)[0] for m in r.members}
        if is_helper(cls):
            for t in sorted(owners):
                if t.startswith(NETWORK_TYPES) and t not in LOCAL_SOCKETS:
                    bad.append(f"{where}: {cls} refers to the network API {t}")
            for s in sorted(r.strings):
                if NETWORK_STRINGS.search(s):
                    bad.append(f"{where}: {cls} names a network API in a string: {s[:80]!r}")
            if not may_start_processes(cls):
                if any(t.startswith("Ljava/lang/ProcessBuilder") for t in owners) or any(
                        m.startswith("Ljava/lang/Runtime;->exec") for m in r.members):
                    bad.append(f"{where}: {cls} starts a process (only {', '.join(PROCESS_ALLOWED)} may)")
                for s in sorted(r.strings):
                    if PROCESS_STRINGS.search(s):
                        bad.append(f"{where}: {cls} names a process API in a string: {s[:80]!r}")
        else:
            for t in sorted(owners):
                if is_helper(t):
                    bad.append(f"{where}: the app's {cls} refers to the helper's {t} - the app never runs the helpers")
            for s in sorted(r.strings):
                if HELPER_NAMES.search(s):
                    bad.append(f"{where}: the app's {cls} names a helper package in a string: {s[:80]!r}")
    return bad


def check_file(path, jars):
    bad = []
    try:
        classes = dexrefs.classes_of(path)
    except (ValueError, OSError, zipfile.BadZipFile) as e:
        return [f"{path}: its dex could not be read: {e}"]
    name = Path(path).name
    bad += check_classes(name, classes)
    helpers = sum(1 for c in classes if is_helper(c))
    if path.endswith(".apk"):
        for h in HELPERS:
            for cls in ENTRY[h]:
                if f"L{PACKAGE}{h}/{cls};" not in classes:
                    bad.append(f"{name}: no io.github.c0decave.axross.{h}.{cls} in its dex")
        with zipfile.ZipFile(path) as z:
            dex = [i for i in z.infolist() if re.fullmatch(r"classes\d*\.dex", i.filename)]
        parts = [f"{name} {Path(path).stat().st_size} bytes, {len(classes)} classes ({helpers} of the helpers)"]
        parts += [f"{i.filename} {i.file_size} bytes ({i.compress_size} in the APK)" for i in dex]
        parts += [f"{Path(j).name} {Path(j).stat().st_size} bytes" for j in jars if Path(j).is_file()]
        print(f"::notice title=helpers in the APK ({name})::" + "%0A".join(parts))
    else:
        if helpers != len(classes):
            others = sorted(c for c in classes if not is_helper(c))[:5]
            bad.append(f"{name}: classes that are no helper's: {others}")
    print(f"{name}: {len(classes)} classes read, {helpers} of the helpers")
    return bad


def main(argv):
    bad = check_sources()
    jars = [a for a in argv if a.endswith(".jar")]
    for f in argv:
        if not Path(f).is_file():
            bad.append(f"{f}: missing")
            continue
        bad += check_file(f, jars)
    for b in bad:
        print(b)
        annotate(b)
    if not bad:
        print("helpers in the APK: ok")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
