#!/usr/bin/env python3
"""check_manifest.py --permissions against planted permission dumps (an allow-list, not a deny-list).

    python3 -I scripts/ci/test_check_manifest.py

The good dump is the manifest's own list; each planted case adds or drops one permission. Exits 1 when a
case does not go the way it must.
"""
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
CHECK = HERE / "check_manifest.py"
sys.path.insert(0, str(HERE))
import check_manifest  # noqa: E402

GOOD = sorted(check_manifest.PERMISSIONS)
failures = []


def dump(names):
    return "package: io.github.c0decave.axross.companion\n" + "".join(f"uses-permission: name='{n}'\n" for n in names)


def expect(name, names, code, needle=None, raw=None):
    with tempfile.TemporaryDirectory() as d:
        f = Path(d) / "permissions.txt"
        f.write_text(raw if raw is not None else dump(names), encoding="utf-8")
        r = subprocess.run([sys.executable, "-I", str(CHECK), "--permissions", str(f)], capture_output=True, text=True)
    out = r.stdout + r.stderr
    if r.returncode != code:
        failures.append(f"{name}: exit {r.returncode}, wanted {code}: {out.strip()}")
    elif needle and needle not in out:
        failures.append(f"{name}: no {needle!r} in: {out.strip()}")


expect("exactly the list", GOOD, 0)
expect("the source manifest's order does not matter", list(reversed(GOOD)), 0)
# permissions that are network-ish or otherwise not on the list: every one fails
for extra in ("ACCESS_LOCAL_NETWORK", "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE", "CHANGE_NETWORK_STATE",
              "CHANGE_WIFI_STATE", "NEARBY_WIFI_DEVICES", "MANAGE_WIFI_NETWORK_SELECTION", "CONFIGURE_WIFI_DISPLAY",
              "BLUETOOTH_CONNECT", "READ_EXTERNAL_STORAGE", "ACCESS_MEDIA_LOCATION", "CAMERA", "SOMETHING_NEW_IN_ANDROID_18"):
    expect("plants " + extra, GOOD + ["android.permission." + extra], 1, extra)
expect("a permission of another namespace", GOOD + ["com.example.permission.X"], 1, "com.example.permission.X")
expect("INTERNET missing", [p for p in GOOD if not p.endswith(".INTERNET")], 1, "INTERNET")
expect("a runtime permission missing", [p for p in GOOD if not p.endswith(".READ_SMS")], 1, "READ_SMS")
expect("a different tool's output", [], 1, "no uses-permission line", raw="package: x\n")
expect("uses-permission-sdk-23 is read too", GOOD, 1, "ACCESS_LOCAL_NETWORK",
       raw=dump(GOOD) + "uses-permission-sdk-23: name='android.permission.ACCESS_LOCAL_NETWORK'\n")

# and check_loopback_only's own list names the local-network permission
sys.path.insert(0, str(HERE))
import check_loopback_only  # noqa: E402

for name in ("ACCESS_LOCAL_NETWORK", "MANAGE_WIFI_NETWORK_SELECTION", "CONFIGURE_WIFI_DISPLAY", "BLUETOOTH_CONNECT"):
    if not check_loopback_only.NETWORK_PERMISSION_RE.search("android.permission." + name):
        failures.append(f"check_loopback_only: {name} is not in NETWORK_PERMISSION_RE")

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("check_manifest --permissions: all cases as expected")
