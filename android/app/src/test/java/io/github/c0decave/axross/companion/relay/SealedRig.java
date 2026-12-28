package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import io.github.c0decave.axross.companion.protocol.Frame;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Protocol;
import io.github.c0decave.axross.companion.protocol.Requests;
import io.github.c0decave.axross.companion.protocol.Secure;
import io.github.c0decave.axross.companion.protocol.Session;
import io.github.c0decave.axross.companion.protocol.Tokens;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A phone and a computer for the Session tests of the relay: the real Session on one end of a loopback
 * connection (with the phone's key and the computer's pinned), a client on the other that does what buddy does
 * (hello, auth, secure.begin, sealed frames) and, on request, the computer's relay multiplexer. "adbd" is
 * {@link FakeAdbd}.
 */
final class SealedRig implements AutoCloseable {
    static final String TOKEN = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
    static final String CLIENT_NONCE = "a1a2a3a4a5a6a7a8a9b0b1b2b3b4b5b6b7b8b9c0c1c2c3c4c5c6c7c8c9d0d1d2";

    /** An adbd that says AUTH (44 bytes) to the first thing written to each connection and echoes everything written. */
    static final class FakeAdbd implements Connector {
        final List<AdbdPipe> pipes = Collections.synchronizedList(new ArrayList<AdbdPipe>());
        final AtomicInteger connects = new AtomicInteger();
        volatile boolean refuse;

        final class AdbdPipe extends MemPipe {
            private boolean answered;

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                super.write(b, off, len);
                boolean first;
                synchronized (this) {
                    first = !answered;
                    answered = true;
                }
                if (first) {
                    java.nio.ByteBuffer h = java.nio.ByteBuffer.allocate(24 + 20).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    h.putInt(AdbGate.AUTH).putInt(1).putInt(0).putInt(20).putInt(0).putInt(~AdbGate.AUTH);
                    h.put(new byte[20]);
                    feed(h.array());
                }
                feed(Arrays.copyOfRange(b, off, off + len));
            }
        }

        @Override
        public Pipe connect(String host, int port, int timeoutMs) throws IOException {
            connects.incrementAndGet();
            if (refuse) {
                throw new IOException("connection refused");
            }
            AdbdPipe p = new AdbdPipe();
            pipes.add(p);
            return p;
        }

        /** The pipes that were not the probe's (the ones that carried bytes beyond the first word). */
        List<AdbdPipe> all() {
            return new ArrayList<>(pipes);
        }
    }

    final KeyPair phoneKey = p256();
    final KeyPair buddyKey = p256();
    final byte[] phonePub = Secure.point((ECPublicKey) phoneKey.getPublic());
    final byte[] buddyPub = Secure.point((ECPublicKey) buddyKey.getPublic());
    final String[][] pinned = {{"p256", Secure.hex(buddyPub)}};
    final Tokens tokens = new Tokens();
    final ScheduledExecutorService pool = Executors.newScheduledThreadPool(8, new java.util.concurrent.ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }
    });
    final FakeAdbd adbd = new FakeAdbd();
    final AtomicBoolean switchOn = new AtomicBoolean(true);
    final AtomicBoolean notificationsOn = new AtomicBoolean(true);
    /** The notifications check itself fails (the NotificationManager throws). */
    volatile boolean notificationsThrow;
    final AtomicInteger changes = new AtomicInteger();
    volatile int lastSessions;
    volatile int lastStreams;
    volatile long lastTraffic;
    final RelayHub hub;
    final List<Client> clients = Collections.synchronizedList(new ArrayList<Client>());
    final List<Session> sessions = Collections.synchronizedList(new ArrayList<Session>());
    private final boolean withHub;

    SealedRig(String buildType) throws Exception {
        this(buildType, true);
    }

    /** {@code withHub} false: a handler without a relay (the method is unknown). */
    SealedRig(String buildType, boolean withHub) throws Exception {
        this.withHub = withHub;
        tokens.add(TOKEN);
        hub = new RelayHub(adbd, new java.util.function.BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return switchOn.get();
            }
        }, new java.util.function.BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                if (notificationsThrow) {
                    throw new SecurityException("the NotificationManager failed");
                }
                return notificationsOn.get();
            }
        }, buildType, new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return System.nanoTime() / 1_000_000L;
            }
        }, pool, pool, new RelayHub.Listener() {
            @Override
            public void changed(int relaySessions, int streams, long traffic) {
                lastSessions = relaySessions;
                lastStreams = streams;
                lastTraffic = traffic;
                changes.incrementAndGet();
            }
        }, Link.QUIET);
        final Secure.Identity me = new Secure.Identity() {
            @Override
            public String alg() {
                return "p256";
            }

            @Override
            public byte[] publicKey() {
                return phonePub;
            }

            @Override
            public byte[] sign(byte[] m) throws java.security.GeneralSecurityException {
                return SealedRig.sign(phoneKey, m);
            }
        };
        Secure.Pins pins = new Secure.Pins() {
            @Override
            public String[] buddy() {
                String[] v = pinned[0];
                Runnable once = afterPinRead;
                if (once != null) {
                    afterPinRead = null;
                    once.run();
                }
                return v;
            }

            @Override
            public void pin(String alg, byte[] key) {
                pinned[0] = new String[] {alg, Secure.hex(key)};
            }

            @Override
            public void forget() {
                pinned[0] = null;
            }
        };
        Session.install(me, pins, null);
    }

    /** Runs once, right after the next read of the pinned key (what pinCurrent asks): a test closes the session there. */
    volatile Runnable afterPinRead;

    /** What SecureGlue.forget does to the pairing (the pin goes). */
    void forgetPairing() {
        pinned[0] = null;
    }

    private final Session.Handler handler = new Session.Handler() {
        @Override
        public Map<String, Object> hello(Session session, Requests.Hello hello) {
            return Json.obj("app", Protocol.APP, "capabilities", new ArrayList<Object>(Arrays.asList("status")));
        }

        @Override
        public void handle(Session session, Session.Call call) {
            call.ok(Json.obj("method", call.method));
        }

        @Override
        public void closed(Session session) {
        }

        @Override
        public RelayHub relay() {
            return withHub ? hub : null;
        }
    };

    /** A new connection: the Session on the phone's end is running, the client is not yet past anything. */
    Client connect() throws Exception {
        Socket client;
        Socket server;
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            client = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
            server = listener.accept();
        }
        final Socket s = server;
        Session session = new Session(new Session.Transport() {
            @Override
            public InputStream input() throws IOException {
                return s.getInputStream();
            }

            @Override
            public OutputStream output() throws IOException {
                return s.getOutputStream();
            }

            @Override
            public void close() {
                try {
                    s.close();
                } catch (IOException ignored) {
                    // (closed)
                }
            }
        }, Protocol.UID_SHELL, tokens, handler, pool, pool, Link.QUIET);
        sessions.add(session);
        pool.execute(new Runnable() {
            @Override
            public void run() {
                session.run();
            }
        });
        Client c = new Client(client, session);
        clients.add(c);
        return c;
    }

    /** buddy's side of one session. */
    final class Client {
        final Socket socket;
        final Session session;
        final InputStream in;
        final OutputStream out;
        final Object writeLock = new Object();
        final List<Map<String, Object>> responses = Collections.synchronizedList(new ArrayList<Map<String, Object>>());
        final List<Map<String, Object>> events = Collections.synchronizedList(new ArrayList<Map<String, Object>>());
        Secure.Half c2s;
        Secure.Half s2c;
        Map<String, Object> helloResult;
        long nextId = 3;
        volatile RelayMux computer;
        /** Every RST the phone sent, as "code:text". */
        final List<String> rstTexts = Collections.synchronizedList(new ArrayList<String>());
        final SealedRig.Log computerLog = new SealedRig.Log();
        volatile boolean readerEnded;
        volatile Exception readerFailure;
        private byte[] helloText;

        Client(Socket socket, Session session) throws IOException {
            this.socket = socket;
            this.session = session;
            socket.setSoTimeout(15_000);
            in = socket.getInputStream();
            out = socket.getOutputStream();
        }

        private void sendPlain(Map<String, Object> request) throws IOException {
            out.write(Frame.json(Json.write(request)));
            out.flush();
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> plainResponse() throws Exception {
            Frame f = Frame.read(in, Frame.MAX_LENGTH);
            return Json.parseObject(f.text());
        }

        /** hello and auth (plain). */
        @SuppressWarnings("unchecked")
        Map<String, Object> handshake() throws Exception {
            sendPlain(Json.obj("id", 1L, "method", "hello", "params", Json.obj("protocols", Arrays.asList(2L),
                    "client_nonce", CLIENT_NONCE, "token_id", Tokens.id(TOKEN), "client_version", "9.9")));
            Frame f = Frame.read(in, Frame.MAX_LENGTH);
            helloText = f.text().getBytes(StandardCharsets.UTF_8);
            Map<String, Object> r = Json.parseObject(f.text());
            assertEquals(Json.write(r), true, r.get("ok"));
            helloResult = (Map<String, Object>) r.get("result");
            String companionNonce = (String) ((Map<String, Object>) helloResult.get("auth")).get("companion_nonce");
            sendPlain(Json.obj("id", 2L, "method", "auth", "params",
                    Json.obj("proof", Tokens.clientProof(TOKEN, companionNonce, CLIENT_NONCE))));
            Map<String, Object> a = plainResponse();
            assertEquals(Json.write(a), true, a.get("ok"));
            return helloResult;
        }

        @SuppressWarnings("unchecked")
        List<Object> capabilities() {
            return (List<Object>) helloResult.get("capabilities");
        }

        /** secure.begin: from the answer on both ways are sealed, and the reader thread runs. */
        @SuppressWarnings("unchecked")
        void seal() throws Exception {
            String companionNonce = (String) ((Map<String, Object>) helloResult.get("auth")).get("companion_nonce");
            Secure.Ephemeral eph = new Secure.Ephemeral();
            byte[] challenge = Secure.random(32);
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(helloText);
            byte[] bmsg = Secure.transcript("buddy", CLIENT_NONCE, companionNonce, eph.publicPoint, new byte[0],
                    challenge, "p256", buddyPub, "p256", phonePub, hash);
            long id = nextId++;
            sendPlain(Json.obj("id", id, "method", "secure.begin", "params", Json.obj("buddy_alg", "p256",
                    "buddy_pub", Secure.hex(buddyPub), "client_eph", Secure.hex(eph.publicPoint),
                    "challenge", Secure.hex(challenge), "sig", Secure.hex(SealedRig.sign(buddyKey, bmsg)))));
            Map<String, Object> r = plainResponse();
            assertEquals(Json.write(r), true, r.get("ok"));
            Map<String, Object> result = (Map<String, Object>) r.get("result");
            byte[] companionEph = Secure.unhex((String) result.get("companion_eph"));
            byte[] cmsg = Secure.transcript("companion", CLIENT_NONCE, companionNonce, eph.publicPoint, companionEph,
                    challenge, "p256", buddyPub, "p256", phonePub, hash);
            assertTrue(Secure.verifyP256(phonePub, cmsg, Secure.unhex((String) result.get("sig"))));
            byte[][] keys = Secure.derive(eph.agree(companionEph), cmsg);
            c2s = new Secure.Half(keys[0]);
            s2c = new Secure.Half(keys[1]);
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    readLoop();
                }
            }, "rig-client-reader");
            reader.setDaemon(true);
            reader.start();
        }

        /** Everything: handshake and sealing. */
        Client sealed() throws Exception {
            handshake();
            seal();
            return this;
        }

        @SuppressWarnings("unchecked")
        private void readLoop() {
            try {
                while (true) {
                    Frame f = Frame.readSealed(in, Frame.MAX_LENGTH, s2c);
                    if (f == null) {
                        break;
                    }
                    if (f.kind == Frame.KIND_RELAY) {
                        RelayMux m = computer;
                        try {
                            RelayFrame seen = RelayFrame.decode(f.payload);
                            if (seen.type == RelayFrame.RST) {
                                rstTexts.add(seen.code + ":" + seen.text);
                            }
                        } catch (RelayError ignored) {
                            // (the mux below ends the relay)
                        }
                        if (m != null) {
                            try {
                                m.onFrame(f.payload);
                            } catch (RelayError e) {
                                // (the mux ended the relay)
                            }
                        }
                    } else if (f.kind == Frame.KIND_JSON) {
                        Map<String, Object> m = Json.parseObject(f.text());
                        if (m.containsKey("event")) {
                            events.add(m);
                        } else {
                            responses.add(m);
                        }
                    }
                }
            } catch (Exception e) {
                readerFailure = e;
            } finally {
                readerEnded = true;
                RelayMux m = computer;
                if (m != null) {
                    m.onTransportEnd();
                }
            }
        }

        void sendSealed(byte[] frame) throws Exception {
            synchronized (writeLock) {
                out.write(c2s.sealFrame(frame));
                out.flush();
            }
        }

        /** A request in the clear (before secure.begin) and the code of its error answer, or null. */
        @SuppressWarnings("unchecked")
        String plainCall(String method, Map<String, Object> params) throws Exception {
            sendPlain(Json.obj("id", nextId++, "method", method, "params", params));
            Map<String, Object> r = plainResponse();
            Object e = r.get("error");
            return e == null ? null : (String) ((Map<String, Object>) e).get("code");
        }

        /** A sealed request and its answer. */
        Map<String, Object> call(String method, Map<String, Object> params) throws Exception {
            long id = nextId++;
            sendSealed(Frame.json(Json.write(Json.obj("id", id, "method", method, "params", params))));
            long end = System.nanoTime() + 10_000_000_000L;
            while (System.nanoTime() < end) {
                synchronized (responses) {
                    for (Map<String, Object> r : responses) {
                        if (Long.valueOf(id).equals(r.get("id"))) {
                            return r;
                        }
                    }
                }
                Thread.sleep(2);
            }
            throw new AssertionError("no answer to " + method);
        }

        @SuppressWarnings("unchecked")
        String errorCode(Map<String, Object> answer) {
            Object e = answer.get("error");
            return e == null ? null : (String) ((Map<String, Object>) e).get("code");
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> errorData(Map<String, Object> answer) {
            return (Map<String, Object>) ((Map<String, Object>) answer.get("error")).get("data");
        }

        /** relay.enable (ver 1, window 64 KiB) and, when it is yes, the computer's multiplexer on this session. */
        Map<String, Object> enableRelay() throws Exception {
            RelayConfig cfg = new RelayConfig(10_000, 64 * 1024);
            RelayMux mux = new RelayMux(RelayMux.Role.COMPUTER, cfg, new RelayMux.Sink() {
                @Override
                public void write(byte[] f) throws IOException {
                    try {
                        sendSealed(Frame.relay(f));
                    } catch (IOException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new IOException(e);
                    }
                }

                @Override
                public void close() {
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                        // (closed)
                    }
                }
            }, null, pool, new java.util.function.LongSupplier() {
                @Override
                public long getAsLong() {
                    return System.nanoTime() / 1_000_000L;
                }
            }, computerLog, Link.QUIET);
            computer = mux;
            Map<String, Object> r = call("relay.enable", Json.obj("ver", 1L, "window", 64L * 1024));
            if (Boolean.TRUE.equals(r.get("ok"))) {
                mux.start();
            } else {
                computer = null;
            }
            return r;
        }

        /** A stream to adbd through the relay: [the computer's local pipe, the fake adbd's pipe]. */
        MemPipe open() throws Exception {
            MemPipe local = new MemPipe();
            computer.open(5555, local);
            return local;
        }

        /** The reason of the first session.closing event, or null. */
        String closingReason() {
            synchronized (events) {
                for (Map<String, Object> e : events) {
                    if ("session.closing".equals(e.get("event"))) {
                        return (String) ((Map<?, ?>) e.get("data")).get("reason");
                    }
                }
            }
            return null;
        }

        /** The text of the RST the computer's mux received for stream sid, or null. */
        boolean eventWithReason(String name, String reason) {
            synchronized (events) {
                for (Map<String, Object> e : events) {
                    if (name.equals(e.get("event")) && reason.equals(((Map<?, ?>) e.get("data")).get("reason"))) {
                        return true;
                    }
                }
            }
            return false;
        }

        void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // (closed)
            }
        }
    }

    /** What happened at the computer's mux, as lines (like Link.Log). */
    static final class Log implements RelayMux.Events {
        final List<String> lines = Collections.synchronizedList(new ArrayList<String>());

        @Override
        public void streamOpened(int sid, int port) {
            lines.add("opened " + sid);
        }

        @Override
        public void streamClosed(int sid, int code, boolean byPeer) {
            lines.add("closed " + sid + " " + code + (byPeer ? " peer" : ""));
        }

        @Override
        public void closed(String reason, String detail) {
            lines.add("session " + reason);
        }

        boolean has(String line) {
            return lines.contains(line);
        }
    }

    static void await(String what, java.util.concurrent.Callable<Boolean> cond) throws Exception {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!cond.call()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(2);
        }
    }

    static KeyPair p256() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            return g.generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] sign(KeyPair k, byte[] m) throws java.security.GeneralSecurityException {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(k.getPrivate());
        s.update(m);
        return s.sign();
    }

    @Override
    public void close() {
        for (Client c : new ArrayList<>(clients)) {
            c.close();
        }
        Session.install(null, null, null);
        pool.shutdownNow();
    }
}
