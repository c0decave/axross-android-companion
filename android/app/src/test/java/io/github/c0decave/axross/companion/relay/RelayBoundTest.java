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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.After;
import org.junit.Test;

/**
 * What the relay holds in memory, whatever the peer does (docs/PROTOCOL.md section 14, "Bounds"),
 * and that an honest peer is not killed by the bounds. The first four are the reviewer's probes,
 * kept as tests.
 */
public class RelayBoundTest {
    private final List<byte[]> sent = Collections.synchronizedList(new ArrayList<byte[]>());
    private final Link.Pipes pipes = new Link.Pipes();
    private final Link.Log log = new Link.Log();
    private final AtomicLong clock = new AtomicLong(1000);
    private final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newCachedThreadPool();
    private final CountDownLatch carrierBlocked = new CountDownLatch(1);
    private volatile boolean blockCarrier;
    private RelayMux phone;

    private RelayMux phone(int window) {
        phone = new RelayMux(RelayMux.Role.PHONE, new RelayConfig(10_000, window), new RelayMux.Sink() {
            @Override
            public void write(byte[] f) throws IOException {
                sent.add(f);
                if (blockCarrier) {
                    try {
                        carrierBlocked.await();
                    } catch (InterruptedException e) {
                        throw new IOException(e);
                    }
                }
            }

            @Override
            public void close() {
            }
        }, pipes, pool, new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        }, log, Link.QUIET);
        phone.start();
        return phone;
    }

    @After
    public void stop() {
        carrierBlocked.countDown();
        pool.shutdownNow();
    }

    private void opened(int sid, long credit) throws Exception {
        phone.onFrame(RelayFrame.open(sid, 5555, 0, credit));
        final String line = "opened " + sid + " 5555";
        Link.await(line, new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return log.has(line);
            }
        });
    }

    private int dataFrames() {
        int n = 0;
        synchronized (sent) {
            for (byte[] f : sent) {
                if (f[0] == RelayFrame.DATA) {
                    n++;
                }
            }
        }
        return n;
    }

    private boolean sentRst(int code) {
        synchronized (sent) {
            for (byte[] f : sent) {
                if (f[0] == RelayFrame.RST && f[3] == code) {
                    return true;
                }
            }
        }
        return false;
    }

    // -- credit returns only what was sent (F1) -----------------------------------------------

    @Test
    public void creditForBytesStillQueuedIsAnErrorSoTheSendQueueNeverGrowsPastTheWindow() throws Exception {
        final int w = 64 * 1024;
        blockCarrier = true; // (the peer does not read its TCP: the writer is stuck in its first frame)
        phone(w);
        opened(1, w);
        MemPipe p = pipes.pipe(0);
        p.feed(new byte[64 * 1024 * 40]); // 2.5 MiB waiting at adbd
        Link.await("window read", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return p.consumed() >= w;
            }
        });
        // the hostile peer "returns" the whole window, over and over, hoping the phone reads on
        try {
            for (int i = 0; i < 40; i++) {
                phone.onFrame(RelayFrame.credit(1, w));
                Thread.sleep(20);
            }
            fail("the credit for unsent bytes was accepted");
        } catch (RelayError expected) {
            // (as it must)
        }
        Thread.sleep(200);
        assertTrue("read " + p.consumed(), p.consumed() <= w);
        assertTrue(log.has("session protocol_error"));
    }

    @Test
    public void creditMayReturnExactlyWhatWentOutAndNotOneByteMore() throws Exception {
        final int w = 64 * 1024;
        phone(w);
        opened(1, w);
        MemPipe p = pipes.pipe(0);
        p.feed(new byte[3000]);
        Link.await("sent", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return dataFrames() == 1;
            }
        });
        phone.onFrame(RelayFrame.credit(1, 2000));
        phone.onFrame(RelayFrame.credit(1, 1000));
        try {
            phone.onFrame(RelayFrame.credit(1, 1));
            fail("credit beyond what went out");
        } catch (RelayError expected) {
            // (as it must)
        }
    }

    // -- the cost of a frame (F2) -------------------------------------------------------------

    @Test
    public void tinyDataFramesCostAtLeast256SoAWindowOfThemIsRefusedAtTheWindowAndHoldsLittle() throws Exception {
        final int w = 1024 * 1024;
        phone(w);
        opened(1, w);
        pipes.pipe(0).stopWrites(); // adbd takes nothing: the queue stays
        byte[] one = RelayFrame.data(1, new byte[1], 0, 1);
        int n = 0;
        try {
            for (int i = 0; i < w; i++) {
                phone.onFrame(one);
                n++;
            }
            fail("a window of 1-byte frames was accepted");
        } catch (RelayError expected) {
            // (the 4097th)
        }
        assertEquals(w / RelayLimits.FRAME_COST_MIN, n);
        assertTrue(phone.stats().peakBuffered <= (long) w);
    }

    @Test
    public void allStreamsTogetherNeverHoldMoreThanTheSessionBound() throws Exception {
        final int w = 256 * 1024;
        phone(w);
        for (int sid = 1; sid <= RelayLimits.MAX_STREAMS; sid++) {
            opened(sid, w);
            pipes.pipe(sid - 1).stopWrites();
        }
        // every stream takes its whole window as the smallest frames there are
        for (int sid = 1; sid <= RelayLimits.MAX_STREAMS; sid++) {
            byte[] one = RelayFrame.data(sid, new byte[1], 0, 1);
            for (int i = 0; i < w / RelayLimits.FRAME_COST_MIN; i++) {
                phone.onFrame(one);
            }
        }
        assertFalse(phone.isClosed());
        assertEquals((long) RelayLimits.MAX_STREAMS * w, phone.stats().peakBuffered);
        assertTrue(phone.stats().peakBuffered <= RelayLimits.maxBufferedBytes(w));
    }

    @Test
    public void whatAdbdDribblesIsChargedByTheFrameToo() throws Exception {
        final int w = 64 * 1024;
        blockCarrier = true;
        phone(w);
        opened(1, w);
        MemPipe p = pipes.pipe(0);
        for (int i = 0; i < 2000; i++) {
            p.feed(new byte[] {1}); // one byte per read
        }
        Thread.sleep(500);
        // (frames of one byte cost 256 each: the window holds 256 of them, no more is read)
        assertTrue("read " + p.consumed(), p.consumed() <= w / RelayLimits.FRAME_COST_MIN + 1);
    }

    // -- an honest peer's late frames are not an attack (F3) ----------------------------------

    private int lateFramesAccepted(int window, int frameLen) throws Exception {
        phone(window);
        opened(1, window);
        pipes.pipe(0).failWrites(new IOException("adbd gone"));
        phone.onFrame(RelayFrame.data(1, new byte[10], 0, 10));
        Link.await("reset", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return log.has("closed 1 6");
            }
        });
        int n = 0;
        try {
            while (n < 100_000) {
                phone.onFrame(RelayFrame.data(1, new byte[frameLen], 0, frameLen));
                n++;
            }
        } catch (RelayError e) {
            assertTrue(e.getMessage(), e.getMessage().contains("DATA beyond the credit given"));
        }
        return n;
    }

    @Test
    public void afterAResetTheHonestPeersWholeWindowInFlightIsTolerated() throws Exception {
        // the reviewer's numbers: window 256 KiB, frames of 3000 bytes; the peer may still send what was not yet used
        long left = 256 * 1024 - RelayLimits.FRAME_COST_MIN; // (the 10 byte frame that was written before the failure)
        assertEquals(left / 3000, lateFramesAccepted(256 * 1024, 3000));
    }

    @Test
    public void afterAResetTheMaximumWindowOfSmallFramesIsTolerated() throws Exception {
        long left = RelayLimits.WINDOW_MAX - RelayLimits.FRAME_COST_MIN;
        assertEquals(left / 3000, lateFramesAccepted(RelayLimits.WINDOW_MAX, 3000));
    }

    @Test
    public void afterAResetTheMaximumWindowOfTinyFramesIsTolerated() throws Exception {
        long left = RelayLimits.WINDOW_MAX - RelayLimits.FRAME_COST_MIN;
        assertEquals(left / RelayLimits.FRAME_COST_MIN, lateFramesAccepted(RelayLimits.WINDOW_MAX, 1));
    }

    @Test
    public void streamsThePhoneEndedAreRememberedForTheirTimeNotForAHandfulOnly() throws Exception {
        phone(64 * 1024);
        pipes.refuse = new Acceptor.Refusal(Rst.REFUSED, "no");
        for (int sid = 1; sid <= 40; sid++) {
            phone.onFrame(RelayFrame.open(sid, 5555, 0, 64 * 1024));
            final int n = sid;
            Link.await("rst " + sid, new Callable<Boolean>() {
                @Override
                public Boolean call() {
                    synchronized (sent) {
                        for (byte[] f : sent) {
                            if (f[0] == RelayFrame.RST && ((f[1] & 0xff) << 8 | (f[2] & 0xff)) == n) {
                                return true;
                            }
                        }
                    }
                    return false;
                }
            });
        }
        // the oldest one's FIN, which was in flight, is still no error
        phone.onFrame(RelayFrame.fin(1));
        assertFalse(phone.isClosed());
    }

    @Test
    public void aPeerThatOpensFasterThanAnyHonestOneEndsTheSession() throws Exception {
        phone(64 * 1024);
        pipes.refuse = new Acceptor.Refusal(Rst.POLICY, "no");
        try {
            for (int sid = 1; sid <= 400; sid++) {
                phone.onFrame(RelayFrame.open(sid, 5555, 0, 64 * 1024));
                if (sid % 8 == 0) {
                    Thread.sleep(3);
                }
            }
            fail("400 opens in no time were accepted");
        } catch (RelayError expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("too many streams opened"));
        }
    }

    // -- the credit of an OPEN is the least that lets a frame go (F6) -------------------------

    @Test
    public void anOpenWithLessCreditThanAFrameCostsEndsTheSession() throws Exception {
        phone(64 * 1024);
        try {
            phone.onFrame(RelayFrame.open(1, 5555, 0, RelayLimits.FRAME_COST_MIN - 1));
            fail("accepted");
        } catch (RelayError expected) {
            // (as it must)
        }
    }

    @Test
    public void thePhoneNeverSendsMoreThanTheCreditItHoldsEvenWhenTheOpenGaveTheLeast() throws Exception {
        phone(64 * 1024);
        pipes.verify = true;
        // credit 300: a 24 byte frame costs 256, so 44 are left, which is less than any frame costs
        phone.onFrame(RelayFrame.open(1, 5555, 0, 300));
        Link.await("open", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return log.has("opened 1 5555");
            }
        });
        MemPipe p = pipes.pipe(0);
        byte[] reply = adbdReply();
        p.feed(reply);
        p.feed(new byte[24]);
        Link.await("first frame", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return dataFrames() == 1;
            }
        });
        Thread.sleep(300);
        assertEquals(1, dataFrames());
        assertFalse(sentRst(Rst.INTERNAL));
        assertFalse(phone.isClosed());
        // the peer writes it out and gives the credit back: the next frame goes
        phone.onFrame(RelayFrame.credit(1, 256));
        Link.await("second frame", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return dataFrames() == 2;
            }
        });
        assertEquals(48, p.consumed());
    }

    /** What an adbd that wants authentication says first. */
    static byte[] adbdReply() {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.putInt(AdbGate.AUTH).putInt(1).putInt(0).putInt(20).putInt(0).putInt(~AdbGate.AUTH);
        return b.array();
    }
}
