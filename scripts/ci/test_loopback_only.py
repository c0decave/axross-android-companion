#!/usr/bin/env python3
"""check_loopback_only.py against crafted source trees (CI runs it before the build)."""
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
CHECK = HERE / "check_loopback_only.py"
REAL = HERE.parent.parent / "android/app/src/main/java"
CONNECTOR = "io/github/c0decave/axross/companion/relay/LoopbackConnector.java"


def run(files, *extra):
    with tempfile.TemporaryDirectory() as d:
        for rel, text in files.items():
            p = Path(d) / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(text, encoding="utf-8")
        r = subprocess.run([sys.executable, "-I", str(CHECK), "--sources", d, *extra], capture_output=True, text=True)
        return r.returncode, r.stdout


good = (REAL / CONNECTOR).read_text(encoding="utf-8")
other = "package x;\nclass A { void f() { android.net.Uri u = null; android.net.LocalSocket s; } }\n"
failures = []


def expect(name, files, code, needle=None, *extra):
    rc, out = run(files, *extra)
    if rc != code or (needle and needle not in out):
        failures.append(f"{name}: rc={rc} out={out!r}")


expect("the real connector passes", {CONNECTOR: good, "x/A.java": other}, 0)
expect("a socket anywhere else", {CONNECTOR: good, "x/A.java": "class A { java.net.Socket s; }"}, 1, "x/A.java")
expect("an import of java.net elsewhere", {CONNECTOR: good, "x/A.java": "import java.net.URI;\nclass A {}"}, 1, "java.net")
expect("a URL connection", {CONNECTOR: good, "x/A.java": "class A { void f() throws Exception { new URL(\"http://x\").openConnection(); } }"}, 1)
expect("a server socket elsewhere", {CONNECTOR: good, "x/A.java": "class A { ServerSocket s; }"}, 1, "ServerSocket")
expect("a datagram", {CONNECTOR: good, "x/A.java": "class A { DatagramSocket s; }"}, 1)
expect("a connectivity manager", {CONNECTOR: good, "x/A.java": "class A { android.net.ConnectivityManager c; }"}, 1, "android.net.ConnectivityManager")
expect("a wifi manager", {CONNECTOR: good, "x/A.java": "class A { WifiManager c; }"}, 1)
expect("a commented mention is fine", {CONNECTOR: good, "x/A.java": "// java.net.Socket\n/* ServerSocket */\nclass A { String s = \"a//b\"; }"}, 0)
expect("code after a // in a string is still code", {CONNECTOR: good, "x/A.java": "class A { String s = \"//\"; java.net.Socket k; }"}, 1)
expect("a LocalServerSocket is fine", {CONNECTOR: good, "x/A.java": "class A { LocalServerSocket s; LocalSocket t; }"}, 0)
expect("the connector with a second connect", {CONNECTOR: good.replace("s.connect(", "s.connect(").replace("return new SocketPipe(s);", "s.connect(null, 1);\n        return new SocketPipe(s);")}, 1, "exactly one connect")
expect("the connector with another host", {CONNECTOR: good.replace('HOST = "127.0.0.1"', 'HOST = "10.0.0.1"')}, 1, "HOST")
expect("the connector with a lookup", {CONNECTOR: good.replace("InetAddress.getByAddress(new byte[] {127, 0, 0, 1})", "InetAddress.getByName(host)")}, 1)
expect("the connector listening", {CONNECTOR: good.replace("import java.net.Socket;", "import java.net.Socket;\nimport java.net.ServerSocket;")}, 1, "not on the list")
expect("the connector with a host in the socket", {CONNECTOR: good.replace("new Socket();", "new Socket(host, port);")}, 1, "new Socket()")
expect("the connector without the host check", {CONNECTOR: good.replace("if (!HOST.equals(host))", "if (false)")}, 1, "refuse every host")

for perms, code, needle in [
    ("uses-permission: name='android.permission.INTERNET'\n", 0, None),
    ("uses-permission: name='android.permission.READ_SMS'\n", 0, None),
    ("uses-permission: name='android.permission.ACCESS_NETWORK_STATE'\n", 1, "ACCESS_NETWORK_STATE"),
    ("uses-permission: name='android.permission.ACCESS_WIFI_STATE'\n", 1, "ACCESS_WIFI_STATE"),
    ("uses-permission: name='android.permission.CHANGE_NETWORK_STATE'\n", 1, "CHANGE_NETWORK_STATE"),
]:
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as f:
        f.write(perms)
    expect("permissions " + perms.strip(), {CONNECTOR: good}, code, needle, "--permissions", f.name)
    Path(f.name).unlink()

# and the tree as it is
r = subprocess.run([sys.executable, "-I", str(CHECK)], capture_output=True, text=True)
if r.returncode != 0:
    failures.append("the repository: " + r.stdout)

if failures:
    print("\n".join(failures))
    sys.exit(1)
print("check_loopback_only: all cases as expected")
