#!/usr/bin/env python3
"""The app's network rule (docs/SECURITY.md, "Network: loopback only"), checked.

    python3 -I scripts/ci/check_loopback_only.py [--sources DIR | --root DIR] [--permissions FILE] [--apk FILE]

The rule: the only socket the app ever opens is ONE TCP connect to 127.0.0.1,
made by the sealed adb relay after its adb check. No listening socket, no
other address, no name lookup, no HTTP.

What this is: a CI check against accidents and review slips, by NAME. It
cannot prove the rule (a determined author could still find a way no pattern
names); the barriers that do not depend on this script are the manifest
(INTERNET is the only network permission), review of the one connector, and
the permission/APK checks below. It closes the usual ways round a name check:

- in the app's sources (every source set of android/app but the tests: main,
  debug, release, any other; *.java and *.kt) no file but
  relay/LoopbackConnector.java names a network API: java.net, javax.net,
  socket channels, android.net other than Uri and the local
  (abstract, on-phone) sockets, okhttp, URL, HttpURLConnection, Socket,
  ServerSocket, DatagramSocket, InetAddress, NetworkInterface, WebView,
  android.webkit, org.apache.http, DownloadManager, ConnectivityManager,
  NsdManager, WifiManager;
- nor any way to reach those or a network without naming them: reflection by
  computed name (Class.forName, ClassLoader, loadClass, java.lang.invoke,
  Proxy, getClass().getMethod(...)), a child process (ProcessBuilder,
  Runtime.exec; a child of an INTERNET app inherits the network), media
  players and data sources that open URLs (MediaPlayer, MediaExtractor,
  MediaMetadataRetriever, setDataSource), and native code (System.load,
  System.loadLibrary, a native method, *.so/*.c/*.cpp files, jniLibs, a
  CMake/ndk build in the Gradle files);
- relay/LoopbackConnector.java imports only the classes it needs (Socket,
  InetAddress, InetSocketAddress, the streams), makes exactly one connect,
  from a socket made without arguments, to the address built from the bytes
  127.0.0.1 (no getByName/getAllByName/getLocalHost), and the only host it
  accepts is the literal "127.0.0.1";
- with --apk FILE: no lib/ directory (no native code) in the APK;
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
APP_MAIN = ROOT / "android/app/src/main/java"
# (None: the app's own source sets; --sources DIR: that tree only, for the tests)
SOURCES = None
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
    (r"\bandroid\.webkit\b", "android.webkit"),
    (r"\borg\.apache\.http\b|\bHttpClient\b", "Apache HTTP"),
    (r"(?<![A-Za-z.])URL\b", "URL"),
    (r"\b(Https?)?URLConnection\b", "URLConnection"),
    # reaching a class without naming it, or running something else
    (r"\bClass\s*\.\s*forName\b", "Class.forName"),
    (r"\bClassLoader\b|\bloadClass\s*\(", "a class loader"),
    (r"\bjava\.lang\.invoke\b|\bMethodHandles?\b|\bVarHandle\b", "java.lang.invoke"),
    (r"\bProxy\s*\.\s*newProxyInstance\b|\bjava\.lang\.reflect\.Proxy\b", "a dynamic proxy"),
    (r"\.\s*getClass\s*\(\s*\)\s*\.\s*get(Declared)?(Method|Constructor|Field)s?\b", "reflection on a computed class"),
    (r"\bProcessBuilder\b", "ProcessBuilder"),
    (r"\bRuntime\s*\.\s*getRuntime\b|\bRuntime\.exec\b|(?<![A-Za-z])exec\s*\(", "a child process"),
    (r"\bMedia(Player|Extractor|MetadataRetriever|DataSource)\b|\bsetDataSource\s*\(|\bExoPlayer\b", "a media data source"),
    (r"\bSystem\s*\.\s*load(Library)?\s*\(|\bRuntime\s*\.[^;]*\bload(Library)?\s*\(", "native code (System.load)"),
    (r"(?<![A-Za-z])native\s+[A-Za-z<]", "a native method"),
]
# of the FORBIDDEN names, the ones the connector must not use either (the others, java.net's sockets, it needs)
CONNECTOR_ALSO = {"android.webkit", "Apache HTTP", "URLConnection", "Class.forName", "a class loader", "java.lang.invoke",
                  "a dynamic proxy", "reflection on a computed class", "ProcessBuilder", "a child process",
                  "a media data source", "native code (System.load)", "a native method", "HttpURLConnection",
                  "HttpsURLConnection", "okhttp", "URL"}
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


def source_files():
    """(root, path) of every source the rule covers: with --sources one tree, else every source set of the app but the tests."""
    if SOURCES is not None:
        return [(SOURCES, p) for p in sorted(list(SOURCES.rglob("*.java")) + list(SOURCES.rglob("*.kt")))]
    out = []
    for sets in sorted((ROOT / "android/app/src").iterdir()):
        if sets.name in ("test", "androidTest", "testFixtures") or not sets.is_dir():
            continue
        for lang in ("java", "kotlin"):
            root = sets / lang
            if root.is_dir():
                out += [(root, p) for p in sorted(list(root.rglob("*.java")) + list(root.rglob("*.kt")))]
    return out


NATIVE_SUFFIXES = {".so", ".c", ".cc", ".cpp", ".cxx", ".h", ".hpp", ".s", ".asm", ".a"}


def check_native(problems):
    """No native code in the tree: no jniLibs, sources, CMake or ndk build."""
    roots = [SOURCES] if SOURCES is not None else [ROOT / "android/app"]
    for base in roots:
        for path in sorted(base.rglob("*")):
            parts = path.relative_to(base).parts
            if "build" in parts or not path.is_file():
                continue
            rel = path.relative_to(base).as_posix()
            if path.suffix.lower() in NATIVE_SUFFIXES or path.name in ("CMakeLists.txt", "Android.mk", "Application.mk") \
                    or "jniLibs" in parts:
                problems.append(f"{rel}: native code ({path.suffix or path.name}); the app has none")
            if path.name.endswith((".gradle", ".gradle.kts")):
                text = strip(path.read_text(encoding="utf-8"))
                if re.search(r"\bexternalNativeBuild\b|\bndkBuild\b|\bcmake\s*\{|\bjniLibs\b|\bndk\s*\{", text):
                    problems.append(f"{rel}: a native build in the Gradle file")


def check_apk(path, problems):
    import zipfile
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if name.startswith("lib/"):
                problems.append(f"{path}: {name}: native code in the APK")


def check_sources(problems):
    files = source_files()
    if not files:
        problems.append(f"no sources under {SOURCES or 'android/app/src'}")
    for root, path in files:
        rel = path.relative_to(root).as_posix()
        code = strip(path.read_text(encoding="utf-8"))
        if rel == CONNECTOR and (SOURCES is not None or root == APP_MAIN):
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
    path = (SOURCES or APP_MAIN) / CONNECTOR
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
    body = re.sub(r"^\s*import\s+[\w.]+;", "", code, flags=re.M)
    if re.search(r"\bjava\.net\.", body) or re.search(r"\bjavax\.net\.", body):
        problems.append(f"{name}: a fully qualified java.net name outside the import list")
    for pattern, what in FORBIDDEN:
        if what in CONNECTOR_ALSO and re.search(pattern, code):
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
    global SOURCES, ROOT, APP_MAIN
    problems = []
    permissions = None
    apk = None
    while args:
        if args[0] == "--sources" and len(args) >= 2:
            SOURCES = Path(args[1])
        elif args[0] == "--permissions" and len(args) >= 2:
            permissions = args[1]
        elif args[0] == "--root" and len(args) >= 2:
            # (the tests: a tree laid out like the repository, android/app/src/<source set>/...)
            ROOT = Path(args[1])
            APP_MAIN = ROOT / "android/app/src/main/java"
        elif args[0] == "--apk" and len(args) >= 2:
            apk = args[1]
        else:
            print(__doc__)
            return 2
        args = args[2:]
    check_sources(problems)
    check_connector(problems)
    check_native(problems)
    if apk:
        check_apk(apk, problems)
    if permissions:
        check_permissions(permissions, problems)
    for p in problems:
        print(p)
    if problems:
        return 1
    print("loopback only: no network API (by name) outside LoopbackConnector.java, and it connects to 127.0.0.1 only")
    return 0


if __name__ == "__main__":
    sys.exit(main())
