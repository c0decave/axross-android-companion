package io.github.c0decave.axross.companion.relay;

import io.github.c0decave.axross.companion.protocol.Session;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** A computer's and a phone's mux wired together, with a fake clock, a tap on both directions and ways to cut them. */
final class Link implements AutoCloseable {
    static final Session.Log QUIET = new Session.Log() {
        @Override
        public void info(String line) {
        }

        @Override
        public void warn(String line) {
        }
    };

    /** An acceptor that hands out the pipes the test made, in order, and remembers the ports asked. */
    static final class Pipes implements Acceptor {
        final List<MemPipe> made = Collections.synchronizedList(new ArrayList<MemPipe>());
        final List<Integer> ports = Collections.synchronizedList(new ArrayList<Integer>());
        volatile Refusal refuse;
        volatile boolean verify;
        volatile int first = RelayFrame.FIRST_CNXN;

        @Override
        public Accepted accept(int port) throws Refusal {
            ports.add(port);
            if (refuse != null) {
                throw refuse;
            }
            MemPipe p = new MemPipe();
            made.add(p);
            return new Accepted(p, first, verify);
        }

        MemPipe pipe(int i) throws InterruptedException {
            long end = System.nanoTime() + 10_000_000_000L;
            while (made.size() <= i) {
                if (System.nanoTime() > end) {
                    throw new AssertionError("no pipe " + i);
                }
                Thread.sleep(2);
            }
            return made.get(i);
        }
    }

    /** What happened, as lines. */
    static final class Log implements RelayMux.Events {
        final List<String> lines = Collections.synchronizedList(new ArrayList<String>());

        @Override
        public void streamOpened(int sid, int port) {
            lines.add("opened " + sid + " " + port);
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

    final AtomicLong clock = new AtomicLong(1_000_000);
    final ExecutorService pool = Executors.newCachedThreadPool(new java.util.concurrent.ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }
    });
    final Pipes pipes = new Pipes();
    final Log phoneLog = new Log();
    final Log computerLog = new Log();
    /** Frames each way (decoded), for the tests that look at what was sent. */
    final List<RelayFrame> toPhone = Collections.synchronizedList(new ArrayList<RelayFrame>());
    final List<RelayFrame> toComputer = Collections.synchronizedList(new ArrayList<RelayFrame>());
    /** Cut a direction: the frames vanish (a peer that does not hear, or a path that swallows). */
    volatile boolean cutToPhone;
    volatile boolean cutToComputer;
    final RelayConfig config;
    final RelayMux phone;
    final RelayMux computer;

    Link(RelayConfig config) {
        this.config = config;
        phone = new RelayMux(RelayMux.Role.PHONE, config, new RelayMux.Sink() {
            @Override
            public void write(byte[] f) throws IOException {
                deliver(f, toComputer, cutToComputer, computer);
            }

            @Override
            public void close() {
                computer.onTransportEnd();
            }
        }, pipes, pool, new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        }, phoneLog, QUIET);
        computer = new RelayMux(RelayMux.Role.COMPUTER, config, new RelayMux.Sink() {
            @Override
            public void write(byte[] f) throws IOException {
                deliver(f, toPhone, cutToPhone, phone);
            }

            @Override
            public void close() {
                phone.onTransportEnd();
            }
        }, null, pool, new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        }, computerLog, QUIET);
        phone.start();
        computer.start();
    }

    private static void deliver(byte[] f, List<RelayFrame> tap, boolean cut, RelayMux to) throws IOException {
        try {
            tap.add(RelayFrame.decode(f));
        } catch (RelayError e) {
            throw new IOException(e);
        }
        if (cut) {
            return;
        }
        try {
            to.onFrame(f);
        } catch (RelayError e) {
            // (the receiver ended the session)
        }
    }

    /** Moves the fake clock and runs both muxes' timers. */
    void advance(long ms) {
        clock.addAndGet(ms);
        phone.tick();
        computer.tick();
    }

    /** Moves the fake clock and runs only the computer's timer (the one under test). */
    void advanceComputer(long ms) {
        clock.addAndGet(ms);
        computer.tick();
    }

    /**
     * Waits until every PING sent either way has its PONG delivered: after {@link #advance} a PONG can still be in
     * the other side's writer thread, and a tick that finds a PING unanswered counts a miss instead of sending the
     * next PING (a test that steps the clock in small steps must not outrun the threads).
     */
    void settle() throws Exception {
        long end = System.nanoTime() + 10_000_000_000L;
        int last = -1;
        int stable = 0;
        while (stable < 4) {
            int total = toPhone.size() + toComputer.size();
            boolean balanced = count(toPhone, RelayFrame.PING) <= count(toComputer, RelayFrame.PONG)
                    && count(toComputer, RelayFrame.PING) <= count(toPhone, RelayFrame.PONG);
            // (balanced AND quiet for a few polls: a PING that is still being queued shows in no tap yet)
            stable = balanced && total == last ? stable + 1 : 0;
            last = total;
            if (System.nanoTime() > end) {
                throw new AssertionError("timed out waiting for every PING to be answered");
            }
            Thread.sleep(5);
        }
    }

    private static int count(List<RelayFrame> frames, int type) {
        int n = 0;
        for (RelayFrame f : new ArrayList<>(frames)) {
            n += f.type == type ? 1 : 0;
        }
        return n;
    }

    /** Polls until the condition holds (real time, 10 s at most). */
    static void await(String what, java.util.concurrent.Callable<Boolean> cond) throws Exception {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!cond.call()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(2);
        }
    }

    @Override
    public void close() {
        phone.onTransportEnd();
        computer.onTransportEnd();
        pool.shutdownNow();
    }

    static byte[] pattern(int seed, int n) {
        byte[] b = new byte[n];
        long x = seed * 2654435761L + 12345;
        for (int i = 0; i < n; i++) {
            x = x * 6364136223846793005L + 1442695040888963407L;
            b[i] = (byte) (x >>> 33);
        }
        return b;
    }
}
