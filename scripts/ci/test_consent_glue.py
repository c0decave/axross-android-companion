#!/usr/bin/env python3
"""The Android glue's consent rules, read from the sources (what no JVM unit test can run: Context, prefs, notifications).

    python3 -I scripts/ci/test_consent_glue.py

The rules (order, reasons, conditions) are plain Java in relay/ConsentRules, run by ConsentRulesTest; the relay's logic is
JVM-tested (RelayConsentTest). This script only checks that the app's own classes are the adapters of them, each one a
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
need("ConsentRules.afterForget(" in after and "OptIns.relaySwitch(" in after,
     "SecureGlue.afterForget must hand the relay switch and the sessions to ConsentRules.afterForget (order and reasons are tested by ConsentRulesTest)")
need("pairingForgotten()" in after, "SecureGlue.afterForget does not end the sealed sessions (CompanionService.pairingForgotten)")
need(len(re.findall(r"\bafterForget\(", glue)) >= 3,
     "SecureGlue: both forget paths (the screen's, pair.forget's Pins.forget) must call afterForget")
need("endRelays(" not in glue and "OptIns.forgotten(" not in glue, "SecureGlue still has the old forget code (a forget that leaves the switch on)")

# (the rules themselves - the order, the reasons, the conditions - are run by ConsentRulesTest; here only that the
# Android classes are the adapters of them, and that nothing bypasses it)
opt = src("OptIns.java")
switch = body(opt, "static ConsentRules.Switch relaySwitch(") or ""
need(re.search(r"set\(\s*c\s*,\s*RELAY\s*,\s*false\s*,\s*why\s*\)", switch) is not None and "on(c, RELAY)" in switch,
     "OptIns.relaySwitch must read the RELAY switch and turn it off with the reason it is given")
need("ConsentRules.relayEndFor(name, on, relayEnd)" in opt and "relay().stop(endRelays)" in opt,
     "OptIns.set must end the relays with the reason ConsentRules.relayEndFor gives")
need(re.search(r"set\(c, name, on, RelayEnd\.SWITCHED_OFF\)", opt) is not None,
     "OptIns.set (the user's switch, Turn off) must end the relays with SWITCHED_OFF")

recv = src("RelayStopReceiver.java")
need("ConsentRules.onNoticeAction(" in recv and "updateNotification()" in recv and "relay().stop(why)" in recv,
     "RelayStopReceiver must hand its action to ConsentRules.onNoticeAction (Stop: stopped_by_user, swiped away: updateNotification)")
need("ACTION_STOP = ConsentRules.ACTION_STOP" in recv and "ACTION_DISMISSED = ConsentRules.ACTION_DISMISSED" in recv,
     "RelayStopReceiver's actions are ConsentRules'")

notes = src("Notes.java")
need("setDeleteIntent(" in notes and "dismissedIntent(" in notes, "Notes: the relay's notification needs a delete intent that posts it again")
need("ConsentRules.connectionShown(" in notes and "getImportance()" in notes and "Perms.notificationsShown(" in notes,
     "Notes.connectionShown must give ConsentRules the notifications and the connection channel's importance")
need("IMPORTANCE_NONE = 0" in src("relay/ConsentRules.java"), "ConsentRules.IMPORTANCE_NONE must be NotificationManager's 0")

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
