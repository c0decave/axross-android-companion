#!/usr/bin/env python3
"""scripts/ci/check_app_dex.py against crafted dex files (and the debug APK, when it is built):

    python3 -I scripts/ci/test_app_dex.py [FILE.apk]

Each case is a small dex built like test_dexrefs.py builds them; the one
class that may open a socket (relay/LoopbackConnector) must pass with its
socket, and every other way to a network - the bypasses a name check in the
sources cannot see - must be found in the compiled code.
"""
import sys
import warnings
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_app_dex as chk  # noqa: E402
import dexrefs  # noqa: E402
import test_dexrefs as T  # noqa: E402

P = "Lio/github/c0decave/axross/"
APP = P + "companion/Thing;"
CONN = P + "companion/relay/LoopbackConnector;"
CONN_INNER = P + "companion/relay/LoopbackConnector$SocketPipe;"
FAILED = []


def case(name, cond, detail=""):
    print(("ok   " if cond else "FAIL ") + name + (f": {detail}" if not cond and detail else ""))
    if not cond:
        FAILED.append(name)


def findings(classes):
    out = []
    for cls, r in sorted(dexrefs.Dex(T.build(classes)).classes().items()):
        out += chk.check_class("t", cls, r)
    return out


def refused(name, classes, word):
    f = findings(classes)
    case(name, any(word in x for x in f), f"findings {f}")


def ok(name, classes):
    f = findings(classes)
    case(name, f == [], f)


def calls(cls, owner, member, method="m"):
    return [(cls, [(method, 1, T.invoke(owner, member))])]


def uses_type(cls, typ):
    return [(cls, [("m", 1, [0x22, ("type", typ), T.RET])])]


def string(cls, text):
    return [(cls, [("m", 1, [0x1A, ("string", text), T.RET])])]


def main():
    warnings.simplefilter("ignore", UserWarning)
    ok("an app class doing app things", calls(APP, "Landroid/util/Log;", "d"))
    # the one class: its socket, address and exceptions; nothing more
    for owner, member in [("Ljava/net/Socket;", "connect"), ("Ljava/net/Socket;", "<init>"),
                          ("Ljava/net/InetAddress;", "getByAddress"), ("Ljava/net/InetSocketAddress;", "<init>"),
                          ("Ljava/net/Socket;", "setSoTimeout")]:
        ok(f"the connector uses {owner}->{member}", calls(CONN, owner, member))
    ok("the connector's nested class uses the socket", calls(CONN_INNER, "Ljava/net/Socket;", "close"))
    ok("the connector may name 127.0.0.1", string(CONN, "127.0.0.1"))
    refused("the connector with a name lookup", calls(CONN, "Ljava/net/InetAddress;", "getByName"), "name lookup")
    refused("the connector with getAllByName", calls(CONN, "Ljava/net/InetAddress;", "getAllByName"), "name lookup")
    refused("the connector binding", calls(CONN, "Ljava/net/Socket;", "bind"), "bind")
    refused("the connector with a server socket", uses_type(CONN, "Ljava/net/ServerSocket;"), "network API")
    refused("the connector with a datagram socket", uses_type(CONN, "Ljava/net/DatagramSocket;"), "network API")
    refused("the connector with a URL", uses_type(CONN, "Ljava/net/URL;"), "network API")
    refused("the connector with an HTTP connection", uses_type(CONN, "Ljava/net/HttpURLConnection;"), "network API")
    refused("the connector with a socket channel", uses_type(CONN, "Ljava/nio/channels/SocketChannel;"), "network API")
    refused("the connector with an SSL socket", uses_type(CONN, "Ljavax/net/ssl/SSLSocket;"), "network API")
    refused("the connector with Os.socket", calls(CONN, "Landroid/system/Os;", "socket"), "platform socket")
    refused("the connector loading code", uses_type(CONN, "Ldalvik/system/DexClassLoader;"), "code loading")
    refused("the connector with Class.forName", calls(CONN, "Ljava/lang/Class;", "forName"), "Class;->forName")
    refused("a lookalike class is no connector", calls(P + "companion/relay/LoopbackConnectorX;", "Ljava/net/Socket;", "connect"), "network API")
    refused("a connector in another package is no connector", calls(P + "companion/LoopbackConnector;", "Ljava/net/Socket;", "connect"), "network API")
    # everything else
    for typ in ["Ljava/net/Socket;", "Ljava/net/ServerSocket;", "Ljava/net/InetAddress;", "Ljava/net/URL;", "Ljava/net/URI;",
                "Ljava/net/HttpURLConnection;", "Ljava/net/DatagramSocket;", "Ljavax/net/ssl/SSLContext;",
                "Ljavax/net/SocketFactory;", "Ljava/nio/channels/SocketChannel;", "Ljava/nio/channels/Selector;",
                "Ljava/nio/channels/spi/SelectorProvider;", "Landroid/net/ConnectivityManager;", "Landroid/net/wifi/WifiManager;",
                "Landroid/net/http/HttpResponseCache;", "Landroid/net/sip/SipManager;", "Landroid/net/Network;",
                "Landroid/net/nsd/NsdManager;", "Landroid/webkit/WebView;", "Landroid/bluetooth/BluetoothSocket;",
                "Landroid/app/DownloadManager;", "Lcom/android/okhttp/OkHttpClient;", "Lokhttp3/OkHttpClient;"]:
        refused(f"an app class using {typ}", uses_type(APP, typ), "network API")
    for typ in ["Ljava/net/Socket;", "Landroid/net/ConnectivityManager;", "Ljavax/net/ssl/SSLSocket;"]:
        refused(f"a helper class using {typ}", uses_type(P + "mirror/Thing;", typ), "network API")
    ok("the app may use content URIs", uses_type(APP, "Landroid/net/Uri;"))
    ok("the app may use the on-phone sockets", uses_type(APP, "Landroid/net/LocalSocket;"))
    ok("a helper may use the on-phone sockets", uses_type(P + "mirror/Thing;", "Landroid/net/LocalServerSocket;"))
    ok("the app may use file channels", uses_type(APP, "Ljava/nio/channels/FileChannel;"))
    # android.system: sockets, name lookup, exec - in the helpers too
    for member in ["socket", "socketpair", "connect", "bind", "listen", "accept", "getaddrinfo", "sendto", "recvfrom",
                   "getsockname", "setsockopt", "execv", "execve", "if_nametoindex", "inet_pton"]:
        refused(f"Os.{member} in an app class", calls(APP, "Landroid/system/Os;", member), "platform socket")
        refused(f"Os.{member} in a helper class", calls(P + "display/Thing;", "Landroid/system/Os;", member), "platform socket")
    refused("StructAddrinfo", uses_type(P + "mirror/Thing;", "Landroid/system/StructAddrinfo;"), "platform socket")
    refused("a netlink socket address", uses_type(P + "mirror/Thing;", "Landroid/system/NetlinkSocketAddress;"), "platform socket")
    refused("any android.system type in an app class", calls(APP, "Landroid/system/Os;", "open"), "only the helpers")
    ok("a helper's Os.open and Os.setsid", [(P + "mirror/Uhid;", [("m", 1, T.invoke("Landroid/system/Os;", "open") + T.invoke("Landroid/system/Os;", "setsid"))])])
    # code loading, reflection, processes, native code (the app's own classes)
    for typ in ["Ldalvik/system/DexClassLoader;", "Ldalvik/system/PathClassLoader;", "Ldalvik/system/InMemoryDexClassLoader;",
                "Ldalvik/system/DexFile;", "Ljava/lang/ClassLoader;", "Ljava/lang/reflect/Proxy;", "Ljava/lang/invoke/MethodHandle;"]:
        refused(f"an app class using {typ}", uses_type(APP, typ), "code loading")
    for owner, member in [("Ljava/lang/Class;", "forName"), ("Ljava/lang/Class;", "getClassLoader"),
                          ("Ljava/lang/Runtime;", "exec"), ("Ljava/lang/Runtime;", "loadLibrary"), ("Ljava/lang/System;", "load"),
                          ("Ljava/lang/System;", "loadLibrary"), ("Ljava/lang/ProcessBuilder;", "start"),
                          ("Landroid/os/ParcelFileDescriptor;", "createSocketPair"),
                          ("Landroid/os/ParcelFileDescriptor;", "createReliableSocketPair")]:
        refused(f"an app class calling {owner}->{member}", calls(APP, owner, member), "calls")
    for op, units in {"invoke-polymorphic": [0xFA, ("method", "Ljava/lang/invoke/MethodHandle;", "invokeExact"), 0, 0, T.RET],
                      "invoke-custom": [0xFC, 0, 0, T.RET], "const-method-handle": [0xFE, 0, T.RET]}.items():
        refused(f"{op} in an app class", [(APP, [("m", 1, units)])], op)
    refused("a native method in an app class", [(APP, [("n", 0x100 | 1, None)])], "native method")
    for src in ["MediaPlayer", "MediaExtractor", "MediaMetadataRetriever"]:
        refused(f"{src}.setDataSource", calls(APP, f"Landroid/media/{src};", "setDataSource"), "URL source")
    # strings
    for text in ["connectivity", "wifi", "wifip2p", "download", "servicediscovery", "bluetooth"]:
        refused(f"the system service {text!r} by string", string(APP, text), "system service")
    for text in ["https://example.org/x", "http://x", "ftp://x", "ws://x", "java.net.Socket", "java/net/Socket", "android.system.Os",
                 "android.net.ConnectivityManager", "dalvik.system.DexClassLoader", "android.webkit.WebView",
                 "com.android.okhttp.OkHttpClient"]:
        refused(f"the string {text!r}", string(APP, text), "string")
    for text in ["forName", "loadClass", "createSocketPair", "dalvik.system.PathClassLoader", "ProcessBuilder"]:
        refused(f"the reflection string {text!r}", string(APP, text), "string")
    ok("an ordinary string", string(APP, "the phone says hello"))
    ok("android.net.Uri as a string", string(APP, "android.net.Uri"))
    # the debug APK, when given
    if len(sys.argv) > 1:
        bad, n = chk.check_apk(sys.argv[1])
        case(f"the APK {Path(sys.argv[1]).name} ({n} classes)", not bad and n > 100, bad[:3])
    if FAILED:
        print(f"{len(FAILED)} case(s) failed: {FAILED}")
        return 1
    print("test_app_dex: ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
