#!/usr/bin/env python3
"""The app's network rule (docs/SECURITY.md, "Network: loopback only"), checked.

    python3 -I scripts/ci/check_loopback_only.py [--sources DIR] [--permissions FILE]

The rule: the only socket the app ever opens is ONE TCP connect to 127.0.0.1,
made by the sealed adb relay after its adb check. No listening socket, no
other address, no name lookup, no HTTP. This script holds the code to it:

- in the app's Java sources (android/app/src/main) no file but
  relay/LoopbackConnector.java names a network API: java.net, javax.net,
  socket channels, android.net other than Uri and the local
  (abstract, on-phone) sockets, okhttp, URL, HttpURLConnection, Socket,
  ServerSocket, DatagramSocket, InetAddress, NetworkInterface, WebView,
  DownloadManager, ConnectivityManager, NsdManager, WifiManager;
- relay/LoopbackConnector.java imports only the classes it needs (Socket,
  InetAddress, InetSocketAddress, the streams), makes exactly one connect,
  from a socket made without arguments, to the address built from the bytes
  127.0.0.1 (no getByName/getAllByName/getLocalHost), and the only host it
  accepts is the literal "127.0.0.1";
- with --permissions (the output of `aapt2 dump permissions`): no network
  permission but INTERNET (not ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE,
  CHANGE_*_STATE, NEARBY_WIFI_DEVICES, CHANGE_NETWORK_STATE, ...). INTERNET
  itself is allowed: it is what the loopback connect needs, and the code
  rule above is what keeps it to loopback.

Exits 1 with one line per finding.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SOURCES = ROOT / "android/app/src/main/java"
CONNECTOR = "io/github/c0decave/axross/companion/relay/LoopbackConnector.java"

# android.net classes the app may use (the content URIs, the abstract local sockets)
ANDROID_NET_OK = {"Uri", "LocalSocket", "LocalServerSocket", "LocalSocketAddress"}
FORBIDDEN = [
    (r"\bjava\.net\b", "java.net"),
    (r"\bjavax\.net\b", "javax.net"),
    (r"\b(Server)?SocketChannel\b|\bAsynchronous(Server)?SocketChannel\b|\bSelector\b|\bSelectionKey\b", "socket channels"),
    (r"\bokhttp3?\b", "okhttp"),
    (r"\bHttpURLConnection\b", "HttpURLConnection"),
    (r"\bHttpsURLConnection\b", "HttpsURLConnection"),
    (r"\bnew\s+URL\s*\(", "new URL(...)"),
    (r"\bopenConnection\s*\(", "openConnection()"),
    (r"(?<![A-Za-z])Socket\b", "Socket"),
    (r"(?<![A-Za-z])ServerSocket\b", "ServerSocket"),
    (r"\bDatagram(Socket|Channel|Packet)\b", "Datagram*"),
    (r"\bSSL(Socket|Context|ServerSocket)\b", "SSL*"),
    (r"\bInetAddress\b", "InetAddress"),
    (r"\bInetSocketAddress\b", "InetSocketAddress"),
    (r"\bNetworkInterface\b", "NetworkInterface"),
    (r"\bWebView\b", "WebView"),
    (r"\bDownloadManager\b", "DownloadManager"),
    (r"\bConnectivityManager\b", "ConnectivityManager"),
    (r"\bNsdManager\b", "NsdManager"),
    (r"\bWifiManager\b", "WifiManager"),
]
ANDROID_NET = re.compile(r"\bandroid\.net\.(\w+)")
# what LoopbackConnector.java may import
CONNECTOR_IMPORTS = {
    "java.io.IOException", "java.io.InputStream", "java.io.OutputStream",
    "java.net.InetAddress", "java.net.InetSocketAddress", "java.net.Socket",
}
NETWORK_PERMISSIONS_OK = {"android.permission.INTERNET"}
NETWORK_PERMISSION_RE = re.compile(
    r"android\.permission\.(INTERNET|ACCESS_NETWORK_STATE|ACCESS_WIFI_STATE|CHANGE_NETWORK_STATE|CHANGE_WIFI_STATE|"
    r"CHANGE_WIFI_MULTICAST_STATE|NEARBY_WIFI_DEVICES|TETHER_PRIVILEGED|CONNECTIVITY_INTERNAL|"
    r"MANAGE_NETWORK_POLICY)\b")


COMMENTS = re.compile(r'("(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\')|/\*.*?\*/|//[^\n]*', re.S)


def strip(text):
    """The code without its comments (string literals kept: a "//" in one is not a comment)."""
    return COMMENTS.sub(lambda m: m.group(1) or "\n" * m.group(0).count("\n"), text)


def check_sources(problems):
    files = sorted(SOURCES.rglob("*.java"))
    if not files:
        problems.append(f"no Java sources under {SOURCES}")
    for path in files:
        rel = path.relative_to(SOURCES).as_posix()
        code = strip(path.read_text(encoding="utf-8"))
        if rel == CONNECTOR:
            continue
        for pattern, name in FORBIDDEN:
            if re.search(pattern, code):
                problems.append(f"{rel}: names {name}; only {CONNECTOR.rsplit('/', 1)[1]} may open a socket")
        for m in ANDROID_NET.finditer(code):
            if m.group(1) not in ANDROID_NET_OK:
                problems.append(f"{rel}: uses android.net.{m.group(1)}")
        for m in re.finditer(r"^\s*import\s+android\.net\.\*", code, re.M):
            problems.append(f"{rel}: imports android.net.*")


def check_connector(problems):
    path = SOURCES / CONNECTOR
    if not path.exists():
        # (the relay is not in this tree: nothing is allowed to open a socket at all)
        return
    code = strip(path.read_text(encoding="utf-8"))
    name = CONNECTOR.rsplit("/", 1)[1]
    imports = set(re.findall(r"^\s*import\s+([\w.]+);", code, re.M))
    for imp in sorted(imports - CONNECTOR_IMPORTS):
        problems.append(f"{name}: imports {imp}, which is not on the list")
    for pattern, what in [
        (r"\bServerSocket\b", "ServerSocket"), (r"\bDatagram\w*", "Datagram*"), (r"\bSSL\w+", "SSL*"),
        (r"\bgetByName\b", "getByName"), (r"\bgetAllByName\b", "getAllByName"), (r"\bgetLocalHost\b", "getLocalHost"),
        (r"\bNetworkInterface\b", "NetworkInterface"), (r"\bSocketChannel\b", "SocketChannel"),
        (r"\bbind\s*\(", "bind()"), (r"\blisten\s*\(", "listen()"), (r"\baccept\s*\(", "accept()"),
        (r"\bURL\b", "URL"),
    ]:
        if re.search(pattern, code):
            problems.append(f"{name}: uses {what}")
    if len(re.findall(r"\.connect\s*\(", code)) != 1:
        problems.append(f"{name}: must make exactly one connect")
    if not re.search(r"new\s+Socket\s*\(\s*\)", code) or re.search(r"new\s+Socket\s*\(\s*[^\s)]", code):
        problems.append(f"{name}: sockets must be made with new Socket() (no host or port)")
    if not re.search(r'HOST\s*=\s*"127\.0\.0\.1"\s*;', code):
        problems.append(f"{name}: HOST must be the literal \"127.0.0.1\"")
    if not re.search(r"getByAddress\s*\(\s*new\s+byte\s*\[\s*\]\s*\{\s*127\s*,\s*0\s*,\s*0\s*,\s*1\s*\}\s*\)", code):
        problems.append(f"{name}: the address must be built from the bytes 127, 0, 0, 1")
    if not re.search(r"!\s*HOST\.equals\s*\(\s*host\s*\)", code):
        problems.append(f"{name}: connect() must refuse every host but HOST")
    if not re.search(r"new\s+InetSocketAddress\s*\(\s*loopback\s*,\s*port\s*\)", code):
        problems.append(f"{name}: the connect must go to the loopback address and the given port")


def check_permissions(path, problems):
    text = Path(path).read_text(encoding="utf-8")
    for m in sorted(set(NETWORK_PERMISSION_RE.findall(text))):
        full = "android.permission." + m
        if full not in NETWORK_PERMISSIONS_OK:
            problems.append(f"{path}: the APK asks for {full}; only INTERNET (loopback only) is allowed")


def main():
    return report(sys.argv[1:])


def report(args):
    global SOURCES
    problems = []
    permissions = None
    while args:
        if args[0] == "--sources" and len(args) >= 2:
            SOURCES = Path(args[1])
        elif args[0] == "--permissions" and len(args) >= 2:
            permissions = args[1]
        else:
            print(__doc__)
            return 2
        args = args[2:]
    check_sources(problems)
    check_connector(problems)
    if permissions:
        check_permissions(permissions, problems)
    for p in problems:
        print(p)
    if problems:
        return 1
    print("loopback only: no network API outside LoopbackConnector.java, and it connects to 127.0.0.1 only")
    return 0


if __name__ == "__main__":
    sys.exit(main())
