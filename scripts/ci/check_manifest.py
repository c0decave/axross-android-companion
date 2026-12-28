#!/usr/bin/env python3
"""The manifest's security rules (docs/SECURITY.md), checked.

    python3 -I scripts/ci/check_manifest.py [MANIFEST.xml ...]
    python3 -I scripts/ci/check_manifest.py --permissions FILE [FILE ...]

Default: the source manifest. In CI also the merged one the build made
(what is in the APK). Rules:

- the permissions asked for are exactly the list below: INTERNET is on it
  (the sealed adb relay's connect to 127.0.0.1 needs it) and is the ONLY
  network permission - no network state, no Wi-Fi, no storage. That the
  connect stays on loopback is not the manifest's to say: it is held by
  scripts/ci/check_loopback_only.py (the sources) and check_app_dex.py (the
  built APK);
- the listening service's special-use subtype says what the service does,
  the relay and its loopback limit included (Android 14+ and a reviewer read it);
- the components that are exported are exactly the list below, each with
  the permission that guards it (or none, for the launcher and the compose
  screen); every other component says exported="false";
- only MainActivity is in the launcher (ShellStartActivity, which takes a
  token, has no intent filter at all: only the shell, by its component
  name, starts it);
- no backup, no cleartext traffic, not debuggable (in the source).

With --permissions, each FILE is the output of `aapt2 dump permissions APK` (what is in the
built or the signed APK): the permissions must be exactly the list below, an allow-list - a
permission that is not on it fails, whatever its name (ACCESS_LOCAL_NETWORK, BLUETOOTH_CONNECT,
...), and one that is missing fails too.

Exits 1 with one line per finding.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
A = "{http://schemas.android.com/apk/res/android}"
PACKAGE = "io.github.c0decave.axross.companion"

PERMISSIONS = {
    "android.permission.READ_SMS",
    "android.permission.SEND_SMS",
    "android.permission.RECEIVE_SMS",
    "android.permission.READ_CONTACTS",
    # revision 5: calls.list, the call log read only
    "android.permission.READ_CALL_LOG",
    "android.permission.READ_PHONE_STATE",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
    # Android 14+: the listening service is a specialUse one there (as a
    # dataSync one Android 15+ ends it after six hours a day)
    "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    # revision 3: the screen stream's foreground service (after the user's consent)
    "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION",
    # review 4: the screen kept on for a computer session (its own switch)
    "android.permission.WAKE_LOCK",
    # revision 6: the sealed relay's one connect to 127.0.0.1 (docs/SECURITY.md,
    # "Network: loopback only"); the code is held to loopback by
    # scripts/ci/check_loopback_only.py and check_app_dex.py, not by this line
    "android.permission.INTERNET",
}
OPTIONAL_PERMISSIONS = set()
# words the CompanionService's special-use subtype must hold (the relay is a network use of a service
# that said "no network" before; a text that leaves it out would mislead Android's reviewers)
SUBTYPE_WORDS = ("127.0.0.1", "relay", "secure channel")
SUBTYPE = "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
# component -> the permission a caller needs (None: anyone, on purpose)
EXPORTED = {
    "MainActivity": None,
    "ComposeActivity": None,
    "CompanionService": "android.permission.DUMP",
    "ShellStartActivity": "android.permission.DUMP",
    # revision 3: the consent screen (started by the shell) and the
    # accessibility service (bound by the system only)
    "ScreenCaptureActivity": "android.permission.DUMP",
    "ControlService": "android.permission.BIND_ACCESSIBILITY_SERVICE",
    # revision 4: the clipboard read (started by the shell) and the
    # notification mirror (bound by the system only)
    "ClipboardReadActivity": "android.permission.DUMP",
    "MessengerListener": "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
    "SmsDeliverReceiver": "android.permission.BROADCAST_SMS",
    "MmsDeliverReceiver": "android.permission.BROADCAST_WAP_PUSH",
    "RespondService": "android.permission.SEND_RESPOND_VIA_MESSAGE",
}
COMPONENTS = ("activity", "activity-alias", "service", "receiver", "provider")


def short(name):
    for prefix in (PACKAGE + ".", "."):
        if name.startswith(prefix):
            return name[len(prefix):]
    return name


def check(path, problems, source):
    root = ET.parse(path).getroot()
    where = str(path)
    asked = {e.get(A + "name") for e in root.iter("uses-permission")} | {e.get(A + "name") for e in root.iter("uses-permission-sdk-23")}
    for p in sorted(asked - PERMISSIONS - OPTIONAL_PERMISSIONS):
        problems.append(f"{where}: asks for {p}, which is not on the list")
    for p in sorted(PERMISSIONS - asked):
        problems.append(f"{where}: does not ask for {p}")
    app = root.find("application")
    if app is None:
        problems.append(f"{where}: no <application>")
        return
    if app.get(A + "allowBackup") != "false":
        problems.append(f"{where}: allowBackup is not false")
    if app.get(A + "usesCleartextTraffic") == "true":
        problems.append(f"{where}: cleartext traffic allowed")
    if source and app.get(A + "debuggable") is not None:
        problems.append(f"{where}: android:debuggable is set in the source")
    for svc in app.iter("service"):
        if short(svc.get(A + "name", "")) != "CompanionService":
            continue
        values = [p.get(A + "value", "") for p in svc.iter("property") if p.get(A + "name") == SUBTYPE]
        if len(values) != 1:
            problems.append(f"{where}: CompanionService needs exactly one {SUBTYPE}")
        else:
            for word in SUBTYPE_WORDS:
                if word not in values[0]:
                    problems.append(f"{where}: the special-use subtype does not say \"{word}\"")
    seen = set()
    for tag in COMPONENTS:
        for e in app.iter(tag):
            name = short(e.get(A + "name", ""))
            exported = e.get(A + "exported")
            if name in EXPORTED:
                seen.add(name)
                if exported != "true":
                    problems.append(f"{where}: {name} must be exported (Android must reach it)")
                want = EXPORTED[name]
                if e.get(A + "permission") != want:
                    problems.append(f"{where}: {name} is guarded by {e.get(A + 'permission')}, not {want}")
            else:
                if exported != "false":
                    problems.append(f"{where}: {tag} {name} must say exported=\"false\"")
            launcher = any(c.get(A + "name") == "android.intent.category.LAUNCHER"
                           for f in e.iter("intent-filter") for c in f.iter("category"))
            if launcher and name != "MainActivity":
                problems.append(f"{where}: {name} is in the launcher")
            if name in ("ShellStartActivity", "ScreenCaptureActivity", "ClipboardReadActivity") and e.find("intent-filter") is not None:
                problems.append(f"{where}: {name} has an intent filter")
    for name in sorted(set(EXPORTED) - seen):
        problems.append(f"{where}: {name} is missing")


PERMISSION_LINE = re.compile(r"^\s*uses-permission(?:-sdk-23)?:\s*name='([^']+)'", re.M)


def check_permission_dump(path, problems):
    """`aapt2 dump permissions` output: the permissions asked for are exactly PERMISSIONS (an allow-list)."""
    text = Path(path).read_text(encoding="utf-8")
    asked = set(PERMISSION_LINE.findall(text))
    if not asked:
        problems.append(f"{path}: no uses-permission line (not the output of aapt2 dump permissions?)")
    for p in sorted(asked - PERMISSIONS - OPTIONAL_PERMISSIONS):
        problems.append(f"{path}: the APK asks for {p}, which is not on the list")
    for p in sorted(PERMISSIONS - asked):
        problems.append(f"{path}: the APK does not ask for {p}")


def main():
    args = sys.argv[1:]
    if args and args[0] == "--permissions":
        problems = []
        if len(args) < 2:
            print("--permissions needs a file")
            return 2
        for f in args[1:]:
            check_permission_dump(f, problems)
        for problem in problems:
            print(problem)
        if problems:
            return 1
        print("manifest: the APK's permissions are exactly the list (" + ", ".join(args[1:]) + ")")
        return 0
    paths = [Path(p) for p in args] or [ROOT / "android/app/src/main/AndroidManifest.xml"]
    problems = []
    for p in paths:
        check(p, problems, source=p.name == "AndroidManifest.xml" and "src" in p.parts)
    for problem in problems:
        print(problem)
    if problems:
        return 1
    print("manifest: permissions and exported components as they should be (" + ", ".join(map(str, paths)) + ")")
    return 0


if __name__ == "__main__":
    sys.exit(main())
