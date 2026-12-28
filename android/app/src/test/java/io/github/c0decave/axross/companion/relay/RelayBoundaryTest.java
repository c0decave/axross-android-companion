package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.Test;

/**
 * The edges of the credit and queue bounds, with the phone driven by hand (the test is the computer): what a
 * mutation of one comparison would change (the late-CREDIT bound after both FINs and after a reset, the
 * session's total at exactly its bound, credit given in advance, late frames of several streams at once).
 */
public class RelayBoundaryTest {
    /** A phone mux whose sink can be held: the writer sticks in the first frame it takes. */
    private static final class Rig {
        final Link.Pipes pipes = new Link.Pipes();
        final Link.Log log = new Link.Log();
        final AtomicLong clock = new AtomicLong(1000);
        final List<byte[]> sent = Collections.synchronizedList(new ArrayList<byte[]>());
        final ExecutorService pool = Executors.newCachedThreadPool();
        final RelayMux phone;
        volatile boolean block;
        final Object gate = new Object();

        Rig(int window) {
            phone = new RelayMux(RelayMux.Role.PHONE, new RelayConfig(10_000, window), new RelayMux.Sink() {
                @Override
                public void write(byte[] f) throws IOException {
                    sent.add(f);
                    synchronized (gate) {
                        while (block) {
                            try {
                                gate.wait();
                            } catch (InterruptedException e) {
                                throw new IOException(e);
                            }
                        }
                    }
                }

                @Override
                public void close() {
                }
            }, pipes, pool, new LongSupplier() {
                @Override
                public long getAsLong() {
                    return clock.get();
                }
            }, log, Link.QUIET);
            phone.start();
        }

        void unblock() {
            synchronized (gate) {
                block = false;
                gate.notifyAll();
            }
        }

        void open(final int sid, int window) throws Exception {
            phone.onFrame(RelayFrame.open(sid, 5555, 0, window));
            Link.await("opened " + sid, new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    return log.has("opened " + sid + " 5555");
                }
            });
        }

        long dataCost(int sid) throws Exception {
            long c = 0;
            synchronized (sent) {
                for (byte[] f : sent) {
                    RelayFrame d = RelayFrame.decode(f);
                    if (d.type == RelayFrame.DATA && d.sid == sid) {
                        c += RelayLimits.cost(d.data.length);
                    }
                }
            }
            return c;
        }

        boolean sentType(int type) throws Exception {
            synchronized (sent) {
                for (byte[] f : sent) {
                    if (RelayFrame.decode(f).type == type) {
                        return true;
                    }
                }
            }
            return false;
        }

        void done() {
            unblock();
            pool.shutdownNow();
        }
    }

    private static void await(String what, Callable<Boolean> c) throws Exception {
        Link.await(what, c);
    }

    // -- credit may only return what was sent ---------------------------------------------------

    @Test
    public void creditForTheFrameHeldInTheSinkIsTheOnlyEarlyCredit() throws Exception {
        final int w = 64 * 1024;
        final Rig r = new Rig(w);
        try {
            r.open(1, w);
            MemPipe p = r.pipes.pipe(0);
            // (open() returns when the mux has OPENED the stream, not when the OPENED frame is out: wait for the
            // frame, or the writer sticks in OPENED and no DATA frame ever reaches the sink)
            await("the OPENED frame is out", new Callable<Boolean>() {
                @Override
                public Boolean call() throws Exception {
                    return r.sentType(RelayFrame.OPENED);
                }
            });
            r.block = true; // the writer sticks in the first DATA frame it takes
            p.feed(new byte[w * 40]);
            await("the first DATA frame is in the sink", new Callable<Boolean>() {
                @Override
                public Boolean call() throws Exception {
                    return r.dataCost(1) > 0;
                }
            });
            // that frame (16384, at most) is "on the wire": its credit may come back once, the next one is credit in advance
            long first = r.dataCost(1);
            assertTrue("one frame: " + first, first <= RelayLimits.FRAME_MAX);
            r.phone.onFrame(RelayFrame.credit(1, first));
            try {
                r.phone.onFrame(RelayFrame.credit(1, 1));
                fail("credit in advance accepted");
            } catch (RelayError expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("CREDIT"));
            }
            assertTrue(r.phone.isClosed());
        } finally {
            r.done();
        }
    }

    /** What the peer may still send after the stream ended: its CREDITs for exactly what was sent, in pieces. */
    private void lateCredit(final boolean bothFins, final int firstPiece, final int tooMuch) throws Exception {
        int w = 64 * 1024;
        final Rig r = new Rig(w);
        try {
            r.open(1, w);
            final MemPipe p = r.pipes.pipe(0);
            p.feed(new byte[1000]);
            await("1000 bytes sent", new Callable<Boolean>() {
                @Override
                public Boolean call() throws Exception {
                    return r.dataCost(1) == 1000;
                }
            });
            if (bothFins) {
                p.eof();
                await("the phone's FIN", new Callable<Boolean>() {
                    @Override
                    public Boolean call() throws Exception {
                        return r.sentType(RelayFrame.FIN);
                    }
                });
                r.phone.onFrame(RelayFrame.fin(1));
                await("finished", new Callable<Boolean>() {
                    @Override
                    public Boolean call() {
                        return r.log.has("closed 1 0");
                    }
                });
            } else {
                p.failWrites(new IOException("adbd gone"));
                r.phone.onFrame(RelayFrame.data(1, new byte[1], 0, 1));
                await("reset", new Callable<Boolean>() {
                    @Override
                    public Boolean call() {
                        return r.log.has("closed 1 6");
                    }
                });
            }
            r.phone.onFrame(RelayFrame.credit(1, firstPiece));
            r.phone.onFrame(RelayFrame.credit(1, 1000 - firstPiece));
            assertFalse(r.phone.isClosed());
            try {
                r.phone.onFrame(RelayFrame.credit(1, tooMuch));
                fail("CREDIT above what was sent tolerated");
            } catch (RelayError expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("CREDIT"));
            }
            assertTrue(r.phone.isClosed());
        } finally {
            r.done();
        }
    }

    @Test
    public void lateCreditAfterBothFinsIsBoundedByWhatWasSent() throws Exception {
        lateCredit(true, 600, 1);
    }

    @Test
    public void lateCreditAfterAResetIsBoundedByWhatWasSent() throws Exception {
        lateCredit(false, 600, 1);
    }

    @Test
    public void oneBigLateCreditAfterBothFinsIsRefused() throws Exception {
        int w = 64 * 1024;
        final Rig r = new Rig(w);
        try {
            r.open(1, w);
            final MemPipe p = r.pipes.pipe(0);
            p.feed(new byte[1000]);
            await("1000 bytes sent", new Callable<Boolean>() {
                @Override
                public Boolean call() throws Exception {
                    return r.dataCost(1) == 1000;
                }
            });
            p.eof();
            await("the phone's FIN", new Callable<Boolean>() {
                @Override
                public Boolean call() throws Exception {
                    return r.sentType(RelayFrame.FIN);
                }
            });
            r.phone.onFrame(RelayFrame.fin(1));
            await("finished", new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    return r.log.has("closed 1 0");
                }
            });
            try {
                r.phone.onFrame(RelayFrame.credit(1, 1001));
                fail("1001 of 1000");
            } catch (RelayError expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("CREDIT"));
            }
        } finally {
            r.done();
        }
    }

    // -- late frames of several streams ----------------------------------------------------------

    @Test
    public void fourStreamsResetAtOnceEachKeepTheirOwnLateBudget() throws Exception {
        final int w = 64 * 1024;
        final Rig r = new Rig(w);
        try {
            for (int sid = 1; sid <= 4; sid++) {
                r.open(sid, w);
            }
            for (int i = 0; i < 4; i++) {
                r.pipes.pipe(i).failWrites(new IOException("adbd gone"));
            }
            for (int sid = 1; sid <= 4; sid++) {
                r.phone.onFrame(RelayFrame.data(sid, new byte[1], 0, 1));
            }
            await("all four reset", new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    return r.log.has("closed 1 6") && r.log.has("closed 2 6") && r.log.has("closed 3 6") && r.log.has("closed 4 6");
                }
            });
            // an honest peer had a window each, one frame of cost 256 used: the rest may arrive, in the smallest frames
            for (int sid = 1; sid <= 4; sid++) {
                for (int i = 0; i < (w - 256) / 256; i++) {
                    r.phone.onFrame(RelayFrame.data(sid, new byte[1], 0, 1));
                }
            }
            assertFalse(r.phone.isClosed());
            try {
                r.phone.onFrame(RelayFrame.data(1, new byte[1], 0, 1));
                fail("DATA beyond what was granted tolerated");
            } catch (RelayError expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("DATA"));
            }
        } finally {
            r.done();
        }
    }

    // -- the session's total, at exactly its bound ------------------------------------------------

    @Test
    public void theSessionMayHoldExactlyItsBoundAndNotOneByteMore() throws Exception {
        final int w = 16384;
        final Rig r = new Rig(w);
        try {
            r.block = true; // the writer sticks in the first frame (OPENED): every DATA frame of the phone queues
            for (int sid = 1; sid <= 4; sid++) {
                r.open(sid, w);
            }
            for (int i = 0; i < 4; i++) {
                MemPipe p = r.pipes.pipe(i);
                p.stopWrites(); // the socket takes nothing: nothing received is ever written or returned
                p.feed(new byte[w * 4]);
            }
            final long bound = RelayLimits.maxBufferedBytes(w);
            await("every send queue full", new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    return r.phone.stats().peakBuffered >= bound / 2;
                }
            });
            // every receive queue full, in 1-byte frames (cost 256): the session now holds exactly its bound
            for (int sid = 1; sid <= 4; sid++) {
                for (int i = 0; i < w / 256; i++) {
                    r.phone.onFrame(RelayFrame.data(sid, new byte[1], 0, 1));
                }
            }
            assertFalse(r.phone.isClosed());
            assertEquals(bound, r.phone.stats().peakBuffered);
        } finally {
            r.done();
        }
    }
}
