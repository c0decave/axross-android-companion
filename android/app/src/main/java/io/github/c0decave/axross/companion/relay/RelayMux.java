package io.github.c0decave.axross.companion.relay;

import io.github.c0decave.axross.companion.protocol.Session;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * The relay's multiplexer (docs/PROTOCOL.md, section 14): up to {@link RelayLimits#MAX_STREAMS}
 * byte pipes over one sealed session, each with its own credit window in both directions.
 *
 * <p>Plain Java, no Android: frames go in with {@link #onFrame} (the session's reader calls it and it
 * never blocks on a pipe) and out through a {@link Sink} (one writer thread, which sends control
 * frames before data). The same class is the phone's side ({@link Role#PHONE}: it accepts OPEN and
 * connects through an {@link Acceptor}) and the computer's ({@link Role#COMPUTER}: it opens); the
 * second is what the tests, and a reference for buddy's, use.
 *
 * <p>Every queue is bounded by credit: a receiver gives credit back only after its pipe took the
 * bytes, a sender reads its pipe only while it holds credit. So a stream holds at most one window
 * in each direction, whatever the peer or the pipe does.
 */
public final class RelayMux {
    public enum Role { PHONE, COMPUTER }

    /** Where the frames go: the sealed session (a relay frame is the payload of an inner frame of kind 0x10). */
    public interface Sink {
        void write(byte[] relayFrame) throws IOException;

        /** Ends the carrier (unblocks a write that waits). */
        void close();
    }

    /** What happened, for the notification and the counters. Never data. Called with the mux locked: do not call back. */
    public interface Events {
        void streamOpened(int sid, int port);

        /** {@code code} 0: a clean end (both FIN); else the RST code; {@code byPeer}: the peer's RST. */
        void streamClosed(int sid, int code, boolean byPeer);

        /** The session ended: "protocol_error", "dead_peer", "transport_ended", "sink_failed", "shutdown". */
        void closed(String reason, String detail);
    }

    /** Counters (never data). */
    public static final class Stats {
        public long framesIn;
        public long framesOut;
        public long bytesIn;
        public long bytesOut;
        public int streamsOpen;
        /** The most bytes a stream's receive queue held at once (queued or being written). */
        public long peakRecvQueued;
        /** The most the whole session held queued at once, in cost units (every stream, both directions). */
        public long peakBuffered;
        public long lastRttMs = -1;
    }

    private enum State { CONNECTING, OPENING, OPEN, RESETTING, LINGER }

    private static final class Stream {
        final int sid;
        final long born;
        State state;
        int port;
        Pipe pipe;
        boolean verifyReply;
        int first;
        // what we may send, and the most it can grow to
        long sendCredit;
        long peerWindow;
        /** Cost of the DATA frames handed to the carrier and not yet given back by a CREDIT. */
        long onWire;
        /** Cost of the DATA frames waiting in sendQueue. */
        long sendQueuedCost;
        // what the peer may still send us
        long recvAllowed;
        final ArrayDeque<byte[]> recvQueue = new ArrayDeque<>();
        /** Cost (see {@link RelayLimits#cost}) of what is in recvQueue or being written. */
        long recvQueued;
        long toCredit;
        long creditPending;
        final ArrayDeque<byte[]> sendQueue = new ArrayDeque<>();
        boolean openPending;
        boolean openedPending;
        boolean finPending;
        boolean finSent;
        boolean finRecv;
        boolean finApplied;
        int rstCode;
        String rstText;
        long lastActivity;
        long creditZeroSince;
        long writeSince;
        // LINGER: what is still tolerated from the peer
        long lingerData;
        long lingerCredit;
        int lingerFin;
        int lingerOpened;
        int lingerFrames;
        long lingerSince;
        /** streamOpened was reported (so streamClosed will be). */
        boolean announced;

        Stream(int sid, long now) {
            this.sid = sid;
            this.born = now;
            this.lastActivity = now;
        }
    }

    private final Role role;
    private final RelayConfig config;
    private final Sink sink;
    private final Acceptor acceptor;
    private final Executor executor;
    private final LongSupplier clock;
    private final Events events;
    private final Session.Log log;

    private final Object lock = new Object();
    private final TreeMap<Integer, Stream> streams = new TreeMap<>();
    private final ArrayDeque<Long> pongs = new ArrayDeque<>();
    private final Stats stats = new Stats();
    private boolean closed;
    private boolean started;
    /** Cost of everything queued, every stream, both directions: the session's own bound. */
    private long buffered;
    private int lastPeerSid;
    private int nextSid = 1;
    private int lastDataSid;
    // liveness
    private long lastRecv;
    private long lastPingAt;
    private long pingSentAt;
    private long pingToken;
    private long prevToken;
    private long pingPending;
    private int misses;

    public RelayMux(Role role, RelayConfig config, Sink sink, Acceptor acceptor, Executor executor,
            LongSupplier clock, Events events, Session.Log log) {
        this.role = role;
        this.config = config;
        this.sink = sink;
        this.acceptor = acceptor;
        this.executor = executor;
        this.clock = clock;
        this.events = events;
        this.log = log;
        long now = clock.getAsLong();
        lastRecv = now;
        lastPingAt = now;
    }

    /** Starts the writer thread. */
    public void start() {
        synchronized (lock) {
            if (started) {
                return;
            }
            started = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                writeLoop();
            }
        }, "axross-relay-writer");
        t.setDaemon(true);
        t.start();
    }

    /** Calls {@link #tick} every second; stops by itself when the session is over. */
    public void schedule(final ScheduledExecutorService timers) {
        timers.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                tick();
            }
        }, 1, 1, TimeUnit.SECONDS);
    }

    public Stats stats() {
        synchronized (lock) {
            Stats s = new Stats();
            s.framesIn = stats.framesIn;
            s.framesOut = stats.framesOut;
            s.bytesIn = stats.bytesIn;
            s.bytesOut = stats.bytesOut;
            s.peakRecvQueued = stats.peakRecvQueued;
            s.peakBuffered = stats.peakBuffered;
            s.lastRttMs = stats.lastRttMs;
            s.streamsOpen = live();
            return s;
        }
    }

    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    // -- the computer's side: opening ---------------------------------------------------------

    /**
     * Opens a stream to {@code port} of the phone, piped to {@code local}. The stream carries data
     * once the phone answers OPENED.
     *
     * @return the stream id
     * @throws RelayError no free stream or id, or the session is over (the pipe is not touched)
     */
    public int open(int port, Pipe local) throws RelayError {
        synchronized (lock) {
            if (role != Role.COMPUTER) {
                throw new RelayError("only the computer opens streams");
            }
            if (closed) {
                throw new RelayError("the relay session is over");
            }
            if (live() >= config.maxStreams) {
                throw new RelayError("too many streams");
            }
            if (nextSid > RelayLimits.SID_MAX) {
                throw new RelayError("the session's stream ids are used up");
            }
            Stream s = new Stream(nextSid++, clock.getAsLong());
            s.state = State.OPENING;
            s.port = port;
            s.pipe = local;
            s.openPending = true;
            s.recvAllowed = config.window;
            streams.put(s.sid, s);
            lock.notifyAll();
            return s.sid;
        }
    }

    // -- frames in ----------------------------------------------------------------------------

    /**
     * One relay frame's payload from the peer (called by the session's reader, never blocks on a
     * pipe).
     *
     * @throws RelayError the peer broke a rule: the session is already ended ({@link Events#closed})
     */
    public void onFrame(byte[] payload) throws RelayError {
        RelayFrame f;
        try {
            f = RelayFrame.decode(payload);
            synchronized (lock) {
                if (closed) {
                    return;
                }
                lastRecv = clock.getAsLong();
                stats.framesIn++;
                handle(f);
            }
        } catch (RelayError e) {
            log.warn("relay: protocol error: " + e.getMessage());
            die("protocol_error", e.getMessage(), Rst.PROTOCOL);
            throw e;
        }
    }

    private void handle(RelayFrame f) throws RelayError {
        switch (f.type) {
            case RelayFrame.PING:
                pongs.addLast(f.token);
                while (pongs.size() > RelayLimits.PONGS_MAX) {
                    pongs.pollFirst();
                }
                lock.notifyAll();
                return;
            case RelayFrame.PONG:
                if (f.token != 0 && (f.token == pingToken || f.token == prevToken)) {
                    stats.lastRttMs = Math.max(0, clock.getAsLong() - pingSentAt);
                    pingToken = 0;
                    prevToken = 0;
                    misses = 0;
                }
                return;
            case RelayFrame.OPEN:
                onOpen(f);
                return;
            default:
                break;
        }
        Stream s = streams.get(f.sid);
        if (s == null) {
            throw new RelayError(RelayFrame.typeName(f.type) + " for an unknown stream");
        }
        if (s.state == State.LINGER || s.state == State.RESETTING) {
            lingering(s, f);
            return;
        }
        switch (f.type) {
            case RelayFrame.OPENED:
                if (role != Role.COMPUTER || s.state != State.OPENING) {
                    throw new RelayError("OPENED without an OPEN");
                }
                if (f.credit > config.window) {
                    throw new RelayError("OPENED credit above the window");
                }
                s.state = State.OPEN;
                s.sendCredit = f.credit;
                s.peerWindow = f.credit;
                s.first = f.first;
                s.lastActivity = clock.getAsLong();
                s.announced = true;
                events.streamOpened(s.sid, s.port);
                startPumps(s);
                return;
            case RelayFrame.DATA:
                if (s.state != State.OPEN) {
                    throw new RelayError("DATA before the stream is open");
                }
                if (s.finRecv) {
                    throw new RelayError("DATA after FIN");
                }
                long cost = RelayLimits.cost(f.data.length);
                if (cost > s.recvAllowed) {
                    throw new RelayError("DATA beyond the credit given");
                }
                if (buffered + cost > RelayLimits.maxBufferedBytes(config.window)) {
                    throw new RelayError("more queued than the session may hold");
                }
                s.recvAllowed -= cost;
                s.recvQueue.addLast(f.data);
                s.recvQueued += cost;
                charge(cost);
                if (s.recvQueued > stats.peakRecvQueued) {
                    stats.peakRecvQueued = s.recvQueued;
                }
                stats.bytesIn += f.data.length;
                s.lastActivity = clock.getAsLong();
                lock.notifyAll();
                return;
            case RelayFrame.CREDIT:
                if (s.state != State.OPEN) {
                    throw new RelayError("CREDIT before the stream is open");
                }
                if (f.credit > s.onWire) {
                    throw new RelayError("CREDIT beyond what was sent");
                }
                s.onWire -= f.credit;
                s.sendCredit += f.credit;
                s.creditZeroSince = 0;
                lock.notifyAll();
                return;
            case RelayFrame.FIN:
                if (s.state != State.OPEN) {
                    throw new RelayError("FIN before the stream is open");
                }
                if (s.finRecv) {
                    throw new RelayError("second FIN");
                }
                s.finRecv = true;
                s.lastActivity = clock.getAsLong();
                lock.notifyAll();
                maybeFinish(s);
                return;
            case RelayFrame.RST:
                streams.remove(s.sid);
                clearQueues(s);
                s.state = State.LINGER;
                if (s.pipe != null) {
                    s.pipe.abort();
                }
                if (s.announced) {
                    events.streamClosed(s.sid, f.code, true);
                }
                lock.notifyAll();
                return;
            default:
                throw new RelayError("unexpected " + RelayFrame.typeName(f.type));
        }
    }

    private void onOpen(RelayFrame f) throws RelayError {
        if (role != Role.PHONE) {
            throw new RelayError("OPEN sent to the computer");
        }
        if (f.sid <= lastPeerSid) {
            throw new RelayError("stream id not above the last one");
        }
        if (f.credit > config.window) {
            throw new RelayError("OPEN credit above the window");
        }
        int ended = 0;
        for (Stream o : streams.values()) {
            if (o.state == State.LINGER || o.state == State.RESETTING) {
                ended++;
            }
        }
        if (ended >= RelayLimits.LINGER_MAX) {
            // (each ended stream is kept 10 s so its late frames are tolerated: no honest peer opens this many in that time)
            throw new RelayError("too many streams opened in 10 s");
        }
        lastPeerSid = f.sid;
        Stream s = new Stream(f.sid, clock.getAsLong());
        s.port = f.port;
        s.sendCredit = f.credit;
        s.peerWindow = f.credit;
        s.recvAllowed = config.window;
        streams.put(s.sid, s);
        if (live() >= config.maxStreams) {
            s.state = State.RESETTING;
            s.rstCode = Rst.POLICY;
            s.rstText = "too many streams";
            // (the same tolerance as for any stream this side ends)
            s.lingerData = s.recvAllowed;
            s.lingerFin = 1;
            lock.notifyAll();
            return;
        }
        s.state = State.CONNECTING;
        final Stream st = s;
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    connect(st);
                }
            });
        } catch (RejectedExecutionException e) {
            resetLocked(s, Rst.INTERNAL, "no thread");
        }
    }

    /** Late frames of a stream this side ended: tolerated within what could still be in flight. */
    private void lingering(Stream s, RelayFrame f) throws RelayError {
        // (DATA is bounded by its bytes alone: an honest peer may still have a whole window of small frames in flight)
        if (f.type != RelayFrame.DATA && ++s.lingerFrames > RelayLimits.LINGER_FRAMES) {
            throw new RelayError("too many frames for a stream that ended");
        }
        switch (f.type) {
            case RelayFrame.DATA:
                long cost = RelayLimits.cost(f.data.length);
                if (cost > s.lingerData) {
                    throw new RelayError("DATA beyond the credit given");
                }
                s.lingerData -= cost;
                return;
            case RelayFrame.CREDIT:
                if (f.credit > s.lingerCredit) {
                    throw new RelayError("CREDIT beyond what was sent");
                }
                s.lingerCredit -= f.credit;
                return;
            case RelayFrame.FIN:
                if (s.lingerFin-- <= 0) {
                    throw new RelayError("FIN for a stream that ended");
                }
                return;
            case RelayFrame.OPENED:
                if (s.lingerOpened-- <= 0) {
                    throw new RelayError("OPENED for a stream that ended");
                }
                return;
            case RelayFrame.RST:
                streams.remove(s.sid);
                return;
            default:
                throw new RelayError(RelayFrame.typeName(f.type) + " for a stream that ended");
        }
    }

    // -- streams ------------------------------------------------------------------------------

    private int live() {
        int n = 0;
        for (Stream s : streams.values()) {
            if (s.state == State.CONNECTING || s.state == State.OPENING || s.state == State.OPEN) {
                n++;
            }
        }
        return n;
    }

    /** The phone: connect to adbd for an OPEN (a worker thread). */
    private void connect(Stream s) {
        Acceptor.Accepted a;
        try {
            a = acceptor.accept(s.port);
        } catch (Acceptor.Refusal r) {
            synchronized (lock) {
                if (s.state == State.CONNECTING) {
                    resetLocked(s, r.code, r.getMessage());
                }
            }
            return;
        } catch (RuntimeException e) {
            synchronized (lock) {
                if (s.state == State.CONNECTING) {
                    resetLocked(s, Rst.INTERNAL, "internal error");
                }
            }
            return;
        }
        synchronized (lock) {
            if (s.state != State.CONNECTING || closed) {
                a.pipe.abort();
                return;
            }
            s.pipe = a.pipe;
            s.verifyReply = a.verifyReply;
            s.first = a.first;
            try {
                a.pipe.setReadTimeout(0);
                a.pipe.limitBuffers(config.window);
            } catch (IOException e) {
                resetLocked(s, Rst.RESET, "connection lost");
                return;
            }
            s.state = State.OPEN;
            s.openedPending = true;
            s.lastActivity = clock.getAsLong();
            s.announced = true;
                events.streamOpened(s.sid, s.port);
            startPumps(s);
            lock.notifyAll();
        }
    }

    private void startPumps(final Stream s) {
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    pumpIn(s);
                }
            });
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    pumpOut(s);
                }
            });
        } catch (RejectedExecutionException e) {
            resetLocked(s, Rst.INTERNAL, "no thread");
        }
    }

    private void charge(long cost) {
        buffered += cost;
        if (buffered > stats.peakBuffered) {
            stats.peakBuffered = buffered;
        }
    }

    private void clearQueues(Stream s) {
        buffered -= s.recvQueued + s.sendQueuedCost;
        s.recvQueue.clear();
        s.recvQueued = 0;
        s.sendQueue.clear();
        s.sendQueuedCost = 0;
        s.creditPending = 0;
        s.toCredit = 0;
        s.openPending = false;
        s.openedPending = false;
        s.finPending = false;
    }

    /** This side ends a stream: an RST goes out (lock held). */
    private void resetLocked(Stream s, int code, String text) {
        if (s.state == State.RESETTING || s.state == State.LINGER) {
            return;
        }
        boolean wasOpening = s.state == State.OPENING;
        s.lingerData = s.recvAllowed;
        s.lingerCredit = s.onWire;
        s.lingerFin = 1;
        s.lingerOpened = wasOpening ? 1 : 0;
        clearQueues(s);
        s.state = State.RESETTING;
        s.rstCode = code;
        s.rstText = text;
        Pipe p = s.pipe;
        if (p != null) {
            p.abort();
        }
        if (s.announced) {
            events.streamClosed(s.sid, code, false);
        }
        lock.notifyAll();
    }

    private void reset(Stream s, int code, String text) {
        synchronized (lock) {
            resetLocked(s, code, text);
        }
    }

    /** Both directions ended with FIN: the stream is done; late CREDIT frames are still tolerated (lock held). */
    private void maybeFinish(Stream s) {
        if (s.state != State.OPEN || !s.finSent || !s.finRecv || !s.finApplied) {
            return;
        }
        s.lingerData = 0;
        s.lingerFin = 0;
        s.lingerOpened = 0;
        s.lingerCredit = s.onWire;
        s.lingerSince = clock.getAsLong();
        clearQueues(s);
        s.state = State.LINGER;
        if (s.pipe != null) {
            s.pipe.close();
        }
        events.streamClosed(s.sid, 0, false);
        lock.notifyAll();
    }

    // -- the pumps ----------------------------------------------------------------------------

    /** Pipe to peer: reads only while it holds credit. */
    private void pumpIn(Stream s) {
        byte[] buf = new byte[RelayLimits.FRAME_MAX];
        int have = 0;
        boolean verify;
        synchronized (lock) {
            verify = s.verifyReply;
        }
        try {
            while (true) {
                int max;
                synchronized (lock) {
                    while (!closed && s.state == State.OPEN && s.sendCredit < RelayLimits.FRAME_COST_MIN) {
                        if (s.creditZeroSince == 0) {
                            s.creditZeroSince = clock.getAsLong();
                        }
                        lock.wait();
                    }
                    if (closed || s.state != State.OPEN) {
                        return;
                    }
                    s.creditZeroSince = 0;
                    max = (int) Math.min(s.sendCredit, RelayLimits.FRAME_MAX);
                    if (verify) {
                        max = Math.min(max, AdbGate.HEADER - have);
                    }
                }
                int n = s.pipe.read(buf, have, max);
                if (n < 0) {
                    synchronized (lock) {
                        // (section 14, "Closing": the OS reports a reset once. A write running now
                        // may have been told, leaving this read a plain end: no FIN until it ends.
                        // Its failure resets the stream; the stall rule bounds the wait.)
                        while (!closed && s.state == State.OPEN && s.writeSince != 0) {
                            lock.wait(20);
                        }
                        if (s.state == State.OPEN) {
                            if (verify && have > 0) {
                                resetLocked(s, Rst.NOT_ADB, "the reply is not adb");
                                return;
                            }
                            s.finPending = true;
                            lock.notifyAll();
                        }
                    }
                    return;
                }
                have += n;
                if (verify) {
                    if (have < AdbGate.HEADER) {
                        continue;
                    }
                    if (AdbGate.firstOf(buf) == 0) {
                        reset(s, Rst.NOT_ADB, "the reply is not adb");
                        return;
                    }
                    verify = false;
                }
                synchronized (lock) {
                    if (closed || s.state != State.OPEN) {
                        return;
                    }
                    long cost = RelayLimits.cost(have);
                    if (cost > s.sendCredit) {
                        throw new IllegalStateException("credit");
                    }
                    s.sendCredit -= cost;
                    s.sendQueue.addLast(RelayFrame.data(s.sid, buf, 0, have));
                    s.sendQueuedCost += cost;
                    charge(cost);
                    s.lastActivity = clock.getAsLong();
                    lock.notifyAll();
                }
                have = 0;
            }
        } catch (IOException e) {
            reset(s, Rst.RESET, "connection lost");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            reset(s, Rst.INTERNAL, "internal error");
        }
    }

    /** Peer to pipe: writes, then gives the credit back. */
    private void pumpOut(Stream s) {
        try {
            while (true) {
                byte[] chunk = null;
                synchronized (lock) {
                    while (!closed && s.state == State.OPEN && s.recvQueue.isEmpty()
                            && !(s.finRecv && !s.finApplied)) {
                        lock.wait();
                    }
                    if (closed || s.state != State.OPEN) {
                        return;
                    }
                    if (!s.recvQueue.isEmpty()) {
                        chunk = s.recvQueue.pollFirst();
                    }
                    s.writeSince = clock.getAsLong();
                }
                if (chunk != null) {
                    s.pipe.write(chunk, 0, chunk.length);
                } else {
                    s.pipe.shutdownOutput();
                }
                synchronized (lock) {
                    s.writeSince = 0;
                    if (s.state != State.OPEN) {
                        return;
                    }
                    if (chunk == null) {
                        s.finApplied = true;
                        maybeFinish(s);
                        return;
                    }
                    long cost = RelayLimits.cost(chunk.length);
                    s.recvQueued -= cost;
                    buffered -= cost;
                    s.toCredit += cost;
                    s.lastActivity = clock.getAsLong();
                    if (s.toCredit >= config.window / 4 || (s.finRecv && s.recvQueue.isEmpty())) {
                        s.creditPending += s.toCredit;
                        s.toCredit = 0;
                        lock.notifyAll();
                    }
                }
            }
        } catch (IOException e) {
            reset(s, Rst.RESET, "connection lost");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            reset(s, Rst.INTERNAL, "internal error");
        }
    }

    // -- frames out ---------------------------------------------------------------------------

    private void writeLoop() {
        try {
            while (true) {
                byte[] frame;
                synchronized (lock) {
                    while (true) {
                        if (closed) {
                            return;
                        }
                        frame = pickFrame();
                        if (frame != null) {
                            break;
                        }
                        lock.wait();
                    }
                    stats.framesOut++;
                }
                sink.write(frame);
            }
        } catch (IOException e) {
            die("sink_failed", "the carrier could not be written", Rst.RESET);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("relay: writer failed");
            die("sink_failed", "internal error", Rst.INTERNAL);
        }
    }

    /** The next frame, control before data; null when there is none (lock held). */
    private byte[] pickFrame() {
        if (!pongs.isEmpty()) {
            return RelayFrame.pong(pongs.pollFirst());
        }
        if (pingPending != 0) {
            long t = pingPending;
            pingPending = 0;
            return RelayFrame.ping(t);
        }
        for (Stream s : streams.values()) {
            switch (s.state) {
                case RESETTING:
                    s.state = State.LINGER;
                    s.lingerSince = clock.getAsLong();
                    return RelayFrame.rst(s.sid, s.rstCode, s.rstText);
                case OPENING:
                    if (s.openPending) {
                        s.openPending = false;
                        return RelayFrame.open(s.sid, s.port, 0, config.window);
                    }
                    break;
                case OPEN:
                    if (s.openedPending) {
                        s.openedPending = false;
                        return RelayFrame.opened(s.sid, s.first, config.window);
                    }
                    if (s.creditPending > 0) {
                        long n = Math.min(s.creditPending, 0xffffffffL);
                        s.creditPending -= n;
                        s.recvAllowed += n;
                        return RelayFrame.credit(s.sid, n);
                    }
                    if (s.finPending && s.sendQueue.isEmpty() && !s.finSent) {
                        s.finSent = true;
                        s.finPending = false;
                        s.lastActivity = clock.getAsLong();
                        byte[] fin = RelayFrame.fin(s.sid);
                        maybeFinish(s);
                        return fin;
                    }
                    break;
                default:
                    break;
            }
        }
        // data, one frame a stream in turn
        Map.Entry<Integer, Stream> e = streams.higherEntry(lastDataSid);
        for (int round = 0; round < 2; round++) {
            while (e != null) {
                Stream s = e.getValue();
                if (s.state == State.OPEN && !s.sendQueue.isEmpty()) {
                    lastDataSid = s.sid;
                    byte[] d = s.sendQueue.pollFirst();
                    long cost = RelayLimits.cost(d.length - 3);
                    s.sendQueuedCost -= cost;
                    buffered -= cost;
                    s.onWire += cost;
                    stats.bytesOut += d.length - 3;
                    return d;
                }
                e = streams.higherEntry(e.getKey());
            }
            e = streams.firstEntry();
        }
        return null;
    }

    // -- liveness and timeouts ----------------------------------------------------------------

    /**
     * The clock's work, once a second ({@link #schedule}) or by hand in a test: PINGs, the dead
     * peer, half-closed and stalled streams, streams that never opened, and the end of lingering.
     */
    public void tick() {
        String dead = null;
        synchronized (lock) {
            if (closed) {
                return;
            }
            long now = clock.getAsLong();
            if (pingToken != 0) {
                if (now - pingSentAt >= config.pongTimeoutMs()) {
                    misses++;
                    if (misses >= RelayLimits.PING_MISSES) {
                        dead = "no answer to " + misses + " pings";
                    } else {
                        sendPing(now);
                    }
                }
            } else if (now - lastRecv >= config.silenceMs || now - lastPingAt >= RelayLimits.FORCE_PING_MS) {
                sendPing(now);
            }
            if (dead == null) {
                List<Stream> gone = new ArrayList<>();
                for (Stream s : streams.values()) {
                    if (s.state == State.LINGER) {
                        if (now - s.lingerSince >= RelayLimits.LINGER_MS) {
                            gone.add(s);
                        }
                        continue;
                    }
                    boolean pongsComing = misses == 0;
                    if ((s.state == State.CONNECTING || s.state == State.OPENING)
                            && now - s.born >= RelayLimits.CONNECT_TIMEOUT_MS * 2L) {
                        resetLocked(s, Rst.TIMEOUT, "no answer in time");
                    } else if (s.state == State.OPEN) {
                        boolean localEof = s.finPending || s.finSent;
                        if (localEof != s.finRecv && now - s.lastActivity >= RelayLimits.HALF_CLOSED_MS) {
                            resetLocked(s, Rst.TIMEOUT, "half-closed too long");
                        } else if (pongsComing && s.creditZeroSince != 0 && now - s.creditZeroSince >= config.stallMs()) {
                            resetLocked(s, Rst.TIMEOUT, "the other side takes no data");
                        } else if (s.writeSince != 0 && now - s.writeSince >= config.stallMs()) {
                            resetLocked(s, Rst.TIMEOUT, "adbd takes no data");
                        }
                    }
                }
                for (Stream s : gone) {
                    streams.remove(s.sid);
                }
            }
        }
        if (dead != null) {
            log.warn("relay: peer dead");
            die("dead_peer", dead, Rst.RESET);
        }
    }

    private void sendPing(long now) {
        prevToken = pingToken;
        long t;
        do {
            t = ThreadLocalRandom.current().nextLong();
        } while (t == 0 || t == prevToken);
        pingToken = t;
        pingPending = t;
        pingSentAt = now;
        lastPingAt = now;
        lock.notifyAll();
    }

    // -- the end ------------------------------------------------------------------------------

    /** The carrier ended without a FIN or RST for the streams: each is reset toward its pipe (never a clean end). */
    public void onTransportEnd() {
        die("transport_ended", "the carrier ended", Rst.RESET);
    }

    /**
     * The app stops or the user taps Stop: RST(shutdown) for every stream (given a moment to go
     * out), then the session ends.
     */
    public void shutdown() {
        shutdown(RelayEnd.SHUTDOWN);
    }

    /** As {@link #shutdown()}; {@code reason} (a {@link RelayEnd} constant) is the RST's text and the session's end reason. */
    public void shutdown(String reason) {
        reason = RelayEnd.of(reason);
        synchronized (lock) {
            if (closed) {
                return;
            }
            for (Stream s : new ArrayList<>(streams.values())) {
                if (s.state == State.CONNECTING || s.state == State.OPENING || s.state == State.OPEN) {
                    resetLocked(s, Rst.SHUTDOWN, reason);
                }
            }
            long wallEnd = System.nanoTime() + 2_000_000_000L;
            while (!closed && started && anyResetting() && System.nanoTime() < wallEnd) {
                try {
                    lock.wait(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        die(reason, "stopped", Rst.SHUTDOWN);
    }

    private boolean anyResetting() {
        for (Stream s : streams.values()) {
            if (s.state == State.RESETTING) {
                return true;
            }
        }
        return false;
    }

    /** Ends the session: every pipe is reset, the carrier closed, the listener told. */
    private void die(String reason, String detail, int code) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            for (Stream s : streams.values()) {
                boolean live = s.state == State.CONNECTING || s.state == State.OPENING || s.state == State.OPEN;
                if (s.pipe != null) {
                    s.pipe.abort();
                }
                clearQueues(s);
                if (live && s.announced) {
                    events.streamClosed(s.sid, code, false);
                }
            }
            streams.clear();
            events.closed(reason, detail);
            lock.notifyAll();
        }
        sink.close();
    }
}
