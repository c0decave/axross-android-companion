package io.github.c0decave.axross.companion.relay;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * The guard in front of the loopback connect (docs/PROTOCOL.md, section 14): a pinned key must not
 * turn the companion into a proxy to any local service. Per OPEN: the phone's switch, the port
 * range and the ports kept out, the rate, then a probe - connect, send an adb CNXN, accept only a
 * reply that is an adb header of CNXN, AUTH or STLS, close - and a second connect for the pipe.
 * Anything else is refused with the reason. The whole accept (both connects and the probe) has ONE
 * deadline, not one per step.
 *
 * <p>What the probe proves is the SHAPE of adb's first word, not that adbd answered: an app that
 * listens on the port and writes such a header passes (docs/PROTOCOL.md section 14, "What the
 * check does not prove").
 */
public final class AdbGate implements Acceptor {
    /** Whether the user's switch is on for the paired computer (M2 gives the real one). */
    public interface Policy {
        boolean allowed();
    }

    static final int HEADER = 24;
    static final int CNXN = 0x4e584e43;
    static final int AUTH = 0x48545541;
    static final int STLS = 0x534c5453;
    private static final int VERSION = 0x01000001;
    private static final int MAX_PAYLOAD = 1024 * 1024;
    /** adbd's AUTH request: type TOKEN (1) with a 20-byte token. */
    private static final int AUTH_TOKEN = 1;
    /** The size of the token adbd sends is 20 today (TOKEN_SIZE); a different one must not refuse a real adbd: 1 to 1024. */
    private static final int AUTH_TOKEN_SIZE_MIN = 1;
    private static final int AUTH_TOKEN_SIZE_MAX = 1024;

    private final Connector connector;
    private final Policy policy;
    private final Set<Integer> keptOut;
    private final LongSupplier clock;
    /** When each attempt was made (refused ones too), and when each pipe was established. */
    private final ArrayDeque<Long> attempts = new ArrayDeque<>();
    private final ArrayDeque<Long> opens = new ArrayDeque<>();
    private final int timeoutMs;

    public AdbGate(Connector connector, Policy policy, Set<Integer> keptOut, LongSupplier clock) {
        this(connector, policy, keptOut, clock, RelayLimits.CONNECT_TIMEOUT_MS);
    }

    /** {@code timeoutMs}: the one deadline of a whole accept, both connects and the probe included (tests make it short). */
    public AdbGate(Connector connector, Policy policy, Set<Integer> keptOut, LongSupplier clock, int timeoutMs) {
        this.timeoutMs = timeoutMs;
        this.connector = connector;
        this.policy = policy;
        this.keptOut = keptOut;
        this.clock = clock;
    }

    @Override
    public Accepted accept(int port) throws Refusal {
        if (!policy.allowed()) {
            throw new Refusal(Rst.POLICY, "the phone does not allow this connection now");
        }
        if (port < RelayLimits.PORT_MIN || port > 0xffff) {
            throw new Refusal(Rst.POLICY, "port outside 1024-65535");
        }
        if (keptOut.contains(port)) {
            throw new Refusal(Rst.POLICY, "that port is not available");
        }
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        takeAttempt();
        int first = probe(port, deadline);
        Pipe pipe;
        try {
            pipe = connector.connect(LoopbackConnector.HOST, port, remaining(deadline, Rst.TIMEOUT));
        } catch (InterruptedIOException e) {
            throw new Refusal(Rst.TIMEOUT, "connect timed out");
        } catch (IOException e) {
            throw new Refusal(Rst.REFUSED, "connection refused");
        }
        synchronized (this) {
            opens.addLast(clock.getAsLong());
        }
        return new Accepted(pipe, first, true);
    }

    /** Milliseconds left to the deadline (at least 1 for the connector); a Refusal when none is. */
    private static int remaining(long deadline, int code) throws Refusal {
        long ms = (deadline - System.nanoTime()) / 1_000_000L;
        if (ms <= 0) {
            throw new Refusal(code, code == Rst.NOT_ADB ? "no adb reply in time" : "connect timed out");
        }
        return (int) Math.min(ms, Integer.MAX_VALUE);
    }

    /**
     * The rate: at most {@link RelayLimits#OPEN_RATE_COUNT} pipes established and at most
     * {@link RelayLimits#ATTEMPT_RATE_COUNT} attempts (refused or failed ones included) in
     * {@link RelayLimits#OPEN_RATE_WINDOW_MS}. A refused OPEN costs only the lenient second
     * bound, so adb's own retries while adbd restarts (about one a second) never lock themselves out.
     */
    private synchronized void takeAttempt() throws Refusal {
        long now = clock.getAsLong();
        slide(attempts, now);
        slide(opens, now);
        if (opens.size() >= RelayLimits.OPEN_RATE_COUNT) {
            throw new Refusal(Rst.POLICY, "too many opens, retry in " + retryIn(opens, now) + " s");
        }
        if (attempts.size() >= RelayLimits.ATTEMPT_RATE_COUNT) {
            throw new Refusal(Rst.POLICY, "too many attempts, retry in " + retryIn(attempts, now) + " s");
        }
        attempts.addLast(now);
    }

    private static void slide(ArrayDeque<Long> q, long now) {
        while (!q.isEmpty() && now - q.peekFirst() >= RelayLimits.OPEN_RATE_WINDOW_MS) {
            q.pollFirst();
        }
    }

    private static long retryIn(ArrayDeque<Long> q, long now) {
        long ms = RelayLimits.OPEN_RATE_WINDOW_MS - (now - q.peekFirst());
        return Math.max(1, (ms + 999) / 1000);
    }

    /** Connects, speaks adb's first word and reads the answer's header; the connection is closed. */
    private int probe(int port, long deadline) throws Refusal {
        Pipe p;
        try {
            p = connector.connect(LoopbackConnector.HOST, port, remaining(deadline, Rst.TIMEOUT));
        } catch (InterruptedIOException e) {
            throw new Refusal(Rst.TIMEOUT, "connect timed out");
        } catch (IOException e) {
            throw new Refusal(Rst.REFUSED, "connection refused");
        }
        try {
            byte[] hello = cnxn();
            p.write(hello, 0, hello.length);
            byte[] head = new byte[HEADER];
            int have = 0;
            while (have < HEADER) {
                // (the time is what is left of the whole accept: a peer that drips a byte at a time gets no more)
                p.setReadTimeout(remaining(deadline, Rst.NOT_ADB));
                int n = p.read(head, have, HEADER - have);
                if (n < 0) {
                    throw new Refusal(Rst.NOT_ADB, "no adb reply");
                }
                have += n;
            }
            int first = firstOf(head);
            if (first == 0) {
                throw new Refusal(Rst.NOT_ADB, "the reply is not adb");
            }
            return first;
        } catch (InterruptedIOException e) {
            throw new Refusal(Rst.NOT_ADB, "no adb reply in time");
        } catch (IOException e) {
            throw new Refusal(Rst.NOT_ADB, "no adb reply");
        } finally {
            p.abort();
        }
    }

    /** A host CNXN: version, max data, banner "host::" (the checksum of the banner, as adbd's old versions want). */
    static byte[] cnxn() {
        byte[] banner = {'h', 'o', 's', 't', ':', ':', 0};
        int sum = 0;
        for (byte b : banner) {
            sum += b & 0xff;
        }
        ByteBuffer b = ByteBuffer.allocate(HEADER + banner.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(CNXN).putInt(VERSION).putInt(4096).putInt(banner.length).putInt(sum).putInt(~CNXN).put(banner);
        return b.array();
    }

    /**
     * What an adb header says first: 3 (CNXN), 2 (AUTH) or 1 (STLS), else 0 - also when the magic
     * word is not the command's complement or the payload length is beyond adb's maximum, an AUTH
     * is no token request (arg0 1, a token of 1 to 1024 bytes: adbd's is 20 today, and a squatter can write 20 as easily), an STLS has a payload, or the header is our own CNXN
     * read back. A look at the shape, not a proof of adbd.
     */
    static int firstOf(byte[] head) {
        ByteBuffer b = ByteBuffer.wrap(head, 0, HEADER).order(ByteOrder.LITTLE_ENDIAN);
        int command = b.getInt();
        b.getInt();
        b.getInt();
        long length = b.getInt() & 0xffffffffL;
        b.getInt();
        int magic = b.getInt();
        if (magic != ~command || length > MAX_PAYLOAD) {
            return 0;
        }
        int arg0 = ByteBuffer.wrap(head, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        int arg1 = ByteBuffer.wrap(head, 8, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (command == CNXN && arg0 == VERSION && arg1 == 4096 && length == cnxn().length - HEADER) {
            // (our own header read back: an echo is no adbd)
            return 0;
        }
        if (command == AUTH && (arg0 != AUTH_TOKEN || length < AUTH_TOKEN_SIZE_MIN || length > AUTH_TOKEN_SIZE_MAX)) {
            return 0;
        }
        if (command == STLS && length != 0) {
            return 0;
        }
        if (command == STLS) {
            return RelayFrame.FIRST_STLS;
        }
        if (command == AUTH) {
            return RelayFrame.FIRST_AUTH;
        }
        if (command == CNXN) {
            return RelayFrame.FIRST_CNXN;
        }
        return 0;
    }
}
