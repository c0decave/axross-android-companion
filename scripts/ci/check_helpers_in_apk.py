#!/usr/bin/env python3
"""The ADB helpers inside the companion's APK (docs/HELPERS-IN-APK.md), checked.

    python3 -I scripts/ci/check_helpers_in_apk.py [FILE.apk|FILE.jar ...]

Always, from the sources:

- android/app/build.gradle.kts compiles each helper's sources into the app
  (audio, mirror, display, clipboard) and keeps minify off (R8 would drop classes
  nothing in the app calls);
- the helpers' manifests declare no component and no permission (they are
  not merged into the app; this keeps it so should that change).

For each APK or jar given, from its compiled dex - what each class's and
each method's code actually refers to (scripts/ci/dexrefs.py), not names in
the sources:

- no helper class (io.github.c0decave.axross.{audio,mirror,display,clipboard})
  refers to a network API: java.net, javax.net, java.nio.channels,
  android.net other than the local sockets, the platform's HTTP stacks,
  android.webkit, DownloadManager, a media source set by URL - as a type,
  a member, or a string (reflection, a URL);
- no helper method starts a process (ProcessBuilder, Runtime.exec,
  Os.exec*, or their names as strings) but the two that must, each for
  its one command: mirror's AppDisplay.launch (`am start` of the app on
  its own display) and display's Main.startGuard (its guard);
- no helper class loads code: System/Runtime load*, the dalvik.system
  class loaders and DexFile, a native method, their names as strings - but
  display's Power.displayControl (the system server's own class path and
  library, by reflection);
- no helper class uses invoke-polymorphic, invoke-custom, a method handle
  or a method type;
- no class outside the helper packages - the app's own - refers to a
  helper's type, method or field, or names a helper package in a string:
  the app never runs the helpers;
- no class is defined twice, no dex entry is named twice, no instruction
  is one no dex may hold (scripts/ci/dexrefs.py refuses them);
- an APK has each helper's entry class (display's Guard too), and a
  notice says its size and its dex entries' (and the jars' given).

A guard against accidents and casual tampering, not a sandbox: a class
name computed for Class.forName is out of any static check's sight.

Exits 1 with one line per finding (each also an error annotation).
"""
import re
import struct
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import dexrefs  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent.parent
ANDROID = ROOT / "android"
HELPERS = ("audio", "mirror", "display", "clipboard")
PACKAGE = "io/github/c0decave/axross/"
HELPER_PREFIXES = tuple(f"L{PACKAGE}{h}/" for h in HELPERS)
ENTRY = {
    "audio": ["Main"],
    "mirror": ["Main"],
    "display": ["Main", "Guard"],
    "clipboard": ["Main"],
}
NETWORK_TYPES = (
    "Ljava/net/", "Ljavax/net/", "Ljava/nio/channels/", "Landroid/net/",
    # (network through the platform: its HTTP stacks, a browser view, the
    # download service)
    "Lcom/android/okhttp/", "Lokhttp3/", "Landroid/webkit/", "Landroid/app/DownloadManager",
)
LOCAL_SOCKETS = {
    "Landroid/net/LocalSocket;",
    "Landroid/net/LocalServerSocket;",
    "Landroid/net/LocalSocketAddress;",
    "Landroid/net/LocalSocketAddress$Namespace;",
    "Landroid/net/Credentials;",
    # (a value type, no network: a clip's address, axross-adb-clipboard)
    "Landroid/net/Uri;",
}
# a media source given by a URL: the player or extractor fetches it
NETWORK_MEMBERS = (
    "Landroid/media/MediaPlayer;->setDataSource",
    "Landroid/media/MediaExtractor;->setDataSource",
    "Landroid/media/MediaMetadataRetriever;->setDataSource",
)
NETWORK_STRINGS = re.compile(
    r"java[./]net[./]|javax[./]net[./]|java[./]nio[./]channels|android[./]net[./](?!Local|Credentials|Uri\b)"
    r"|okhttp|android[./]webkit|DownloadManager|android\.intent\.action\.VIEW|\b(https?|ftp)://")
# starting a process: ProcessBuilder, Runtime.exec, Os.exec*
PROCESS_TYPES = ("Ljava/lang/ProcessBuilder",)
PROCESS_MEMBERS = ("Ljava/lang/Runtime;->exec", "Landroid/system/Os;->exec")
PROCESS_STRINGS = re.compile(r"ProcessBuilder|java[./]lang[./]Runtime|\bexec[a-z]*\b")
# the two methods that start a process, each its one command: mirror's
# AppDisplay.launch (`am start` of the app on its own display, its argv
# fixed but the checked package) and display's Main.startGuard (its guard,
# `app_process` again) - not their classes as a whole
PROCESS_ALLOWED = {
    (f"L{PACKAGE}mirror/AppDisplay;", "launch"),
    (f"L{PACKAGE}display/Main;", "startGuard"),
}
# native code and loaded code: System/Runtime load*, the dalvik class
# loaders and DexFile, native methods
NATIVE_MEMBERS = ("Ljava/lang/System;->load", "Ljava/lang/Runtime;->load")
LOADER_TYPES = ("Ldalvik/system/",)
NATIVE_STRINGS = re.compile(r"loadLibrary|\bload\b|dalvik[./]system|ClassLoader")
# display's Power.displayControl reaches the system server's DisplayControl
# through a class loader of SYSTEMSERVERCLASSPATH (ClassLoaderFactory) and
# Runtime.loadLibrary0("android_servers"), by reflection - the system's own
# classes and library, the way scrcpy turns the panel off on Android 14+
NATIVE_STRINGS_ALLOWED = {
    (f"L{PACKAGE}display/Power;", "displayControl", s)
    for s in ("loadLibrary0", "com.android.internal.os.ClassLoaderFactory", "createClassLoader")
}
HELPER_NAMES = re.compile(r"io[./]github[./]c0decave[./]axross[./](audio|mirror|display)\b")
# invoke-polymorphic, invoke-custom, method handles and method types: what
# they reach is not a plain reference - the helpers use none
SPECIAL_ALLOWED = set()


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


def owners(r):
    return r.types | {m.split("->", 1)[0] for m in r.members}


def check_helper(where, cls, r):
    bad = []
    for t in sorted(owners(r)):
        if t.startswith(NETWORK_TYPES) and t not in LOCAL_SOCKETS:
            bad.append(f"{where}: {cls} refers to the network API {t}")
        if t.startswith(LOADER_TYPES):
            bad.append(f"{where}: {cls} loads code ({t})")
    for m in sorted(r.members):
        if m.startswith(NETWORK_MEMBERS):
            bad.append(f"{where}: {cls} uses a network API ({m}: a URL source)")
        if m.startswith(NATIVE_MEMBERS):
            bad.append(f"{where}: {cls} loads native code ({m})")
    for s in sorted(r.strings):
        if NETWORK_STRINGS.search(s):
            bad.append(f"{where}: {cls} names a network API in a string: {s[:80]!r}")
    for n in sorted(r.native):
        bad.append(f"{where}: {cls} has a native method {n}")
    for op in sorted(r.special - SPECIAL_ALLOWED):
        bad.append(f"{where}: {cls} uses {op} (a method handle or call site: not allowed in a helper)")
    # (the declaration - fields, superclass - never names a process type)
    for t in sorted(r.declared):
        if t.startswith(PROCESS_TYPES):
            bad.append(f"{where}: {cls} starts a process (a {t} in its declaration)")
    for name, m in sorted(r.methods.items()):
        allowed = (cls, name) in PROCESS_ALLOWED
        starts = any(t.startswith(PROCESS_TYPES) for t in owners(m)) or any(
            x.startswith(PROCESS_MEMBERS) for x in m.members)
        if starts and not allowed:
            bad.append(f"{where}: {cls}->{name} starts a process (only "
                       + ", ".join(f"{c}->{n}" for c, n in sorted(PROCESS_ALLOWED)) + " may)")
        for s in sorted(m.strings):
            if PROCESS_STRINGS.search(s) and not allowed:
                bad.append(f"{where}: {cls}->{name} names a process API in a string: {s[:80]!r}")
            if NATIVE_STRINGS.search(s) and (cls, name, s) not in NATIVE_STRINGS_ALLOWED:
                bad.append(f"{where}: {cls}->{name} names native code or a class loader in a string: {s[:80]!r}")
    return bad


def check_classes(where, classes):
    bad = []
    for cls, r in sorted(classes.items()):
        if is_helper(cls):
            bad += check_helper(where, cls, r)
        else:
            for t in sorted(owners(r)):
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
    except (ValueError, OSError, zipfile.BadZipFile, struct.error, IndexError, UnicodeDecodeError) as e:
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
