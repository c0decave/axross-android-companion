#!/usr/bin/env python3
"""The app's network rule (docs/SECURITY.md, "Network: loopback only"), checked in the built APK.

    python3 -I scripts/ci/check_app_dex.py FILE.apk [FILE.apk ...]

scripts/ci/check_loopback_only.py reads the sources by NAME; a name can be
hidden (a unicode escape, a computed class name, an API nobody listed). This
reads what is COMPILED: the dex of the APK, with scripts/ci/dexrefs.py - every
type, method, field and string that each class's code refers to, instruction
by instruction. The framework is not in the dex, so only the app's own
classes (the app, its three ADB helpers, whatever a library would add) are
looked at, and each of them must not refer to:

- java.net, javax.net, java.nio.channels (but FileChannel and the plain
  byte channels), android.net but Uri and the on-phone local sockets,
  android.webkit, the platform's okhttp, android.bluetooth,
  DownloadManager, a media source by URL - with ONE exception: the class
  relay/LoopbackConnector (and its nested classes) may refer to
  java.net.Socket, InetAddress, InetSocketAddress, and the exceptions they
  throw. Nothing else in the APK touches a socket or an address;
- android.system's sockets and name lookup (Os.socket, connect, bind,
  getaddrinfo, ..., Os.exec*, StructAddrinfo, Netlink/Packet addresses) -
  in any class, the helpers too; the app's own classes (not the helpers')
  refer to no android.system type at all;
- in the app's own classes (the helpers have their own rules, in
  check_helpers_in_apk.py): code loading and reflection by name
  (dalvik.system, ClassLoader, Class.forName, java.lang.invoke, a dynamic
  proxy, invoke-polymorphic / invoke-custom, method handles), a process
  (ProcessBuilder, Runtime.exec), native code (System.load, a native
  method), ParcelFileDescriptor socket pairs, a network system service
  named by a string ("connectivity", "download", "wifip2p", ...), and a
  string that names a network API or holds a URL (data for another app).

What it is: a check against accidents and review slips, a stronger one than
the names in the sources. A class name built at run time is not in any
string: no static check proves the rule; the manifest (INTERNET only), the
review of the one connector and the sealed relay's own rules are the rest.

Exits 1 with one line per finding (each also an error annotation).
"""
import re
import struct
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import dexrefs  # noqa: E402

PACKAGE = "io/github/c0decave/axross/"
HELPER_PREFIXES = tuple(f"L{PACKAGE}{h}/" for h in ("audio", "mirror", "display", "clipboard"))
CONNECTOR = f"L{PACKAGE}companion/relay/LoopbackConnector"
# and what it may not call even of those: a name lookup, a bind
CONNECTOR_MEMBERS_NOT = re.compile(
    r"^(Ljava/net/InetAddress;->(getByName|getAllByName|getLocalHost|getHostName|getCanonicalHostName)|"
    r"Ljava/net/InetSocketAddress;->(createUnresolved|getHostName)|Ljava/net/Socket;->(bind|getChannel))$")
# what the connector (and its nested classes) may refer to below java.net: the one socket, the one address
CONNECTOR_NET_OK = {
    "Ljava/net/Socket;", "Ljava/net/InetAddress;", "Ljava/net/InetSocketAddress;", "Ljava/net/SocketAddress;",
    "Ljava/net/SocketException;", "Ljava/net/SocketTimeoutException;", "Ljava/net/UnknownHostException;",
    "Ljava/net/ConnectException;", "Ljava/net/NoRouteToHostException;", "Ljava/net/PortUnreachableException;",
}
NETWORK_TYPES = (
    "Ljava/net/", "Ljavax/net/", "Landroid/net/", "Landroid/webkit/", "Lcom/android/okhttp/", "Lokhttp3/",
    "Landroid/bluetooth/", "Landroid/app/DownloadManager", "Ljava/nio/channels/",
)
# (the on-phone sockets and the content URIs; plain byte channels and files are no network)
NETWORK_OK = {
    "Landroid/net/Uri;", "Landroid/net/Uri$Builder;", "Landroid/net/LocalSocket;", "Landroid/net/LocalServerSocket;",
    "Landroid/net/LocalSocketAddress;", "Landroid/net/LocalSocketAddress$Namespace;", "Landroid/net/Credentials;",
    "Ljava/nio/channels/FileChannel;", "Ljava/nio/channels/FileLock;", "Ljava/nio/channels/Channels;",
    "Ljava/nio/channels/ReadableByteChannel;", "Ljava/nio/channels/WritableByteChannel;",
    "Ljava/nio/channels/ClosedChannelException;", "Ljava/nio/channels/FileChannel$MapMode;",
    "Ljava/nio/channels/OverlappingFileLockException;",
}
NETWORK_MEMBERS = (
    "Landroid/media/MediaPlayer;->setDataSource", "Landroid/media/MediaExtractor;->setDataSource",
    "Landroid/media/MediaMetadataRetriever;->setDataSource",
)
# android.system: its sockets, name lookup and exec, wherever they are (the helpers too)
OS_MEMBERS = re.compile(
    r"^Landroid/system/Os;->(socket|socketpair|connect|bind|listen|accept|getaddrinfo|sendto|recvfrom|"
    r"getsockname|getpeername|getsockopt|setsockopt|shutdown|if_nametoindex|if_indextoname|inet_pton|inet_ntop|"
    r"android_getaddrinfo|execv|execve|getifaddrs|sendfile)$")
OS_TYPES = ("Landroid/system/StructAddrinfo;", "Landroid/system/NetlinkSocketAddress;",
            "Landroid/system/PacketSocketAddress;", "Landroid/system/StructIfaddrs;", "Landroid/system/StructGroupReq;",
            "Landroid/system/StructGroupSourceReq;")
# the app's own classes: code loading, reflection by name, processes, native code
LOADER_TYPES = ("Ldalvik/system/", "Ljava/lang/ClassLoader;", "Ljava/lang/reflect/Proxy;", "Ljava/lang/invoke/")
OWN_MEMBERS = re.compile(
    r"^(Ljava/lang/Class;->(forName|getClassLoader)|Ljava/lang/Runtime;->(exec|load|loadLibrary)|"
    r"Ljava/lang/System;->load|Ljava/lang/ProcessBuilder;->|"
    r"Landroid/os/ParcelFileDescriptor;->(createSocketPair|createReliableSocketPair|fromSocket|fromDatagramSocket)|"
    r"Landroid/content/Context;->(getSystemServiceName))")
SERVICES = {"connectivity", "wifi", "wifip2p", "wifiaware", "wifirtt", "download", "servicediscovery", "nsd",
            "ethernet", "tethering", "netstats", "network_stats", "netpolicy", "vpn_management", "bluetooth",
            "bluetooth_manager", "wifi_rtt"}
NETWORK_STRINGS = re.compile(
    r"java[./]net[./]|javax[./]net[./]|java[./]nio[./]channels|android[./]net[./](?!Local|Credentials|Uri)"
    r"|android[./]system[./]|android[./]bluetooth|okhttp|android[./]webkit|DownloadManager|dalvik[./]system"
    r"|\b(https?|ftp|wss?)://")
# a name of the class loading / process / native API as a string (reflection)
REFLECT_STRINGS = re.compile(r"\bforName\b|\bloadClass\b|\bloadLibrary\b|\bcreateSocketPair\b|ClassLoader|ProcessBuilder|\bexec[a-z]*\b")


def annotate(msg):
    print(f"::error title=check_app_dex::{msg}")


def owners(r):
    return r.types | {m.split("->", 1)[0] for m in r.members}


def is_helper(cls):
    return cls.startswith(HELPER_PREFIXES)


def is_connector(cls):
    return cls == CONNECTOR + ";" or cls.startswith(CONNECTOR + "$")


def check_class(where, cls, r):
    bad = []
    helper = is_helper(cls)
    connector = is_connector(cls)
    for t in sorted(owners(r)):
        if t.startswith(NETWORK_TYPES) and t not in NETWORK_OK:
            if connector and t in CONNECTOR_NET_OK:
                continue
            bad.append(f"{where}: {cls} refers to the network API {t}"
                       + ("" if not connector else " (the connector may only use Socket, InetAddress, InetSocketAddress)"))
        if t in OS_TYPES:
            bad.append(f"{where}: {cls} refers to {t} (a platform socket or name lookup)")
        if not helper and t.startswith("Landroid/system/"):
            bad.append(f"{where}: the app's {cls} refers to {t} (only the helpers use android.system)")
    for m in sorted(r.members):
        if connector and CONNECTOR_MEMBERS_NOT.match(m):
            bad.append(f"{where}: {cls} calls {m} (a name lookup or a bind; the connector only connects to the loopback bytes)")
        if OS_MEMBERS.match(m):
            bad.append(f"{where}: {cls} calls {m} (a platform socket, name lookup or exec)")
        if m.startswith(NETWORK_MEMBERS):
            bad.append(f"{where}: {cls} uses a network API ({m}: a URL source)")
    if helper:
        # (the rest: check_helpers_in_apk.py)
        return bad
    for t in sorted(owners(r)):
        if t.startswith(LOADER_TYPES):
            bad.append(f"{where}: the app's {cls} refers to {t} (code loading or reflection)")
    for m in sorted(r.members):
        if OWN_MEMBERS.match(m):
            bad.append(f"{where}: the app's {cls} calls {m}")
    for op in sorted(r.special):
        bad.append(f"{where}: the app's {cls} uses {op} (a method handle or call site)")
    for n in sorted(r.native):
        bad.append(f"{where}: the app's {cls} has a native method {n}")
    for s in sorted(r.strings):
        if s in SERVICES:
            bad.append(f"{where}: the app's {cls} names the system service {s!r} (a network service by string)")
        elif NETWORK_STRINGS.search(s) and not (connector and re.fullmatch(r"127\.0\.0\.1", s)):
            bad.append(f"{where}: the app's {cls} names a network API or a URL in a string: {s[:80]!r}")
        elif REFLECT_STRINGS.search(s) and re.fullmatch(r"[A-Za-z_.$]+", s):
            bad.append(f"{where}: the app's {cls} names a reflection or process API in a string: {s[:80]!r}")
    return bad


def check_apk(path):
    try:
        classes = dexrefs.classes_of(path)
    except (ValueError, OSError, zipfile.BadZipFile, struct.error, IndexError, UnicodeDecodeError) as e:
        return [f"{path}: its dex could not be read: {e}"], 0
    name = Path(path).name
    bad = []
    for cls, r in sorted(classes.items()):
        bad += check_class(name, cls, r)
    if not any(c.startswith(f"L{PACKAGE}") for c in classes):
        bad.append(f"{name}: none of the app's classes ({PACKAGE}) is in its dex")
    return bad, len(classes)


def main(argv):
    if not argv:
        print(__doc__)
        return 2
    bad = []
    for f in argv:
        if not Path(f).is_file():
            bad.append(f"{f}: missing")
            continue
        found, n = check_apk(f)
        bad += found
        print(f"{Path(f).name}: {n} classes read")
    for b in bad:
        print(b)
        annotate(b)
    if not bad:
        print("app dex: no class but LoopbackConnector refers to a socket, an address, a name lookup, code loading or a URL")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
