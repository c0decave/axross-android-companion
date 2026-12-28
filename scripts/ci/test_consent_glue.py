#!/usr/bin/env python3
"""The Android glue's consent rules, read from the sources (what no JVM unit test can run: Context, prefs, notifications).

    python3 -I scripts/ci/test_consent_glue.py

The relay's logic is JVM-tested (RelayConsentTest); these are the calls the app's own classes must make, each one a
rule of docs/PROTOCOL.md section 14 and docs/SECURITY.md:

- forgetting the paired computer (the screen's button and pair.forget) turns the relay switch off and ends every
  sealed session (the switch never carries over to the next computer);
- the switch's "off" ends the relays with `switched_off`, Stop with `stopped_by_user`;
- a swiped-away relay notification is posted again (delete intent; every refresh);
- the relay refuses to run with the service's notification hidden.

Exits 1 with one line per rule that is broken.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
JAVA = ROOT / "android/app/src/main/java/io/github/c0decave/axross/companion"
problems = []


def src(name):
    code = (JAVA / name).read_text(encoding="utf-8")
    return re.sub(r"/\*.*?\*/|//[^\n]*", "", code, flags=re.S)


def body(code, signature):
    """The text of the method whose declaration contains `signature` (balanced braces)."""
    i = code.find(signature)
    if i < 0:
        return None
    j = code.index("{", i)
    depth = 0
    for k in range(j, len(code)):
        depth += code[k] == "{"
        depth -= code[k] == "}"
        if depth == 0:
            return code[j:k + 1]
    return None


def need(cond, what):
    if not cond:
        problems.append(what)


glue = src("SecureGlue.java")
after = body(glue, "static void afterForget(") or ""
need("OptIns.forgotten(" in after, "SecureGlue.afterForget does not turn the relay switch off (OptIns.forgotten)")
need("pairingForgotten()" in after, "SecureGlue.afterForget does not end the sealed sessions (CompanionService.pairingForgotten)")
need(len(re.findall(r"\bafterForget\(", glue)) >= 3,
     "SecureGlue: both forget paths (the screen's, pair.forget's Pins.forget) must call afterForget")
need("endRelays" not in glue, "SecureGlue still has the old endRelays (a forget that leaves the switch on)")

opt = src("OptIns.java")
forgotten = body(opt, "static void forgotten(") or ""
need(re.search(r"set\(\s*c\s*,\s*RELAY\s*,\s*false\s*,\s*RelayEnd\.FORGOTTEN\s*\)", forgotten) is not None,
     "OptIns.forgotten must set RELAY false with the reason FORGOTTEN")
need("relay().stop(relayEnd)" in opt, "OptIns.set must end the relays with the reason it was given")
need(re.search(r"set\(c, name, on, RelayEnd\.SWITCHED_OFF\)", opt) is not None,
     "OptIns.set (the user's switch, Turn off) must end the relays with SWITCHED_OFF")

recv = src("RelayStopReceiver.java")
need("stop(RelayEnd.STOPPED_BY_USER)" in recv, "RelayStopReceiver: Stop must end the relays with STOPPED_BY_USER")
need(re.search(r"ACTION_DISMISSED\.equals\(action\)\)\s*\{[^}]*updateNotification\(\)", recv) is not None,
     "RelayStopReceiver: a swiped-away notice must be posted again (updateNotification)")

notes = src("Notes.java")
need("setDeleteIntent(" in notes and "dismissedIntent(" in notes, "Notes: the relay's notification needs a delete intent that posts it again")
need("getImportance() != NotificationManager.IMPORTANCE_NONE" in notes and "notificationsShown(" in notes,
     "Notes.connectionShown must check the notifications and the connection channel")

relay = src("RelayGlue.java")
need("Notes.connectionShown(service)" in relay, "RelayGlue: the hub must be given Notes.connectionShown as its notifications check")
need(re.search(r"notify\s*=\s*[^;]*sessions\s*>\s*0", relay) is not None,
     "RelayGlue.changed must post the notification again at every refresh while a relay runs")

svc = src("CompanionService.java")
need("RelayHub.pairingForgotten(" in svc, "CompanionService.pairingForgotten must call RelayHub.pairingForgotten")
need("r.shutdown(reason)" in svc, "CompanionService.closeAllCleanly must give the relays its reason (fgs_timeout)")

if problems:
    print("\n".join(problems))
    sys.exit(1)
print("consent glue: the forget, Stop, switch, dismiss and notification rules are in the sources")
