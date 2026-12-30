package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/**
 * The scripts of protocol/fixtures/relay.json (the stateful rules: credit, ids, limits, late frames)
 * replayed against the real {@link RelayMux} as the phone. check_protocol.py replays the same
 * scripts against a model written from docs/PROTOCOL.md.
 */
public class RelayScriptTest {
    /** One script's run: the phone, a fake adbd, and what came out. */
    private static final class Run implements Acceptor, RelayMux.Sink {
        final List<RelayFrame> out = Collections.synchronizedList(new ArrayList<RelayFrame>());
        final List<MemPipe> made = Collections.synchronizedList(new ArrayList<MemPipe>());
        final Map<Integer, MemPipe> bySid = new HashMap<>();
        final Link.Log log = new Link.Log();
        final AtomicLong clock = new AtomicLong(1000);
        final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newCachedThreadPool();
        volatile boolean stall;
        volatile boolean failWrite;
        volatile boolean resetInWrite;
        volatile boolean refuse;
        volatile boolean sinkClosed;
        int outIndex;
        int opened;
        RelayMux phone;

        Run(int window) {
            phone = new RelayMux(RelayMux.Role.PHONE, new RelayConfig(10_000, window), this, this, pool,
                    new java.util.function.LongSupplier() {
                        @Override
                        public long getAsLong() {
                            return clock.get();
                        }
                    }, log, Link.QUIET);
            phone.start();
        }

        @Override
        public Accepted accept(int port) throws Refusal {
            if (refuse) {
                throw new Refusal(Rst.REFUSED, "connection refused");
            }
            MemPipe p = new MemPipe();
            if (stall) {
                p.stopWrites();
            }
            if (failWrite) {
                p.failWrites(new IOException("adbd gone"));
            }
            if (resetInWrite) {
                p.resetInWrite();
            }
            made.add(p);
            return new Accepted(p, RelayFrame.FIRST_AUTH, false);
        }

        @Override
        public void write(byte[] f) throws IOException {
            try {
                out.add(RelayFrame.decode(f));
            } catch (RelayError e) {
                throw new IOException(e);
            }
        }

        @Override
        public void close() {
            sinkClosed = true;
        }
    }

    @SuppressWarnings("unchecked")
    private static void play(Map<String, Object> script) throws Exception {
        String name = (String) script.get("name");
        Map<String, Object> cfg = (Map<String, Object>) script.get("config");
        int window = cfg == null ? 16384 : ((Long) cfg.get("window")).intValue();
        Run r = new Run(window);
        try {
            List<Object> steps = (List<Object>) script.get("steps");
            for (int i = 0; i < steps.size(); i++) {
                Map<String, Object> step = (Map<String, Object>) steps.get(i);
                String at = name + " step " + i;
                if (step.containsKey("in")) {
                    byte[] frame = RelayFrameTest.hex((String) step.get("in"));
                    int repeat = step.containsKey("repeat") ? ((Long) step.get("repeat")).intValue() : 1;
                    boolean ends = "protocol_error".equals(step.get("expect"));
                    for (int n = 0; n < repeat; n++) {
                        boolean last = n == repeat - 1;
                        try {
                            r.phone.onFrame(frame);
                        } catch (RelayError e) {
                            if (ends && last) {
                                assertTrue(at, r.phone.isClosed());
                                assertTrue(at, r.log.has("session protocol_error"));
                                assertTrue(at, r.sinkClosed);
                                return;
                            }
                            fail(at + " repetition " + n + ": the session ended (" + e.getMessage() + ")");
                        }
                    }
                    if (ends) {
                        fail(at + ": accepted, the script says it ends the session");
                    }
                } else if (step.containsKey("out")) {
                    out(r, (Map<String, Object>) step.get("out"), at);
                } else if (step.containsKey("adbd")) {
                    adbd(r, step, at);
                } else if (step.containsKey("wait_ms")) {
                    Thread.sleep((Long) step.get("wait_ms"));
                    assertEquals(at + ": a frame nobody expected", r.outIndex, r.out.size());
                } else {
                    fail(at + ": unknown step");
                }
            }
            Thread.sleep(100);
            assertEquals(name + ": a frame nobody expected at the end", r.outIndex, r.out.size());
            assertTrue(name, !r.phone.isClosed());
        } finally {
            r.pool.shutdownNow();
        }
    }

    private static void out(final Run r, Map<String, Object> want, String at) throws Exception {
        Link.await(at + ": the phone's next frame", new java.util.concurrent.Callable<Boolean>() {
            @Override
            public Boolean call() {
                return r.out.size() > r.outIndex;
            }
        });
        RelayFrame f = r.out.get(r.outIndex++);
        assertEquals(at, want.get("type"), RelayFrame.typeName(f.type));
        if (want.containsKey("sid")) {
            assertEquals(at, ((Long) want.get("sid")).intValue(), f.sid);
        }
        if (want.containsKey("code")) {
            assertEquals(at, ((Long) want.get("code")).intValue(), f.code);
        }
        if (want.containsKey("first")) {
            assertEquals(at, want.get("first"), new String[] {"", "STLS", "AUTH", "CNXN"}[f.first]);
        }
        if (want.containsKey("credit")) {
            assertEquals(at, (long) (Long) want.get("credit"), f.credit);
        }
        if (want.containsKey("len")) {
            assertEquals(at, ((Long) want.get("len")).intValue(), f.data.length);
        }
        if (want.containsKey("token")) {
            assertEquals(at, new java.math.BigInteger((String) want.get("token"), 16).longValue(), f.token);
        }
        if (f.type == RelayFrame.OPENED) {
            synchronized (r.made) {
                r.bySid.put(f.sid, r.made.get(r.opened++));
            }
        }
    }

    private static void adbd(Run r, Map<String, Object> step, String at) throws Exception {
        String what = (String) step.get("adbd");
        if (what.equals("stall")) {
            r.stall = true;
            synchronized (r.made) {
                for (MemPipe p : r.made) {
                    p.stopWrites();
                }
            }
        } else if (what.equals("fail_write")) {
            r.failWrite = true;
            synchronized (r.made) {
                for (MemPipe p : r.made) {
                    p.failWrites(new IOException("adbd gone"));
                }
            }
        } else if (what.equals("reset_in_write")) {
            r.resetInWrite = true;
            synchronized (r.made) {
                for (MemPipe p : r.made) {
                    p.resetInWrite();
                }
            }
        } else if (what.equals("refuse")) {
            r.refuse = true;
        } else if (what.equals("eof")) {
            r.bySid.get(((Long) step.get("sid")).intValue()).eof();
        } else if (what.equals("say")) {
            MemPipe p = r.bySid.get(((Long) step.get("sid")).intValue());
            int len = ((Long) step.get("len")).intValue();
            byte[] b = new byte[len];
            for (int i = 0; i < len; i++) {
                b[i] = (byte) i;
            }
            p.feed(b);
        } else {
            fail(at + ": unknown adbd action " + what);
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    public void everyScriptOfTheFixtureRunsAsTheFixtureSays() throws Exception {
        List<Object> scripts = (List<Object>) RelayFrameTest.fixture().get("scripts");
        assertTrue("scripts: " + scripts.size(), scripts.size() >= 29);
        for (Object o : scripts) {
            play((Map<String, Object>) o);
        }
    }
}
