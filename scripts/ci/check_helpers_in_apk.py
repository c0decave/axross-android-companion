#!/usr/bin/env python3
"""The ADB helpers inside the companion's APK (docs/HELPERS-IN-APK.md), checked.

    python3 -I scripts/ci/check_helpers_in_apk.py [APK [JAR ...]]

Always, from the sources:

- android/app/build.gradle.kts compiles each helper's sources into the app
  (audio, mirror, display) and keeps minify off (R8 would drop classes
  nothing in the app calls);
- the app's own code never names a helper's package: the app does not run
  them - only the computer does, with app_process as the shell;
- no helper's code names a network API (java.net, javax.net, an HTTP
  client): they speak over abstract local sockets and stdio only;
- the helpers' manifests declare no component and no permission (they are
  not merged into the app; this keeps it so should that change).

With an APK (the CI's debug build): each helper's Main - and display's
Guard - is in one of its classes*.dex, and a notice says the APK's size,
its dex entries' sizes and, given the helper jars built in the same job,
theirs (what the helpers add).

Exits 1 with one line per finding (each also an error annotation).
"""
import re
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
ANDROID = ROOT / "android"
HELPERS = ("audio", "mirror", "display")
PREFIX = "io.github.c0decave.axross."
# the classes app_process starts (display's Guard: the helper's second process)
ENTRY = {
    "audio": ["Main"],
    "mirror": ["Main"],
    "display": ["Main", "Guard"],
}
NETWORK = re.compile(
    r"\b(java\.net\.|javax\.net\.|HttpURLConnection|HttpsURLConnection|"
    r"okhttp3|java\.nio\.channels\.(Socket|ServerSocket|Datagram)Channel|"
    r"new\s+(Socket|ServerSocket|DatagramSocket)\s*\()"
)


def annotate(msg):
    print(f"::error title=check_helpers_in_apk::{msg}")


def java_files(d):
    return sorted(p for p in d.rglob("*.java") if p.is_file())


def check_sources():
    bad = []
    gradle = (ANDROID / "app" / "build.gradle.kts").read_text(encoding="utf-8")
    for h in HELPERS:
        if f'"{h}/src/main/java"' not in gradle:
            bad.append(f"android/app/build.gradle.kts: the {h} helper's sources are not in the app's source set")
    if not re.search(r"isMinifyEnabled\s*=\s*false", gradle) or re.search(r"isMinifyEnabled\s*=\s*true", gradle):
        bad.append("android/app/build.gradle.kts: minify must stay off (R8 would drop the helpers)")
    app_src = ANDROID / "app" / "src" / "main" / "java"
    names = re.compile(r"\b" + re.escape(PREFIX) + r"(" + "|".join(HELPERS) + r")\b")
    for f in java_files(app_src):
        for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
            if names.search(line):
                bad.append(f"{f.relative_to(ROOT)}:{n}: the app names a helper's package - the app never runs the helpers")
    for h in HELPERS:
        src = ANDROID / h / "src" / "main" / "java"
        files = java_files(src)
        if not files:
            bad.append(f"android/{h}: no sources")
        for f in files:
            for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
                code = line.split("//", 1)[0]
                if code.lstrip().startswith("*"):
                    continue
                if NETWORK.search(code):
                    bad.append(f"{f.relative_to(ROOT)}:{n}: a network API in a helper")
            text = f.read_text(encoding="utf-8")
            if not text.startswith(f"package {PREFIX}{h};") and f"\npackage {PREFIX}{h};" not in text:
                bad.append(f"{f.relative_to(ROOT)}: not in the package {PREFIX}{h}")
        manifest = (ANDROID / h / "src" / "main" / "AndroidManifest.xml").read_text(encoding="utf-8")
        body = re.sub(r"<!--.*?-->", "", manifest, flags=re.S)
        for tag in ("uses-permission", "permission", "activity", "service", "receiver", "provider"):
            if re.search(r"<" + tag + r"\b", body):
                bad.append(f"android/{h}/src/main/AndroidManifest.xml: a <{tag}> (a helper has none)")
    return bad


def check_apk(apk, jars):
    bad = []
    with zipfile.ZipFile(apk) as z:
        dex = [i for i in z.infolist() if re.fullmatch(r"classes\d*\.dex", i.filename)]
        blobs = [z.read(i) for i in dex]
    for h in HELPERS:
        for cls in ENTRY[h]:
            desc = ("L" + PREFIX.replace(".", "/") + f"{h}/{cls};").encode()
            if not any(desc in b for b in blobs):
                bad.append(f"{apk}: no {PREFIX}{h}.{cls} in its dex")
    size = Path(apk).stat().st_size
    parts = [f"APK {size} bytes"]
    parts += [f"{i.filename} {i.file_size} bytes ({i.compress_size} in the APK)" for i in dex]
    for j in jars:
        p = Path(j)
        if p.is_file():
            parts.append(f"{p.name} {p.stat().st_size} bytes")
    print("::notice title=helpers in the APK (sizes)::" + "%0A".join(parts))
    return bad


def main(argv):
    bad = check_sources()
    if argv:
        bad += check_apk(argv[0], argv[1:])
    for b in bad:
        print(b)
        annotate(b)
    if not bad:
        print("helpers in the APK: ok")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
