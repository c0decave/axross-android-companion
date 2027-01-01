#!/usr/bin/env python3
"""axross-adb-clipboard on a real Android (the CI's emulator; docs/ADB-CLIPBOARD.md).

    python3 -I scripts/ci/clipboard_helper_test.py --jar <dir with the jar> --apk <debug apk>

The built jar is pushed to /data/local/tmp and started as axross-android-buddy
starts it: `exec:` of the adb server with CLASSPATH, app_process and
`version= cleanup=`, then the helper's lines on that one stream. The
companion (the debug APK) is the "someone else": its switch is turned on
through its own screen, then it sets a picture (clipboard.set_image), a text
and empties the clipboard.

Every check runs; the failed ones end up in one error annotation. All clips
here are made up; even so, only their sizes are printed, never their content.
"""
import argparse
import glob
import hashlib
import os
import random
import secrets
import select
import socket
import struct
import subprocess
import sys
import time
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import companion_client as cc  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MAIN_CLASS = "io.github.c0decave.axross.clipboard.Main"
PACKAGE = "io.github.c0decave.axross.companion.debug"
CLASSES = "io.github.c0decave.axross.companion"
SWITCH_TEXT = "Let the computer set the clipboard"
PORT = 38998

steps, fails, noise, report = [], [], [], {}


def say(line):
    print(line, flush=True)
    steps.append(line)


def check(ok, what):
    say(("ok   " if ok else "FAIL ") + what)
    if not ok:
        fails.append(what)
    return ok


def adb(*args, timeout=60):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    return r.stdout.decode("utf-8", "replace").replace("\r", "").strip()


def annotate(level, title, text):
    text = text[:3900].replace("%", "%25").replace("\r", "").replace("\n", "%0A")
    print(f"::{level} title={title}::{text}", flush=True)


class Helper:
    """One running helper: the jar pushed, app_process over the adb server's `exec:`."""

    def __init__(self, jar, version, send_version=None):
        self.path = f"/data/local/tmp/axross-adb-clipboard-{secrets.token_hex(8)}.jar"
        adb("push", jar, self.path)
        command = (f"CLASSPATH={self.path} app_process / {MAIN_CLASS} "
                   f"version={send_version or version} cleanup={self.path}")
        self.buf = bytearray()
        self.events = 0
        self.sock = socket.create_connection(("127.0.0.1", int(os.environ.get("ANDROID_ADB_SERVER_PORT", "5037"))), timeout=30)
        serial = os.environ.get("ANDROID_SERIAL")
        self._service("host:transport:" + serial if serial else "host:transport-any")
        self._service("exec:" + command)

    def _service(self, name):
        data = name.encode()
        self.sock.sendall(b"%04x" % len(data) + data)
        status = self._take(4, 30)
        if status != b"OKAY":
            raise RuntimeError(f"adb server refused {name.split(':')[0]}: {bytes(self.sock.recv(200))!r}")

    def _fill(self, deadline):
        left = deadline - time.monotonic()
        if left <= 0 or not select.select([self.sock], [], [], left)[0]:
            raise TimeoutError("no answer from the helper in time")
        chunk = self.sock.recv(1 << 20)
        if not chunk:
            raise EOFError("the helper's stream ended")
        self.buf += chunk

    def _take(self, n, timeout):
        deadline = time.monotonic() + timeout
        while len(self.buf) < n:
            self._fill(deadline)
        out = bytes(self.buf[:n])
        del self.buf[:n]
        return out

    def line(self, timeout=20):
        """The next "@C " line without its mark; other lines are the platform's."""
        deadline = time.monotonic() + timeout
        while True:
            end = self.buf.find(b"\n")
            if end < 0:
                self._fill(deadline)
                continue
            text = bytes(self.buf[:end]).decode("utf-8", "replace")
            del self.buf[:end + 1]
            if text.startswith("@C "):
                return text[3:]
            noise.append(text[:200])

    def answer(self, timeout=20):
        """The next line that is not an event."""
        while True:
            got = self.line(timeout)
            if got != "EVENT changed":
                return got
            self.events += 1

    def command(self, text, payload=b""):
        self.sock.sendall(text.encode() + b"\n" + payload)

    def ask(self, text, payload=b""):
        self.command(text, payload)
        return self.answer()

    def get(self, reveal=None):
        """(stamp, what, bytes): what is the CLIP line after the stamp, without the length."""
        got = self.ask("get" if reveal is None else f"get reveal {reveal}")
        words = got.split(" ")
        if len(words) < 3 or words[0] != "CLIP":
            raise RuntimeError(f"not a CLIP line: {got[:100]!r}")
        stamp, what, data = int(words[1]), " ".join(words[2:]), None
        if words[2] in ("text", "image") and len(words) == 5:
            what = f"{words[2]} {words[3]}"
            data = self._take(int(words[4]), 30)
        return stamp, what, data

    def set_text(self, text, secret=False):
        data = text.encode()
        return self.ask(f"settext{'-secret' if secret else ''} {len(data)}", data)

    def event(self, timeout=5.0):
        """True once an "EVENT changed" has come (one already seen counts)."""
        if self.events:
            self.events = 0
            return True
        try:
            got = self.line(timeout)
        except TimeoutError:
            return False
        if got != "EVENT changed":
            raise RuntimeError(f"expected an event, got {got[:100]!r}")
        return True

    def drain(self):
        """Takes the events of what happened before, so the next one is of what happens next."""
        while self.event(0.5):
            pass

    def ends(self, timeout=20):
        """Reads to the end of the stream; True if it ends."""
        deadline = time.monotonic() + timeout
        try:
            while True:
                self._fill(deadline)
        except EOFError:
            return True
        except TimeoutError:
            return False

    def close(self):
        self.sock.close()


def processes():
    """(pid, command line) of the helper's processes on the phone."""
    out = []
    for row in adb("shell", "ps", "-A", "-w", "-o", "PID,ARGS").splitlines():
        pid, _, args = row.strip().partition(" ")
        if pid.isdigit() and MAIN_CLASS in args:
            out.append((pid, args))
    return out


def gone(timeout=15):
    deadline = time.monotonic() + timeout
    while True:
        left = processes()
        if not left:
            return True
        if time.monotonic() > deadline:
            for pid, _ in left:
                adb("shell", "kill", "-9", pid)
            return False
        time.sleep(0.5)


def exists(path):
    return adb("shell", f"ls {path} 2>/dev/null") != ""


def same(got, want, what):
    """A clip's bytes against what was set: sizes and the first difference only."""
    data = got[2]
    if data == want:
        return check(True, f"{what}: {len(want)} bytes back unchanged")
    at = next((i for i, (a, b) in enumerate(zip(data or b"", want)) if a != b), min(len(data or b""), len(want)))
    return check(False, f"{what}: got {got[1]!r}, {None if data is None else len(data)} bytes, "
                        f"set {len(want)}; differs from byte {at}")


def texts():
    long_line = "Zeile mit Ümlaut, Euro € und \U0001F600 - "
    units = lambda s: len(s.encode("utf-16-le")) // 2  # (an emoji is two)
    long_text = long_line * (100000 // units(long_line))
    long_text += "x" * (100000 - units(long_text))
    assert units(long_text) == 100000
    return [
        ("plain text", "axross clipboard test"),
        ("umlauts", "ÄÖÜ äöü ß - zażółć gęślą jaźń - año"),
        ("emoji", "\U0001F600 \U0001F469‍\U0001F4BB \U0001F1E9\U0001F1EA 👍\U0001F3FD"),
        ("multi-line, with lines like the helper's own", "first\n@C CLIP 1 none\r\n\tthird\n\nlast\n"),
        ("long text (100000 UTF-16 units)", long_text),
    ]


def png(width, height, seed):
    """A picture of noise (it does not compress: several reads on the way)."""
    rng = random.Random(seed)
    rows = b"".join(b"\x00" + bytes(rng.getrandbits(8) for _ in range(width * 3)) for _ in range(height))

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def ready(jar, version, sdk):
    h = Helper(jar, version)
    got = h.line(40)
    check(got == f"READY 1 {sdk}", f"hello: READY 1 {sdk} (got {got[:120]!r})")
    if not got.startswith("READY"):
        raise RuntimeError(f"the helper does not start: {got[:120]}")
    return h


# -- the sections; each runs even when one before it failed ------------------------------------

def test_version(jar, version, sdk):
    h = Helper(jar, version, send_version="0.0.0")
    got = h.line(40)
    check(got == f"ERROR version {version}", f"a wrong version: ERROR version {version} (got {got[:120]!r})")
    check(h.ends(), "a wrong version: the helper ends")
    h.close()
    check(gone(), "a wrong version: no process left")
    check(not exists(h.path), "a wrong version: its jar deleted")


def test_text(jar, version, sdk):
    h = ready(jar, version, sdk)
    try:
        check(len(processes()) >= 1, "the running helper is in ps (so 'no process left' means something)")
        check(not exists(h.path), "READY: the jar deleted (cleanup=)")
        stamps = []
        for name, text in texts():
            answer = h.set_text(text)
            if not check(answer == "OK set", f"set {name}: OK set (got {answer!r})"):
                continue
            got = h.get()
            stamps.append(got[0])
            check(got[1] == "text -", f"get {name}: text, nothing else in the clip (got {got[1]!r})")
            same(got, text.encode(), name)
        report["stamps"] = stamps
        check(bool(stamps) and all(s > 0 for s in stamps) and len(set(stamps)) == len(stamps),
              f"each clip has its own timestamp ({stamps})")
        answer = h.set_text("x" * 100001)
        check(answer == "ERROR set TooLarge", f"100001 units: ERROR set TooLarge (got {answer!r})")

        # the sensitive mark
        secret = "axross clipboard test: secret"
        answer = h.set_text(secret, secret=True)
        check(answer == "OK set", f"settext-secret: OK set (got {answer!r})")
        stamp, what, data = h.get()
        check(what == "sensitive" and data is None, f"a sensitive clip: 'sensitive', no content (got {what!r})")
        got = h.get(reveal=stamp + 1)
        check(got[1] == "sensitive", f"get reveal with another stamp: still 'sensitive' (got {got[1]!r})")
        got = h.get(reveal=stamp)
        check(got[1] == "text -", f"get reveal with its stamp: the text (got {got[1]!r})")
        same(got, secret.encode(), "the revealed text")
        h.set_text("not secret")
        got = h.get()
        check(got[1] == "text -", f"the next plain text is not marked (got {got[1]!r})")

        # quit
        answer = h.ask("quit")
        check(answer == "BYE", f"quit: BYE (got {answer!r})")
        check(h.ends(), "quit: the stream ends")
    finally:
        h.close()
    check(gone(), "quit: no process left")


def test_watch(jar, version, sdk):
    a = ready(jar, version, sdk)
    b = None
    try:
        b = ready(jar, version, sdk)
        answer = a.ask("watch on")
        check(answer == "OK watch", f"watch on: OK watch (got {answer!r})")
        b.set_text("set by the second helper")
        check(a.event(), "watch: a change by a second helper is reported")
        same(a.get(), b"set by the second helper", "after the event")
        check(not b.event(1.0), "no event for a helper that does not watch")
        answer = a.ask("watch off")
        check(answer == "OK watch", f"watch off: OK watch (got {answer!r})")
        a.events = 0
        b.set_text("set while not watching")
        check(not a.event(1.5), "watch off: no event")
    finally:
        # stdin closed while both wait for a command
        a.close()
        if b is not None:
            b.close()
    check(gone(), "stdin closed: no process left")
    h = ready(jar, version, sdk)
    h.ask("watch on")
    h.close()
    check(gone(), "stdin closed while watching: no process left")
    h = ready(jar, version, sdk)
    h.command("settext 100", b"cut off")
    h.close()
    check(gone(), "stdin closed inside a settext: no process left")


def start_companion(apk):
    say("installing the companion")
    out = adb("install", "-r", apk, timeout=180)
    if "Success" not in out:
        raise RuntimeError(f"the APK could not be installed: {out[-300:]}")
    sdk = int(adb("shell", "getprop", "ro.build.version.sdk"))
    if sdk >= 33:
        adb("shell", "pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS")
    token = secrets.token_hex(32)
    adb("shell", "am", "start-foreground-service", "-n", f"{PACKAGE}/{CLASSES}.CompanionService", "--es", "token", token)
    adb("forward", f"tcp:{PORT}", "localabstract:axross-companion")
    deadline = time.monotonic() + 60
    while True:
        conn = None
        try:
            conn = cc.Connection(port=PORT, timeout=10)
            conn.hello(token)
            return conn
        except (OSError, EOFError, cc.ProtocolError) as e:
            if conn is not None:
                conn.close()
            if time.monotonic() > deadline:
                raise RuntimeError(f"the companion does not answer hello: {e!r}")
            time.sleep(2)


def switch_on(conn):
    """The clipboard switch, as the phone's user turns it on: the app at the switch, a tap."""
    for command in (("input", "keyevent", "KEYCODE_WAKEUP"), ("wm", "dismiss-keyguard")):
        adb("shell", *command)
    adb("shell", "am", "start", "-n", f"{PACKAGE}/{CLASSES}.ShellStartActivity", "--es", "show_optin", "clipboard")
    deadline = time.monotonic() + 60
    seen = []
    while time.monotonic() < deadline:
        time.sleep(1.5)
        if conn.call("status").get("optins", {}).get("clipboard"):
            return True
        nodes = cc.ui_nodes()
        seen = [n.get("text") for n in nodes if n.get("text")][:20]
        switch = [n for n in nodes if n.get("text", "").startswith(SWITCH_TEXT)]
        if switch:
            cc.tap(switch[0])
    say(f"the screen's texts: {seen}")
    return False


def test_companion(jar, version, sdk, apk):
    conn = start_companion(apk)
    h = None
    try:
        check("clipboard.image" in conn.hello_result.get("capabilities", []), "the companion has clipboard.image")
        if not check(switch_on(conn), "the companion's clipboard switch turned on through its screen"):
            return
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        h = ready(jar, version, sdk)
        h.ask("watch on")
        picture = png(512, 512, 1)
        h.drain()
        conn.send_raw(cc.encode_blob_chunk(1, picture))
        conn.call("clipboard.set_image", {"parts": [{"blob": 1, "size": len(picture)}], "mime": "image/png"})
        check(h.event(), "watch: the companion's picture is reported")
        got = h.get()
        if sdk == 26 and got[1] == "unreadable":
            # (docs/ADB-CLIPBOARD.md: a known limit of Android 8.0, said and not failed)
            check(True, "the companion's picture: unreadable, the known limit on Android 8.0")
            annotate("warning", "clipboard helper on API 26",
                     "known limit: the companion's picture is not readable (CLIP unreadable), docs/ADB-CLIPBOARD.md")
        else:
            check(got[1] == "image image/png", f"the companion's picture: image image/png (got {got[1]!r})")
            same(got, picture, f"the picture (sha256 {hashlib.sha256(picture).hexdigest()[:16]})")

        # the companion's text: unmarked, then marked sensitive (Android 13+ marks)
        time.sleep(1)  # (the companion takes two clipboard calls a second)
        h.drain()
        text = "set by the companion: Grüße \U0001F600"
        conn.call("clipboard.set", {"text": text, "sensitive": False})
        check(h.event(), "watch: the companion's text is reported")
        got = h.get()
        check(got[1] == "text -", f"the companion's unmarked text: text (got {got[1]!r})")
        same(got, text.encode(), "the companion's text")
        if sdk >= 33:
            time.sleep(1)
            conn.call("clipboard.set", {"text": text, "sensitive": True})
            got = h.get()
            check(got[1] == "sensitive", f"the companion's sensitive text: 'sensitive' (got {got[1]!r})")

        # empty (Android 8 has no clearPrimaryClip: the companion sets an empty text)
        time.sleep(1)
        h.drain()
        conn.call("clipboard.clear")
        check(h.event(), "watch: emptying the clipboard is reported")
        stamp, what, data = h.get()
        if sdk >= 28:
            check(what == "none", f"an empty clipboard: none (got {what!r})")
        else:
            check(what == "none" or (what == "text -" and data == b""),
                  f"an emptied clipboard: none or an empty text (got {what!r}, {len(data or b'')} bytes)")
        check(h.ask("quit") == "BYE", "quit after the companion's clips: BYE")
    finally:
        if h is not None:
            h.close()
        conn.close()
        adb("forward", "--remove", f"tcp:{PORT}")
        adb("shell", "am", "force-stop", PACKAGE)
    check(gone(), "after the companion's part: no process left")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--jar", required=True, help="the helper's jar, or the directory it is the only jar of")
    parser.add_argument("--apk", required=True, help="the companion's debug APK")
    args = parser.parse_args()
    jars = glob.glob(os.path.join(args.jar, "*.jar")) if os.path.isdir(args.jar) else [args.jar]
    if len(jars) != 1:
        parser.error(f"one jar expected in {args.jar}, found {len(jars)}")
    with open(os.path.join(ROOT, "android", "gradle.properties")) as f:
        version = next(line.split("=", 1)[1].strip() for line in f if line.startswith("companion.version="))
    sdk = "?"
    try:
        adb("wait-for-device", timeout=180)
        sdk = int(adb("shell", "getprop", "ro.build.version.sdk"))
        say(f"Android API {sdk}, helper {version}")
        adb("logcat", "-c")
        for section in (test_version, test_text, test_watch, lambda *a: test_companion(*a, args.apk)):
            try:
                section(jars[0], version, sdk)
            except Exception as e:  # (said, and the next section runs)
                name = getattr(section, "__name__", "")
                check(False, f"{'companion' if name == '<lambda>' else name}: stopped: {type(e).__name__}: {str(e)[:300]}")
                gone(1)
    except Exception as e:
        check(False, f"stopped: {type(e).__name__}: {str(e)[:300]}")
    passed = sum(1 for s in steps if s.startswith("ok   "))
    summary = f"API {sdk}: {passed} ok, {len(fails)} failed; stamps {report.get('stamps')}"
    say(summary)
    if fails:
        log = ""
        try:
            log = "\n".join(adb("logcat", "-d", "-s", "AndroidRuntime:E", "ClipboardService:*", "app_process:*").splitlines()[-15:])
        except Exception:
            pass
        annotate("error", f"clipboard helper failed on API {sdk}",
                 "\n".join(["failed checks:", *fails, "other lines of the helper:", *noise[-8:], "last steps:", *steps[-8:], "logcat:", log]))
        return 1
    annotate("notice", f"clipboard helper on API {sdk}", "\n".join([summary, *(s for s in steps if s.startswith("ok   "))]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
