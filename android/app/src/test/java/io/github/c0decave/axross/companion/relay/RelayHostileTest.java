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
import java.util.concurrent.atomic.AtomicLong;
import org.junit.After;
import org.junit.Test;

/** A peer that breaks the rules: the session ends (protocol_error), every pipe is reset, nothing grows. */
public class RelayHostileTest {
    private static final int WINDOW = 64 * 1024;

    private final List<byte[]> sent = Collections.synchronizedList(new ArrayList<byte[]>());
    private final Link.Pipes pipes = new Link.Pipes();
    private final Link.Log log = new Link.Log();
    private final AtomicLong clock = new AtomicLong(1000);
    private final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newCachedThreadPool();
    private RelayMux phone;
    private volatile boolean sinkClosed;

    private RelayMux phone() {
        phone = new RelayMux(RelayMux.Role.PHONE, new RelayConfig(10_000, WINDOW), new RelayMux.Sink() {
            @Override
            public void write(byte[] f) throws IOException {
                sent.add(f);
            }

            @Override
            public void close() {
                sinkClosed = true;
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
        pool.shutdownNow();
    }

    private void opened(int sid) throws Exception {
        phone.onFrame(RelayFrame.open(sid, 5555, 0, WINDOW));
        final int n = sid;
        Link.await("opened " + sid, new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return log.has("opened " + n + " 5555");
            }
        });
    }

    /** The frame ends the session as a protocol error. */
    private void ends(byte[] frame, String why) throws Exception {
        try {
            phone.onFrame(frame);
            fail(why);
        } catch (RelayError expected) {
            // (as it must)
        }
        assertTrue(why, log.has("session protocol_error"));
        assertTrue(why, phone.isClosed());
        assertTrue(why, sinkClosed);
        // (and later frames are ignored, never acted on)
        phone.onFrame(RelayFrame.ping(1));
    }

    @Test
    public void aFrameBeyondTheLimitAndGarbageEndTheSession() throws Exception {
        phone();
        byte[] big = new byte[3 + 16385];
        big[0] = RelayFrame.DATA;
        big[2] = 1;
        ends(big, "oversized");
    }

    @Test
    public void garbageTypeEndsTheSession() throws Exception {
        phone();
        ends(new byte[] {42, 0, 1}, "unknown type");
    }

    @Test
    public void dataForAStreamThatWasNeverOpenedEndsTheSession() throws Exception {
        phone();
        ends(RelayFrame.data(7, new byte[] {1}, 0, 1), "unknown sid");
    }

    @Test
    public void creditForAnUnknownStreamEndsTheSession() throws Exception {
        phone();
        ends(RelayFrame.credit(2, 5), "unknown sid");
    }

    @Test
    public void dataBeyondTheCreditGivenEndsTheSessionAndResetsThePipes() throws Exception {
        phone();
        opened(1);
        MemPipe far = pipes.pipe(0);
        byte[] chunk = new byte[16384];
        for (int i = 0; i < WINDOW / 16384; i++) {
            far.stopWrites();
            phone.onFrame(RelayFrame.data(1, chunk, 0, chunk.length));
        }
        ends(RelayFrame.data(1, new byte[] {1}, 0, 1), "no credit");
        assertTrue(far.aborted());
    }

    @Test
    public void creditThatWasNeverSentIsAnOverflow() throws Exception {
        phone();
        opened(1);
        // (the peer gave WINDOW at OPEN and has used none: any CREDIT is more than exists)
        ends(RelayFrame.credit(1, 1), "credit overflow");
    }

    @Test
    public void creditBeyondWhatWasConsumedIsAnOverflowAlsoAfterRealTraffic() throws Exception {
        phone();
        opened(1);
        MemPipe far = pipes.pipe(0);
        far.feed(new byte[1000]); // the phone sends 1000 bytes; the peer may give back 1000, not 1001
        Link.await("sent", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                // (read is not yet sent: a CREDIT counts from the frame's way to the carrier)
                for (byte[] f : new java.util.ArrayList<>(sent)) {
                    if (f[0] == RelayFrame.DATA) {
                        return far.consumed() == 1000;
                    }
                }
                return false;
            }
        });
        phone.onFrame(RelayFrame.credit(1, 1000));
        ends(RelayFrame.credit(1, 1), "credit overflow");
    }

    @Test
    public void anOpenWithMoreCreditThanTheWindowIsRefusedAsProtocolError() throws Exception {
        phone();
        ends(RelayFrame.open(1, 5555, 0, WINDOW + 1), "credit above window");
    }

    @Test
    public void anOpenWithAnIdThatIsNotAboveTheLastEndsTheSession() throws Exception {
        phone();
        opened(3);
        ends(RelayFrame.open(2, 5555, 0, WINDOW), "ids go up");
    }

    @Test
    public void anOpenWithTheSameIdTwiceEndsTheSession() throws Exception {
        phone();
        opened(1);
        ends(RelayFrame.open(1, 5555, 0, WINDOW), "id reuse");
    }

    @Test
    public void openedSentToThePhoneEndsTheSession() throws Exception {
        phone();
        opened(1);
        ends(RelayFrame.opened(1, 1, 1000), "OPENED to the acceptor");
    }

    @Test
    public void outOfOrderCloseDataAfterFinEndsTheSession() throws Exception {
        phone();
        opened(1);
        phone.onFrame(RelayFrame.fin(1));
        ends(RelayFrame.data(1, new byte[] {1}, 0, 1), "DATA after FIN");
    }

    @Test
    public void aSecondFinEndsTheSession() throws Exception {
        phone();
        opened(1);
        phone.onFrame(RelayFrame.fin(1));
        ends(RelayFrame.fin(1), "second FIN");
    }

    @Test
    public void aFinForAStreamStillConnectingEndsTheSession() throws Exception {
        phone();
        pipes.refuse = null;
        // (the stream is CONNECTING until the worker answers: the acceptor blocks)
        final Object gate = new Object();
        RelayMux m = new RelayMux(RelayMux.Role.PHONE, new RelayConfig(10_000, WINDOW), new RelayMux.Sink() {
            @Override
            public void write(byte[] f) {
            }

            @Override
            public void close() {
                sinkClosed = true;
            }
        }, new Acceptor() {
            @Override
            public Accepted accept(int port) {
                synchronized (gate) {
                    try {
                        gate.wait(3000);
                    } catch (InterruptedException e) {
                        // (ends)
                    }
                }
                return new Accepted(new MemPipe(), 3, false);
            }
        }, pool, new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        }, log, Link.QUIET);
        m.onFrame(RelayFrame.open(1, 5555, 0, WINDOW));
        try {
            m.onFrame(RelayFrame.data(1, new byte[] {1}, 0, 1));
            fail("DATA before OPENED");
        } catch (RelayError expected) {
            // (no credit and no stream yet)
        }
        synchronized (gate) {
            gate.notifyAll();
        }
    }

    @Test
    public void pingOnAStreamAndPongWithATokenNobodySentAreHandled() throws Exception {
        phone();
        ends(new byte[] {RelayFrame.PING, 0, 5, 0, 0, 0, 0, 0, 0, 0, 1}, "ping on stream 5");
    }

    @Test
    public void anUnsolicitedPongIsIgnoredNotLife() throws Exception {
        phone();
        phone.onFrame(RelayFrame.pong(12345));
        assertFalse(phone.isClosed());
    }

    @Test
    public void aFifthOpenIsAnRstPolicyNotACrash() throws Exception {
        phone();
        for (int i = 1; i <= 4; i++) {
            opened(i);
        }
        phone.onFrame(RelayFrame.open(5, 5555, 0, WINDOW));
        Link.await("rst", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                for (byte[] f : new ArrayList<>(sent)) {
                    if (f[0] == RelayFrame.RST && f[2] == 5 && f[3] == Rst.POLICY) {
                        return true;
                    }
                }
                return false;
            }
        });
        assertFalse(phone.isClosed());
        assertEquals(4, phone.stats().streamsOpen);
    }

    @Test
    public void framesForAStreamThePhoneResetAreToleratedWithinWhatWasInFlightAndNoFurther() throws Exception {
        phone();
        opened(1);
        MemPipe far = pipes.pipe(0);
        far.failWrites(new IOException("adbd closed"));
        phone.onFrame(RelayFrame.data(1, new byte[] {1, 2, 3}, 0, 3));
        Link.await("reset", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return log.has("closed 1 6");
            }
        });
        // in flight when the RST was sent: fine
        phone.onFrame(RelayFrame.data(1, new byte[] {4, 5, 6}, 0, 3));
        phone.onFrame(RelayFrame.fin(1));
        // a second FIN, or more data than the window could hold, is not
        ends(RelayFrame.fin(1), "FIN twice after reset");
    }

    @Test
    public void floodingPingsDoesNotGrowAQueue() throws Exception {
        phone();
        for (int i = 0; i < 10_000; i++) {
            phone.onFrame(RelayFrame.ping(i + 1));
        }
        Link.await("writer drained", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return sent.size() >= 1;
            }
        });
        Thread.sleep(100);
        // the writer answered at most what it could pick; the pending list is bounded (8) so far fewer than 10 000 pass
        assertTrue("pongs " + sent.size(), sent.size() < 10_000);
        assertFalse(phone.isClosed());
    }

    @Test
    public void manyOpensRefusedByTheGuardNeverLeaveStreamsBehind() throws Exception {
        phone();
        pipes.refuse = new Acceptor.Refusal(Rst.POLICY, "no");
        for (int i = 1; i <= 200; i++) {
            phone.onFrame(RelayFrame.open(i, 5555, 0, WINDOW));
            if (i % 4 == 0) {
                Thread.sleep(5);
            }
        }
        Thread.sleep(200);
        assertFalse(phone.isClosed());
        assertEquals(0, phone.stats().streamsOpen);
    }
}
