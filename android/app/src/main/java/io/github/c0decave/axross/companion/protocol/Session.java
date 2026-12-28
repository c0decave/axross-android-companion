package io.github.c0decave.axross.companion.protocol;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One client's connection, after the peer check: the handshake (hello and
 * auth), the requests and their answers, the events, the blobs - everything
 * of docs/PROTOCOL.md that does not touch the phone's data. Plain Java: the
 * service gives it a socket's streams, the tests a pair of pipes.
 *
 * <p>Threads: {@link #run} reads (the caller's thread); requests other than
 * hello, auth, ping, subscribe and unsubscribe run on the executor; one writer
 * thread writes, from a queue - so that a client that does not read stalls
 * nobody but itself, and is dropped after {@link Protocol#SLOW_READER_MS}.
 */
public final class Session {
    /** The connection under the session. */
    public interface Transport {
        InputStream input() throws IOException;

        OutputStream output() throws IOException;

        /** Closes the connection (and so unblocks a blocked read or write). */
        void close();
    }

    /** What the session cannot do by itself. */
    public interface Handler {
        /**
         * hello's result (without "protocol" and "auth", which the session
         * adds). Called once the client's token is known.
         */
        Map<String, Object> hello(Session session, Requests.Hello hello);

        /** The client has proved that it holds the token: requests follow. */
        default void authenticated(Session session) {
        }

        /**
         * What ping's answer carries besides the time (the switches): quick,
         * it runs on the reader thread.
         */
        default Map<String, Object> pingState(Session session) {
            return Json.obj();
        }

        /**
         * A request has been parsed and is about to be queued for
         * {@link #handle} (on the reader thread, in the order the requests
         * came: what is noted here is there for every later request). Must
         * be quick.
         */
        default void arrived(Session session, Call call) {
        }

        /**
         * Answers one request (on an executor thread). It must answer
         * through {@code call} before it returns; it may go on afterwards
         * with events (an export does). A {@link RequestException} becomes
         * the error answer; anything else "internal".
         */
        void handle(Session session, Call call) throws Exception;

        /** The session has ended. */
        void closed(Session session);

        /**
         * The sealed adb relay (revision 6, section 14), or null: this handler has none, and
         * {@code relay.enable} is an unknown method.
         */
        default io.github.c0decave.axross.companion.relay.RelayHub relay() {
            return null;
        }
    }

    /** Log lines: fixed texts, method names and codes only - never data. */
    public interface Log {
        void info(String line);

        void warn(String line);
    }

    /** One request being answered. */
    public final class Call {
        public final long id;
        public final String method;
        /** What {@link Requests#parse} made of the parameters. */
        public final Object value;
        private boolean answered;
        private volatile Object attachment;
        private final List<Runnable> whenAnswered = new java.util.concurrent.CopyOnWriteArrayList<>();
        private volatile RequestException failure;
        /**
         * Input's "not_after_ms" (counted from hello on this session's
         * clock), or -1: past it the input is refused, never done late
         * (buddy chaos BUG-15).
         */
        volatile long notAfterMs = -1;

        Call(long id, String method, Object value) {
            this.id = id;
            this.method = method;
            this.value = value;
        }

        /** Whether this input came (or waited) past its "not_after_ms". */
        public boolean expired() {
            long n = notAfterMs;
            long h = helloAtMs;
            return n >= 0 && h >= 0 && clock.getAsLong() - h > n;
        }

        public Session session() {
            return Session.this;
        }

        public void ok(Map<String, Object> result) {
            answer(null, Frame.json(Json.write(Json.obj("id", id, "ok", true, "result", result))));
        }

        /**
         * Answers with a blob: its chunks first, then the result with
         * {@code result[key] = {"blob", "size", "mime"}}.
         */
        public void okWithBlob(byte[] data, String mime, String key, Map<String, Object> result) {
            List<byte[]> frames = new ArrayList<>();
            result.put(key, blob(data, mime, frames));
            answer(frames, Frame.json(Json.write(Json.obj("id", id, "ok", true, "result", result))));
        }

        public void fail(RequestException e) {
            failure = e;
            if (!ErrorCode.NOT_DEFAULT_SMS_APP.equals(e.code) && !ErrorCode.PERMISSION_DENIED.equals(e.code)) {
                log.info("session " + number + ": " + method + " -> " + e.code);
            }
            answer(null, errorFrame(id, e));
        }

        public synchronized boolean answered() {
            return answered;
        }

        /** The handler's own state for this request (see {@link Handler#arrived}). */
        public void attach(Object o) {
            attachment = o;
        }

        public Object attachment() {
            return attachment;
        }

        /** {@code r} runs once the answer is queued (whether ok or an error). */
        public void whenAnswered(Runnable r) {
            whenAnswered.add(r);
        }

        /** The error this request was answered with, or null. */
        public RequestException failure() {
            return failure;
        }

        private void answer(List<byte[]> before, byte[] frame) {
            synchronized (this) {
                if (answered) {
                    throw new IllegalStateException("answered twice");
                }
                answered = true;
            }
            List<byte[]> group = before == null ? new ArrayList<byte[]>() : before;
            group.add(frame);
            synchronized (lock) {
                inFlight--;
            }
            outbox.put(group, true);
            for (Runnable after : whenAnswered) {
                try {
                    after.run();
                } catch (RuntimeException e) {
                    log.warn("session " + number + ": " + method + ": after the answer: " + e.getClass().getSimpleName());
                }
            }
        }
    }

    // -- state ------------------------------------------------------------------------------

    private static final AtomicLong NUMBERS = new AtomicLong();

    // -- the authenticated channel (docs/PROTOCOL.md, revision 6) ----------------------------

    private static volatile Secure.Identity identity;
    private static volatile Secure.Pins pins;
    private static volatile Pairing pairing;

    /**
     * The phone's key, what it pinned and its pairing (set once by the
     * service; none: hello offers no {@code auth.key} and the methods are
     * unknown).
     */
    public static void install(Secure.Identity id, Secure.Pins p, Pairing pr) {
        identity = id;
        pins = p;
        pairing = pr;
    }

    /** The reader's key once the session is sealed (read by the reader thread only). */
    private volatile Secure.Half openIn;
    /** The sealed adb relay of this session (relay.enable), or null. */
    private volatile io.github.c0decave.axross.companion.relay.RelayMux relayMux;
    private volatile io.github.c0decave.axross.companion.relay.RelayHub relayHub;
    /** The key this session was sealed with (the computer's key pinned at that time), for {@link #pinCurrent}. */
    private volatile String sealedAlg;
    private volatile byte[] sealedKey;
    /** The writer's: set by the writer thread after the answer to secure.begin went out. */
    private volatile Secure.Half sealOut;
    private volatile String clientNonceHex = "";
    private volatile String companionNonceHex = "";
    /** SHA-256 of the hello answer as it was sent. */
    private volatile byte[] helloHash = new byte[0];

    /** A session's number: for the log and to route a send's events back. */
    public final long number = NUMBERS.incrementAndGet();

    /** This run of the companion (a session's name is unique across restarts). */
    public static final String INSTANCE = Tokens.nonce().substring(0, 16);
    /**
     * The sessions whose reader still runs: a request of any other one can
     * no longer arrive, so a send it carried that the store does not know
     * was never accepted (buddy chaos BUG-08: proven causally, no timer).
     */
    private static final java.util.Set<String> READING = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** "instance:number": hello's "session". */
    public String name() {
        return INSTANCE + ":" + number;
    }

    /** The names of the sessions still reading (sms.status's not_found). */
    public static List<Object> reading() {
        return new ArrayList<Object>(READING);
    }
    /** The peer's uid (as the peer check found it). */
    public final int peerUid;

    private final Transport transport;
    private final Tokens tokens;
    private final Handler handler;
    private final Executor executor;
    private final ScheduledExecutorService timers;
    private final Log log;
    private final Outbox outbox = new Outbox();
    private final IncomingBlobs blobs = new IncomingBlobs();
    private final Object lock = new Object();
    private final Set<String> subscribed = Collections.synchronizedSet(new LinkedHashSet<String>());
    private final AtomicLong nextBlobId = new AtomicLong(1);

    private int inFlight;
    private volatile boolean helloDone;
    /** When hello came ({@link #clock}): input's expiry counts from here. */
    private volatile long helloAtMs = -1;
    private volatile boolean authenticated;
    /** After hello: the proof auth must bring (never logged). */
    private String expectedProof;
    private volatile boolean closed;
    private volatile String clientName = "";
    private volatile String clientVersion = "";
    private ScheduledFuture<?> handshakeTimer;

    /** {@code tokens}: the tokens the shell gave the service (hello looks the client's up). */
    /** The writer's clock (milliseconds); the tests set their own. */
    public static volatile java.util.function.LongSupplier clock = () -> System.nanoTime() / 1_000_000L;

    public Session(Transport transport, int peerUid, Tokens tokens, Handler handler, Executor executor,
            ScheduledExecutorService timers, Log log) {
        this.transport = transport;
        this.peerUid = peerUid;
        this.tokens = tokens;
        this.handler = handler;
        this.executor = executor;
        this.timers = timers;
        this.log = log;
    }

    public boolean isOpen() {
        return !closed;
    }

    /** The session is sealed (secure.begin was answered). */
    public boolean sealed() {
        return openIn != null;
    }

    /**
     * The session is sealed AND the key it was sealed with is still the pinned one: false once the pairing was
     * forgotten (or replaced), whatever the session did before. What a relay asks at relay.enable and at every OPEN.
     */
    public boolean pinCurrent() {
        Secure.Pins p = pins;
        String[] b = p == null ? null : p.buddy();
        String alg = sealedAlg;
        byte[] key = sealedKey;
        return openIn != null && b != null && alg != null && key != null && b[0].equals(alg)
                && Secure.same(Secure.unhex(b[1]), key);
    }

    public boolean helloDone() {
        return helloDone;
    }

    /** hello and auth are done: the client holds the token. */
    public boolean authenticated() {
        return authenticated;
    }

    public String clientName() {
        return clientName;
    }

    public String clientVersion() {
        return clientVersion;
    }

    public boolean subscribedTo(String event) {
        return subscribed.contains(event);
    }

    public List<String> subscriptions() {
        synchronized (subscribed) {
            return new ArrayList<>(subscribed);
        }
    }

    /** The client's complete blob {@code id} of exactly {@code size} bytes, taken. */
    public byte[] takeBlob(long id, long size) throws RequestException {
        return blobs.take(id, size);
    }

    // -- reading ----------------------------------------------------------------------------

    /** Reads and answers until the connection ends. */
    public void run() {
        String reason = null;
        boolean notify = false;
        READING.add(name());
        try {
            final OutputStream out = transport.output();
            Thread writer = new Thread(new Runnable() {
                @Override
                public void run() {
                    outbox.drain(out);
                }
            }, "axross-companion-writer-" + number);
            writer.setDaemon(true);
            writer.start();
            handshakeTimer = timers.schedule(new Runnable() {
                @Override
                public void run() {
                    if (!authenticated) {
                        close("handshake_timeout", true);
                    }
                }
            }, Protocol.HANDSHAKE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            InputStream in = transport.input();
            Frame frame;
            while (!closed && (frame = readFrame(in)) != null) {
                if (frame.kind == Frame.KIND_RELAY) {
                    // (only a session that did relay.enable has a relay; on any other it is a broken
                    // stream, docs/PROTOCOL.md section 14. onFrame never blocks on a pipe)
                    io.github.c0decave.axross.companion.relay.RelayMux mux = relayMux;
                    if (mux == null) {
                        throw new ProtocolException("relay frame without relay.enable");
                    }
                    try {
                        mux.onFrame(frame.payload);
                    } catch (io.github.c0decave.axross.companion.relay.RelayError e) {
                        throw new ProtocolException("relay: " + e.getMessage());
                    }
                    continue;
                }
                if (frame.kind == Frame.KIND_BLOB) {
                    blobs.add(frame);
                } else if (frame.skipped()) {
                    outbox.put(single(errorFrame(-1, new RequestException(ErrorCode.TOO_LARGE,
                            "JSON frame too large", Json.obj("max", (long) Protocol.MAX_REQUEST_JSON)))), true);
                } else {
                    onJson(frame.text());
                }
            }
        } catch (ProtocolException e) {
            log.warn("session " + number + ": protocol error");
            reason = "protocol_error";
            notify = true;
        } catch (IOException e) {
            // (the connection ended)
        } catch (RuntimeException e) {
            log.warn("session " + number + ": internal error " + e.getClass().getSimpleName());
            reason = "protocol_error";
            notify = true;
        } finally {
            // (every request read is noted by now: arrived() runs on this thread)
            READING.remove(name());
            close(reason, notify);
        }
    }

    private Frame readFrame(InputStream in) throws IOException, ProtocolException {
        Secure.Half h = openIn;
        return h == null ? Frame.read(in, Protocol.MAX_REQUEST_JSON)
                : Frame.readSealed(in, Protocol.MAX_REQUEST_JSON, h);
    }

    @SuppressWarnings("unchecked")
    private void onJson(String text) {
        Map<String, Object> m;
        try {
            m = Json.parseObject(text);
        } catch (Json.ParseException e) {
            reply(-1, RequestException.bad("", "not a JSON object"));
            return;
        }
        Object rawId = m.get("id");
        if (!(rawId instanceof Long) || (Long) rawId < 1 || (Long) rawId > Integer.MAX_VALUE) {
            reply(-1, RequestException.bad("id", "id must be an integer 1..2147483647"));
            return;
        }
        long id = (Long) rawId;
        Object rawMethod = m.get("method");
        if (!(rawMethod instanceof String) || ((String) rawMethod).isEmpty() || ((String) rawMethod).length() > 64) {
            reply(id, RequestException.bad("method", "method must be a string"));
            return;
        }
        String method = (String) rawMethod;
        Object rawParams = m.get("params");
        if (rawParams != null && rawParams != Json.NULL && !(rawParams instanceof Map)) {
            reply(id, RequestException.bad("params", "params must be an object"));
            return;
        }
        Params params = new Params(rawParams instanceof Map ? (Map<String, Object>) rawParams : null);

        if ("hello".equals(method)) {
            if (helloDone) {
                reply(id, RequestException.bad("method", "hello was already done"));
            } else {
                onHello(id, params);
            }
            return;
        }
        if ("auth".equals(method)) {
            if (!helloDone) {
                reply(id, RequestException.bad("method", "auth comes after hello"));
            } else if (authenticated) {
                reply(id, RequestException.bad("method", "auth was already done"));
            } else {
                onAuth(id, params);
            }
            return;
        }
        if (!authenticated) {
            reply(id, new RequestException(ErrorCode.HANDSHAKE_REQUIRED, "hello and auth come first"));
            close(null, false);
            return;
        }
        if ("secure.begin".equals(method)) {
            onSecureBegin(id, params);
            return;
        }
        if (method.startsWith("pair.")) {
            onPair(id, method, params);
            return;
        }
        // Once a computer's key is pinned, a session that is not sealed is
        // served nothing (review net-2 R3.3): the token alone, which a
        // plaintext adb shows to anyone on the path, opens no door.
        Secure.Pins pinned = pins;
        // (relay.enable answers "denied" itself, in the order section 14 gives)
        if (openIn == null && pinned != null && pinned.buddy() != null && !"relay.enable".equals(method)) {
            log.info("session " + number + ": " + method + " refused: paired phone, session not sealed");
            reply(id, new RequestException(ErrorCode.DENIED,
                    "this phone is paired with a computer's key: only its sealed channel is served"));
            return;
        }
        // (one job per session: a relay session serves ping and relay.* and nothing else - the
        // phone's data is not reachable through the session that carries adb)
        if (relayMux != null && !"ping".equals(method) && !method.startsWith("relay.")) {
            log.info("session " + number + ": " + method + " refused: a relay session");
            reply(id, new RequestException(ErrorCode.DENIED, "this session carries the adb relay and serves nothing else"));
            return;
        }
        Object value;
        try {
            value = Requests.parse(method, params);
        } catch (RequestException e) {
            if (!ErrorCode.UNKNOWN_METHOD.equals(e.code)) {
                log.info("session " + number + ": " + method + " -> " + e.code);
            }
            reply(id, e);
            return;
        }
        switch (method) {
            case "ping": {
                Map<String, Object> r = Json.obj("time", System.currentTimeMillis());
                try {
                    r.putAll(handler.pingState(this));
                } catch (RuntimeException e) {
                    log.warn("session " + number + ": ping state failed: " + e.getClass().getSimpleName());
                }
                reply(id, r);
                return;
            }
            case "subscribe":
                subscribed.addAll(((Requests.Events) value).events);
                reply(id, Json.obj("events", subscriptions()));
                return;
            case "unsubscribe":
                subscribed.removeAll(((Requests.Events) value).events);
                reply(id, Json.obj("events", subscriptions()));
                return;
            case "relay.enable":
                onRelayEnable(id, params);
                return;
            default:
                break;
        }
        long notAfter = -1;
        if (method.startsWith("input.")) {
            try {
                notAfter = params.optLong("not_after_ms", -1, -1, Long.MAX_VALUE);
            } catch (RequestException e) {
                reply(id, e);
                return;
            }
        }
        synchronized (lock) {
            if (inFlight >= Protocol.MAX_IN_FLIGHT) {
                reply(id, new RequestException(ErrorCode.BUSY, "too many requests in flight"));
                return;
            }
            inFlight++;
        }
        final Call call = new Call(id, method, value);
        call.notAfterMs = notAfter;
        try {
            handler.arrived(this, call);
        } catch (RuntimeException e) {
            log.warn("session " + number + ": " + method + ": arrived failed: " + e.getClass().getSimpleName());
        }
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    execute(call);
                }
            });
        } catch (RuntimeException rejected) {
            call.fail(new RequestException(ErrorCode.BUSY, "the companion is stopping"));
        }
    }

    private void execute(Call call) {
        try {
            // input that arrived, or waited in the queue, past its time
            if (call.expired()) {
                call.fail(new RequestException(ErrorCode.EXPIRED, "the input came too late: not done"));
                return;
            }
            handler.handle(this, call);
            if (!call.answered()) {
                log.warn("session " + number + ": " + call.method + " gave no answer");
                call.fail(new RequestException(ErrorCode.INTERNAL, "no answer"));
            }
        } catch (RequestException e) {
            if (!call.answered()) {
                call.fail(e);
            }
        } catch (Throwable t) {
            log.warn("session " + number + ": " + call.method + " failed: " + t.getClass().getSimpleName());
            if (!call.answered()) {
                call.fail(new RequestException(ErrorCode.INTERNAL, "internal error"));
            }
        }
    }

    /**
     * hello: the version, then the token the client names. The result
     * proves that the companion holds it; auth must prove the same of the
     * client (docs/PROTOCOL.md, section 4).
     */
    private void onHello(long id, Params params) {
        Requests.Hello hello;
        try {
            hello = (Requests.Hello) Requests.parse("hello", params);
        } catch (RequestException e) {
            reply(id, e);
            if (ErrorCode.UNSUPPORTED_PROTOCOL.equals(e.code)) {
                log.info("session " + number + ": hello -> " + e.code);
                close(null, false);
            }
            return;
        }
        int version = hello.choose();
        String token = tokens.byId(hello.tokenId);
        if (token == null) {
            log.info("session " + number + ": hello -> " + ErrorCode.UNKNOWN_TOKEN);
            reply(id, new RequestException(ErrorCode.UNKNOWN_TOKEN, "the companion was not given that token"));
            close(null, false);
            return;
        }
        helloAtMs = clock.getAsLong();
        clientName = hello.client == null ? "" : hello.client;
        clientVersion = hello.clientVersion == null ? "" : hello.clientVersion;
        String companionNonce = Tokens.nonce();
        companionNonceHex = companionNonce;
        Map<String, Object> result = Json.obj("protocol", (long) version);
        result.putAll(handler.hello(this, hello));
        result.put("session", name());
        Secure.Identity me = identity;
        if (me != null) {
            // (revision 6: the key the phone signs with - a claim until a
            // session proves it - and the capability of the exchange)
            Object caps = result.get("capabilities");
            if (caps instanceof List) {
                ((List<Object>) caps).add(Secure.CAPABILITY);
                // (the relay is offered only while the phone's user has the switch on: a computer
                // that finds no "relay" here asks the user to turn it on, optins.relay says it is off)
                io.github.c0decave.axross.companion.relay.RelayHub hub = handler.relay();
                if (hub != null && hub.switchOn()) {
                    ((List<Object>) caps).add("relay");
                }
            }
            result.put("identity", Json.obj("alg", me.alg(), "pub", Secure.hex(me.publicKey())));
        }
        clientNonceHex = hello.clientNonce;
        result.put("auth", Json.obj("companion_nonce", companionNonce,
                "proof", Tokens.companionProof(token, hello.clientNonce, companionNonce)));
        synchronized (lock) {
            expectedProof = Tokens.clientProof(token, companionNonce, hello.clientNonce);
        }
        helloDone = true;
        // (the exact text that goes out: the exchange signs its hash, so a
        // relay that edits the hello breaks it - review net-2 R3)
        String helloText = Json.write(Json.obj("id", id, "ok", true, "result", result));
        helloHash = Secure.sha256(helloText.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        outbox.put(single(Frame.json(helloText)), true);
        log.info("session " + number + ": hello done (protocol " + version + ")");
    }

    /** auth: the client's proof; a wrong one closes the session. */
    private void onAuth(long id, Params params) {
        Requests.Auth auth;
        try {
            auth = (Requests.Auth) Requests.parse("auth", params);
        } catch (RequestException e) {
            reply(id, e);
            return;
        }
        String expected;
        synchronized (lock) {
            expected = expectedProof;
            expectedProof = null;
        }
        if (!Tokens.same(expected, auth.proof)) {
            log.warn("session " + number + ": auth -> " + ErrorCode.AUTH_FAILED);
            reply(id, new RequestException(ErrorCode.AUTH_FAILED, "the proof is wrong"));
            close(null, false);
            return;
        }
        authenticated = true;
        if (handshakeTimer != null) {
            handshakeTimer.cancel(false);
        }
        reply(id, Json.obj());
        log.info("session " + number + ": authenticated");
        try {
            handler.authenticated(this);
        } catch (RuntimeException e) {
            log.warn("session " + number + ": authenticated handler failed");
        }
    }

    /**
     * relay.enable (revision 6, section 14): this sealed session becomes the carrier of the adb relay. On the
     * reader thread, like secure.begin: the answer is queued before the relay's writer starts, and the next
     * frame the reader takes is the relay's first.
     */
    private void onRelayEnable(long id, Params params) {
        io.github.c0decave.axross.companion.relay.RelayHub hub = handler.relay();
        if (hub == null) {
            reply(id, new RequestException(ErrorCode.UNKNOWN_METHOD, "no such method"));
            return;
        }
        try {
            io.github.c0decave.axross.companion.relay.RelayConfig config = hub.prepare(this, params, openIn != null);
            reply(id, config.toResult());
            log.info("session " + number + ": relay.enable done");
            hub.start(this);
        } catch (RequestException e) {
            log.info("session " + number + ": relay.enable -> " + e.code);
            reply(id, e);
        }
    }

    /**
     * The relay's hub and multiplexer of this session (set by {@code relay.enable}). Atomic against {@link #close}:
     * either the session is closed already (false: nothing is attached, the caller drops its entry), or it is
     * attached before the close can look for its hub (so the close tells the hub).
     */
    public boolean attachRelay(io.github.c0decave.axross.companion.relay.RelayHub hub,
            io.github.c0decave.axross.companion.relay.RelayMux mux) {
        synchronized (lock) {
            if (closed) {
                return false;
            }
            relayHub = hub;
            relayMux = mux;
            return true;
        }
    }

    /** This session is a relay (relay.enable was answered with yes). */
    public boolean isRelay() {
        return relayMux != null;
    }

    /**
     * One relay frame to the computer: returns once the session's writer has written it (so the relay never
     * queues frames behind the sink: its control frames and PINGs are not stuck behind data). False when the
     * session is over or too slow.
     */
    public boolean sendRelay(byte[] relayFrame) {
        return outbox.putWritten(single(Frame.relay(relayFrame)));
    }

    /**
     * secure.begin (revision 6): the client proves the key pinned at pairing
     * and the phone proves its own over this session's transcript; every
     * frame after the answer is sealed, both ways. Runs on the reader thread:
     * the next frame it reads is the first sealed one.
     */
    private void onSecureBegin(long id, Params params) {
        Secure.Identity me = identity;
        Secure.Pins p = pins;
        if (me == null || p == null) {
            reply(id, new RequestException(ErrorCode.UNKNOWN_METHOD, "no such method"));
            return;
        }
        if (openIn != null) {
            reply(id, RequestException.bad("method", "the session is encrypted already"));
            return;
        }
        try {
            String buddyAlg = params.reqString("buddy_alg", 1, 16);
            byte[] buddyKey = Secure.unhex(params.reqString("buddy_pub", 2, 200));
            byte[] clientEph = Secure.unhex(params.reqString("client_eph", 2, 200));
            byte[] challenge = Secure.unhex(params.reqString("challenge", 2, 200));
            byte[] sig = Secure.unhex(params.reqString("sig", 2, 400));
            if (buddyKey == null || clientEph == null || challenge == null || sig == null) {
                throw RequestException.bad("params", "not hex");
            }
            Secure.Begun b = Secure.begin(me, p, clientNonceHex, companionNonceHex, buddyAlg, buddyKey, clientEph,
                    challenge, sig, helloHash);
            // (the answer goes out in the clear; the writer starts sealing
            // after it, the reader opens from the next frame on)
            List<byte[]> group = new SealSwitch(new Secure.Half(b.companionToClient));
            group.add(Frame.json(Json.write(Json.obj("id", id, "ok", true, "result",
                    Json.obj("companion_eph", b.companionEph, "sig", b.signature)))));
            sealedAlg = buddyAlg;
            sealedKey = buddyKey;
            openIn = new Secure.Half(b.clientToCompanion);
            outbox.put(group, true);
            log.info("session " + number + ": the channel is encrypted");
        } catch (Secure.Refused e) {
            log.warn("session " + number + ": secure.begin -> " + e.code);
            reply(id, new RequestException(e.code, "the exchange was refused"));
            close(null, false);
        } catch (RequestException e) {
            reply(id, e);
        } catch (java.security.GeneralSecurityException e) {
            log.warn("session " + number + ": secure.begin failed");
            reply(id, new RequestException(ErrorCode.INTERNAL, "internal error"));
            close(null, false);
        }
    }

    /**
     * pair.begin, pair.confirm, pair.cancel, pair.forget (revision 6): the
     * pairing of the computer's key. confirm waits for the phone's user, so
     * it runs on the executor; forget only on an encrypted session.
     */
    private void onPair(final long id, String method, Params params) {
        final Secure.Identity me = identity;
        final Pairing pr = pairing;
        final Secure.Pins p = pins;
        if (me == null || pr == null || p == null) {
            reply(id, new RequestException(ErrorCode.UNKNOWN_METHOD, "no such method"));
            return;
        }
        try {
            switch (method) {
                case "pair.begin": {
                    String alg = params.reqString("buddy_alg", 1, 16);
                    byte[] key = Secure.unhex(params.reqString("buddy_pub", 2, 200));
                    byte[] commit = Secure.unhex(params.reqString("commit", 2, 200));
                    if (key == null || commit == null) {
                        throw RequestException.bad("params", "not hex");
                    }
                    // (a pinned phone is re-paired only over its own sealed
                    // channel, or after the phone's user forgot the pin on
                    // the phone itself: a token seen in the clear must not
                    // be enough to spam the phone with questions or lock the
                    // real pairing out - review net-2 R7.2)
                    if (p.buddy() != null && openIn == null) {
                        throw new RequestException(ErrorCode.DENIED,
                                "this phone is paired already: forget the pairing on the phone first");
                    }
                    String mine = pr.begin(me, alg, key, commit,
                            (clientNonceHex + companionNonceHex).getBytes(java.nio.charset.StandardCharsets.UTF_8), this);
                    reply(id, Json.obj("alg", me.alg(), "pub", Secure.hex(me.publicKey()), "nonce", mine));
                    return;
                }
                case "pair.reveal": {
                    byte[] nonce = Secure.unhex(params.reqString("nonce", 2, 200));
                    if (nonce == null) {
                        throw RequestException.bad("params", "not hex");
                    }
                    pr.reveal(me, nonce, this);
                    reply(id, Json.obj());
                    return;
                }
                case "pair.confirm":
                    executor.execute(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                pr.confirm(Session.this);
                                reply(id, Json.obj("paired", true));
                            } catch (Secure.Refused e) {
                                reply(id, new RequestException(
                                        "denied".equals(e.code) ? ErrorCode.DENIED : e.code, "not paired"));
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    });
                    return;
                case "pair.cancel":
                    pr.cancel(this);
                    reply(id, Json.obj());
                    return;
                case "pair.forget":
                    if (openIn == null) {
                        throw new RequestException(ErrorCode.DENIED, "only over the encrypted channel");
                    }
                    // (the answer first: forgetting closes every sealed session, this one included)
                    reply(id, Json.obj());
                    p.forget();
                    return;
                default:
                    reply(id, new RequestException(ErrorCode.UNKNOWN_METHOD, "no such method"));
            }
        } catch (Secure.Refused e) {
            reply(id, new RequestException(e.code, "not paired"));
        } catch (RequestException e) {
            reply(id, e);
        }
    }

    /** The answer to secure.begin: the writer seals everything after it. */
    private static final class SealSwitch extends ArrayList<byte[]> {
        private static final long serialVersionUID = 1L;
        final transient Secure.Half half;

        SealSwitch(Secure.Half half) {
            super(1);
            this.half = half;
        }
    }

    private void reply(long id, Map<String, Object> result) {
        outbox.put(single(Frame.json(Json.write(Json.obj("id", id, "ok", true, "result", result)))), true);
    }

    private void reply(long id, RequestException e) {
        outbox.put(single(errorFrame(id, e)), true);
    }

    private static byte[] errorFrame(long id, RequestException e) {
        Map<String, Object> error = Json.obj("code", e.code, "message", e.getMessage() == null ? "" : e.getMessage());
        if (e.data != null) {
            error.put("data", e.data);
        }
        return Frame.json(Json.write(Json.obj("id", id < 0 ? Json.NULL : (Object) id, "ok", false, "error", error)));
    }

    private static List<byte[]> single(byte[] frame) {
        List<byte[]> l = new ArrayList<>(1);
        l.add(frame);
        return l;
    }

    // -- writing ----------------------------------------------------------------------------

    /**
     * A blob's chunks, appended to {@code frames}; returns the reference to
     * it ({"blob", "size", "mime"}) for the JSON that follows.
     */
    public Map<String, Object> blob(byte[] data, String mime, List<byte[]> frames) {
        long blobId = nextBlobId.getAndIncrement();
        int offset = 0;
        do {
            int count = Math.min(Frame.CHUNK_DATA, data.length - offset);
            frames.add(Frame.blobChunk(blobId, offset + count >= data.length, data, offset, count));
            offset += count;
        } while (offset < data.length);
        return Json.obj("blob", blobId, "size", (long) data.length, "mime", mime);
    }

    /**
     * Sends an event. {@code before}: frames (blobs) that go first, or null.
     * {@code wait}: block while the client is behind (an export's events;
     * slows the export down), else queue at once (a live event).
     *
     * @return false when the session is closed
     */
    public boolean event(String name, Map<String, Object> data, List<byte[]> before, boolean wait) {
        List<byte[]> group = before == null ? new ArrayList<byte[]>() : before;
        group.add(Frame.json(Json.write(Json.obj("event", name, "data", data))));
        return outbox.put(group, wait);
    }

    public boolean event(String name, Map<String, Object> data) {
        return event(name, data, null, false);
    }

    /**
     * A MEDIA frame of the screen stream (revision 3). Never blocks: when
     * {@link Remote#MAX_QUEUED_MEDIA} frames (or 8 MiB of them) still wait
     * for the writer, the frame is dropped and false returned - the caller
     * then asks the encoder for a key frame and drops until it comes. A
     * client that reads nothing for {@link Protocol#SLOW_READER_MS} is
     * closed as a slow reader, as for events.
     */
    public boolean media(byte[] frame) {
        return outbox.putMedia(frame);
    }

    /**
     * Ends the session. {@code reason}: sent as session.closing first when
     * {@code notify} (null: no event).
     */
    public void close(String reason, boolean notify) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
        }
        if (reason != null) {
            log.info("session " + number + ": closing (" + reason + ")");
        }
        if (handshakeTimer != null) {
            handshakeTimer.cancel(false);
        }
        byte[] last = reason != null && notify
                ? Frame.json(Json.write(Json.obj("event", "session.closing", "data", Json.obj("reason", reason))))
                : null;
        outbox.finish(last);
        io.github.c0decave.axross.companion.relay.RelayHub hub = relayHub;
        if (hub != null) {
            // (every relay stream is reset toward adbd: a computer that sees the carrier end sees no clean end)
            hub.sessionClosed(this);
        }
        // (if the writer does not get the rest out within two seconds, the
        // connection is closed under it)
        try {
            timers.schedule(new Runnable() {
                @Override
                public void run() {
                    transport.close();
                }
            }, 2, TimeUnit.SECONDS);
        } catch (RuntimeException stopping) {
            transport.close();
        }
        try {
            handler.closed(this);
        } catch (RuntimeException e) {
            log.warn("session " + number + ": close handler failed");
        }
    }

    /** The frames waiting for the writer. */
    private final class Outbox {
        /** Above this a waiting producer waits (unless the queue is empty). */
        private static final long SOFT_LIMIT = 16L * 1024 * 1024;
        /** Above this even a live event closes the session. */
        private static final long HARD_LIMIT = 96L * 1024 * 1024;

        private final ArrayDeque<List<byte[]>> queue = new ArrayDeque<>();
        private long queued;
        private boolean finished;
        private long lastProgress = clock.getAsLong();

        private int mediaQueued;
        private long mediaBytes;

        boolean putMedia(byte[] frame) {
            boolean slow = false;
            synchronized (this) {
                if (finished) {
                    return false;
                }
                if (queued > 0 && clock.getAsLong() - lastProgress > Protocol.SLOW_READER_MS) {
                    slow = true;
                } else if (mediaQueued >= Remote.MAX_QUEUED_MEDIA
                        || mediaBytes + frame.length > Remote.MAX_QUEUED_MEDIA_BYTES
                        || queued + frame.length > HARD_LIMIT) {
                    return false;
                } else {
                    if (queued == 0) {
                        // (the clock runs from the first frame waiting,
                        // not from when the writer fell idle)
                        lastProgress = clock.getAsLong();
                    }
                    queue.addLast(new MediaGroup(frame));
                    queued += frame.length;
                    mediaQueued++;
                    mediaBytes += frame.length;
                    notifyAll();
                    return true;
                }
            }
            close("slow_reader", false);
            transport.close();
            return false;
        }

        /** Queues a group of frames, written back to back. False when closed. */
        boolean put(List<byte[]> group, boolean wait) {
            long size = 0;
            for (byte[] f : group) {
                size += f.length;
            }
            boolean slow = false;
            synchronized (this) {
                if (finished) {
                    return false;
                }
                if (wait) {
                    long deadline = System.nanoTime() / 1_000_000L + Protocol.SLOW_READER_MS;
                    while (!finished && queued > 0 && queued + size > SOFT_LIMIT) {
                        long left = deadline - System.nanoTime() / 1_000_000L;
                        if (left <= 0) {
                            slow = true;
                            break;
                        }
                        try {
                            wait(left);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }
                    if (finished) {
                        return false;
                    }
                } else if (queued + size > HARD_LIMIT
                        || (queued > 0 && clock.getAsLong() - lastProgress > Protocol.SLOW_READER_MS)) {
                    slow = true;
                }
                if (!slow) {
                    if (queued == 0) {
                        lastProgress = clock.getAsLong();
                    }
                    queue.addLast(group);
                    queued += size;
                    notifyAll();
                    return true;
                }
            }
            close("slow_reader", false);
            transport.close();
            return false;
        }

        /**
         * Queues the group and waits until the writer has written it (the relay's one frame in flight).
         * False when the session ended first, or the client reads nothing (then the session is closed).
         */
        boolean putWritten(List<byte[]> frames) {
            WrittenGroup group = new WrittenGroup(frames);
            if (!put(group, true)) {
                return false;
            }
            boolean slow = false;
            synchronized (this) {
                long deadline = System.nanoTime() / 1_000_000L + Protocol.SLOW_READER_MS;
                while (!group.written && !finished) {
                    long left = deadline - System.nanoTime() / 1_000_000L;
                    if (left <= 0) {
                        slow = true;
                        break;
                    }
                    try {
                        wait(left);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                if (group.written) {
                    return true;
                }
            }
            if (slow) {
                close("slow_reader", false);
                transport.close();
            }
            return false;
        }

        /** No more frames after {@code last} (may be null); the writer closes the connection. */
        synchronized void finish(byte[] last) {
            if (last != null && !finished) {
                List<byte[]> group = new ArrayList<>(1);
                group.add(last);
                queue.addLast(group);
                queued += last.length;
            }
            finished = true;
            notifyAll();
        }

        void drain(OutputStream out) {
            try {
                while (true) {
                    List<byte[]> group;
                    synchronized (this) {
                        while (queue.isEmpty() && !finished) {
                            lastProgress = clock.getAsLong();
                            wait();
                        }
                        if (queue.isEmpty()) {
                            break;
                        }
                        group = queue.peekFirst();
                    }
                    long size = 0;
                    for (byte[] f : group) {
                        Secure.Half seal = sealOut;
                        out.write(seal == null ? f : seal.sealFrame(f));
                        size += f.length;
                    }
                    out.flush();
                    if (group instanceof SealSwitch) {
                        // (the answer is out in the clear: sealed from here)
                        sealOut = ((SealSwitch) group).half;
                    }
                    synchronized (this) {
                        queue.pollFirst();
                        if (group instanceof WrittenGroup) {
                            ((WrittenGroup) group).written = true;
                        }
                        queued -= size;
                        if (group instanceof MediaGroup) {
                            mediaQueued--;
                            mediaBytes -= size;
                        }
                        lastProgress = clock.getAsLong();
                        notifyAll();
                    }
                }
            } catch (IOException | InterruptedException | java.security.GeneralSecurityException e) {
                // (the connection is gone, or a frame could not be sealed:
                // never written in the clear instead)
            } finally {
                synchronized (this) {
                    finished = true;
                    queue.clear();
                    queued = 0;
                    notifyAll();
                }
                transport.close();
                if (!closed) {
                    close(null, false);
                }
            }
        }
    }

    /** Frames whose producer waits until they are written (the relay's). */
    private static final class WrittenGroup extends ArrayList<byte[]> {
        private static final long serialVersionUID = 1L;
        /** Set by the writer, under the outbox's monitor. */
        boolean written;

        WrittenGroup(List<byte[]> frames) {
            super(frames);
        }
    }

    /** A MEDIA frame in the outbox (counted apart: they may be dropped). */
    private static final class MediaGroup extends ArrayList<byte[]> {
        private static final long serialVersionUID = 1L;

        MediaGroup(byte[] frame) {
            super(1);
            add(frame);
        }
    }

    /** The client's blobs, until a request takes them (section 2). */
    private static final class IncomingBlobs {
        private final Map<Long, java.io.ByteArrayOutputStream> partial = new HashMap<>();
        private final Map<Long, byte[]> complete = new HashMap<>();
        private long pending;

        synchronized void add(Frame chunk) throws ProtocolException {
            long id = chunk.blobId();
            if (complete.containsKey(id)) {
                throw new ProtocolException("blob id reused");
            }
            int dataLength = chunk.length - Frame.BLOB_HEADER;
            java.io.ByteArrayOutputStream buf = partial.get(id);
            long size = (buf == null ? 0 : buf.size()) + (long) dataLength;
            if (size > Protocol.MAX_BLOB_IN) {
                throw new ProtocolException("blob larger than " + Protocol.MAX_BLOB_IN);
            }
            if (pending + dataLength > Protocol.MAX_BLOBS_PENDING) {
                throw new ProtocolException("too many blob bytes pending");
            }
            if (buf == null) {
                buf = new java.io.ByteArrayOutputStream();
                partial.put(id, buf);
            }
            buf.write(chunk.payload, Frame.BLOB_HEADER, dataLength);
            pending += dataLength;
            if ((chunk.blobFlags() & Frame.FLAG_LAST) != 0) {
                partial.remove(id);
                complete.put(id, buf.toByteArray());
            }
        }

        synchronized byte[] take(long id, long size) throws RequestException {
            byte[] data = complete.get(id);
            if (data == null) {
                throw RequestException.bad("blob", "no complete blob with that id");
            }
            if (data.length != size) {
                throw RequestException.bad("blob", "the blob's size differs");
            }
            complete.remove(id);
            pending -= data.length;
            return data;
        }
    }
}
