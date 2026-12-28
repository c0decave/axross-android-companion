package io.github.c0decave.axross.companion.relay;

import java.io.IOException;
import java.net.SocketTimeoutException;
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
 * Anything else is refused with the reason.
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

    private final Connector connector;
    private final Policy policy;
    private final Set<Integer> keptOut;
    private final LongSupplier clock;
    private final ArrayDeque<Long> opens = new ArrayDeque<>();
    private final int timeoutMs;

    public AdbGate(Connector connector, Policy policy, Set<Integer> keptOut, LongSupplier clock) {
        this(connector, policy, keptOut, clock, RelayLimits.CONNECT_TIMEOUT_MS);
    }

    /** {@code timeoutMs}: for each connect and for the probe's reply (tests make it short). */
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
            throw new Refusal(Rst.POLICY, "the relay is switched off on the phone");
        }
        if (port < RelayLimits.PORT_MIN || port > 0xffff) {
            throw new Refusal(Rst.POLICY, "port outside 1024-65535");
        }
        if (keptOut.contains(port)) {
            throw new Refusal(Rst.POLICY, "that port is not available");
        }
        takeRate();
        int first = probe(port);
        Pipe pipe;
        try {
            pipe = connector.connect(LoopbackConnector.HOST, port, timeoutMs);
        } catch (SocketTimeoutException e) {
            throw new Refusal(Rst.TIMEOUT, "connect timed out");
        } catch (IOException e) {
            throw new Refusal(Rst.REFUSED, "connection refused");
        }
        return new Accepted(pipe, first, true);
    }

    private synchronized void takeRate() throws Refusal {
        long now = clock.getAsLong();
        while (!opens.isEmpty() && now - opens.peekFirst() >= RelayLimits.OPEN_RATE_WINDOW_MS) {
            opens.pollFirst();
        }
        if (opens.size() >= RelayLimits.OPEN_RATE_COUNT) {
            throw new Refusal(Rst.POLICY, "too many opens");
        }
        opens.addLast(now);
    }

    /** Connects, speaks adb's first word and reads the answer's header; the connection is closed. */
    private int probe(int port) throws Refusal {
        Pipe p;
        try {
            p = connector.connect(LoopbackConnector.HOST, port, timeoutMs);
        } catch (SocketTimeoutException e) {
            throw new Refusal(Rst.TIMEOUT, "connect timed out");
        } catch (IOException e) {
            throw new Refusal(Rst.REFUSED, "connection refused");
        }
        try {
            p.setReadTimeout(timeoutMs);
            byte[] hello = cnxn();
            p.write(hello, 0, hello.length);
            byte[] head = new byte[HEADER];
            int have = 0;
            while (have < HEADER) {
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
        } catch (SocketTimeoutException e) {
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
     * word is not the command's complement or the payload length is beyond adb's maximum.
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
