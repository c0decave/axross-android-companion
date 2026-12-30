package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.After;
import org.junit.Test;

/** Two muxes over a wire: streams, credit, backpressure, many at once, resets. */
public class RelayFlowTest {
    private static final int WINDOW = 64 * 1024;
    private Link link;

    private Link link(int window) {
        link = new Link(new RelayConfig(10_000, window));
        return link;
    }

    @After
    public void close() {
        if (link != null) {
            link.close();
        }
    }

    private static Callable<Boolean> size(final MemPipe p, final long n) {
        return new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return p.writtenCount() >= n;
            }
        };
    }

    /** The computer opens a stream; returns [local pipe, phone's pipe]. */
    private MemPipe[] open(Link l, int index) throws Exception {
        MemPipe local = new MemPipe();
        int sid = l.computer.open(5555, local);
        assertEquals(index + 1, sid);
        MemPipe far = l.pipes.pipe(index);
        Link.await("opened", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return true;
            }
        });
        return new MemPipe[] {local, far};
    }

    @Test
    public void dataGoesBothWaysAndAFinFromEachSideEndsTheStreamCleanly() throws Exception {
        Link l = link(WINDOW);
        MemPipe[] p = open(l, 0);
        byte[] up = Link.pattern(1, 50_000);
        byte[] down = Link.pattern(2, 70_000);
        p[0].feed(up);
        p[1].feed(down);
        Link.await("up", size(p[1], up.length));
        Link.await("down", size(p[0], down.length));
        assertArrayEquals(up, p[1].written());
        assertArrayEquals(down, p[0].written());
        assertEquals(5555, (int) l.pipes.ports.get(0));
        p[0].eof();
        Link.await("phone pipe output shut", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return p[1].outputShut();
            }
        });
        // (half closed: the other direction still flows)
        p[1].feed(new byte[] {1, 2, 3});
        Link.await("late data", size(p[0], down.length + 3));
        p[1].eof();
        Link.await("both closed", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return l.phoneLog.has("closed 1 0") && l.computerLog.has("closed 1 0");
            }
        });
        assertTrue(p[0].closed() && !p[0].aborted());
        assertTrue(p[1].closed() && !p[1].aborted());
        assertFalse(l.computer.isClosed());
    }

    @Test
    public void aSlowReaderNeverMakesTheWriterBufferBeyondTheWindow() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] p = open(l, 0);
        p[1].stopWrites(); // adbd takes nothing
        byte[] big = Link.pattern(3, 1_000_000);
        p[0].feed(big);
        // the computer reads its pipe only while it holds credit: one window, then it stops
        Thread.sleep(300);
        long consumed = p[0].consumed();
        assertTrue("read " + consumed, consumed <= WINDOW);
        assertTrue("read " + consumed, consumed >= WINDOW - 16384);
        assertTrue(l.phone.stats().peakRecvQueued <= WINDOW);
        // nothing is given back while the pipe takes nothing
        Thread.sleep(200);
        assertEquals(consumed, p[0].consumed());
        // adbd wakes up: all of it arrives, in order, and the bound held throughout
        p[1].allowAll();
        Link.await("all", size(p[1], big.length));
        assertArrayEquals(big, p[1].written());
        assertTrue("peak " + l.phone.stats().peakRecvQueued, l.phone.stats().peakRecvQueued <= WINDOW);
        assertTrue(l.computer.stats().peakRecvQueued <= WINDOW);
    }

    @Test
    public void aTrickleOfWritesStillMovesAllDataAndCreditIsOnlyGivenAfterTheWrite() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] p = open(l, 0);
        p[1].stopWrites();
        byte[] data = Link.pattern(4, 300_000);
        p[0].feed(data);
        for (int i = 0; i < 30; i++) {
            p[1].allow(10_000);
            Thread.sleep(5);
            assertTrue(p[0].consumed() <= p[1].writtenCount() + WINDOW);
        }
        p[1].allowAll();
        Link.await("all", size(p[1], data.length));
        assertArrayEquals(data, p[1].written());
    }

    @Test
    public void fourStreamsInParallelEachKeepTheirOwnBytesAndAFifthIsRefused() throws Exception {
        final Link l = link(WINDOW);
        final MemPipe[][] p = new MemPipe[4][];
        for (int i = 0; i < 4; i++) {
            p[i] = open(l, i);
        }
        try {
            l.computer.open(5555, new MemPipe());
            fail("a fifth stream");
        } catch (RelayError expected) {
            assertTrue(expected.getMessage().contains("too many"));
        }
        final byte[][] up = new byte[4][];
        final byte[][] down = new byte[4][];
        List<Thread> feeders = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            final int n = i;
            up[i] = Link.pattern(10 + i, 400_000 + 1000 * i);
            down[i] = Link.pattern(20 + i, 300_000 + 777 * i);
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    for (int off = 0; off < up[n].length; off += 5000) {
                        p[n][0].feed(java.util.Arrays.copyOfRange(up[n], off, Math.min(up[n].length, off + 5000)));
                    }
                    for (int off = 0; off < down[n].length; off += 3000) {
                        p[n][1].feed(java.util.Arrays.copyOfRange(down[n], off, Math.min(down[n].length, off + 3000)));
                    }
                }
            });
            t.start();
            feeders.add(t);
        }
        for (int i = 0; i < 4; i++) {
            Link.await("up " + i, size(p[i][1], up[i].length));
            Link.await("down " + i, size(p[i][0], down[i].length));
            assertArrayEquals("up " + i, up[i], p[i][1].written());
            assertArrayEquals("down " + i, down[i], p[i][0].written());
        }
        assertTrue(l.phone.stats().peakRecvQueued <= WINDOW);
        assertTrue(l.computer.stats().peakRecvQueued <= WINDOW);
        // a stream that ended frees its place, and ids are not reused
        for (int i = 0; i < 4; i++) {
            p[i][0].eof();
            p[i][1].eof();
        }
        Link.await("all closed", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return l.computerLog.has("closed 4 0") && l.computerLog.has("closed 1 0");
            }
        });
        assertEquals(5, l.computer.open(5555, new MemPipe()));
    }

    @Test
    public void aStreamAndTheBytesBehindAPingAreNotStuckBehindBulkData() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] p = open(l, 0);
        p[1].stopWrites();
        p[0].feed(Link.pattern(5, 500_000));
        Thread.sleep(150);
        // the phone's writer is idle of data but a PING must still be answered at once
        int before = l.toComputer.size();
        l.clock.addAndGet(11_000);
        l.computer.tick();
        Link.await("pong", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                for (int i = 0; i < l.toComputer.size(); i++) {
                    if (l.toComputer.get(i).type == RelayFrame.PONG) {
                        return true;
                    }
                }
                return false;
            }
        });
        assertTrue(l.toComputer.size() > before);
    }

    @Test
    public void adbdClosingMidTransferResetsThatStreamOnlyAndTheComputerSeesAnAbortNotAnEnd() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] a = open(l, 0);
        MemPipe[] b = open(l, 1);
        byte[] data = Link.pattern(6, 200_000);
        a[0].feed(data);
        b[0].feed(data);
        Link.await("some", size(a[1], 20_000));
        a[1].failWrites(new IOException("adbd went away"));
        a[0].feed(Link.pattern(7, 100_000));
        Link.await("stream 1 reset", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return l.computerLog.has("closed 1 6 peer") && l.phoneLog.has("closed 1 6");
            }
        });
        assertTrue(a[0].aborted());
        assertTrue(a[1].aborted());
        // the other stream is untouched
        Link.await("b", size(b[1], data.length));
        assertArrayEquals(data, b[1].written());
        assertFalse(b[0].aborted());
        assertFalse(l.phone.isClosed() || l.computer.isClosed());
        // the id stays dead: a frame for it later is a protocol error on a hostile peer, not here
        assertEquals(3, l.computer.open(5555, new MemPipe()));
    }

    /** Section 14, "Closing": a reset whose error the writer took reads as an end; it is still an RST. */
    @Test
    public void aResetTakenByAWriteIsAnRstNotAFin() throws Exception {
        try (Link link = new Link(RelayConfig.defaults())) {
            MemPipe local = new MemPipe();
            int sid = link.computer.open(5555, local);
            MemPipe adbd = link.pipes.pipe(0);
            Link.await("open", () -> link.computerLog.has("opened " + sid + " 5555"));
            adbd.resetInWrite();
            local.feed(new byte[100]);
            Link.await("an end of the stream", () -> local.aborted() || local.outputShut());
            assertTrue("the computer saw a clean end", local.aborted() && !local.outputShut());
            for (RelayFrame f : new java.util.ArrayList<>(link.toComputer)) {
                assertFalse("a FIN for a reset", f.type == RelayFrame.FIN);
            }
            assertTrue(link.computerLog.has("closed " + sid + " " + Rst.RESET + " peer"));
        }
    }

    @Test
    public void theAdbdSocketsBuffersAreHeldToTheWindow() throws Exception {
        try (Link link = new Link(RelayConfig.defaults())) {
            int sid = link.computer.open(5555, new MemPipe());
            MemPipe adbd = link.pipes.pipe(0);
            Link.await("open", () -> link.computerLog.has("opened " + sid + " 5555"));
            assertEquals(RelayLimits.WINDOW_DEFAULT, adbd.bufferLimit());
        }
    }

    @Test
    public void aResetFromTheComputerSideReachesAdbd() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] a = open(l, 0);
        a[0].failWrites(new IOException("host adb reset"));
        a[1].feed(new byte[] {9, 9, 9});
        Link.await("phone saw RST", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return l.phoneLog.has("closed 1 6 peer");
            }
        });
        assertTrue(a[1].aborted());
    }

    @Test
    public void aRefusedOpenComesBackAsRstWithItsReasonAndFreesTheStream() throws Exception {
        final Link l = link(WINDOW);
        l.pipes.refuse = new Acceptor.Refusal(Rst.NOT_ADB, "the reply is not adb");
        MemPipe local = new MemPipe();
        l.computer.open(8080, local);
        Link.await("rst", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                for (RelayFrame f : new ArrayList<>(l.toComputer)) {
                    if (f.type == RelayFrame.RST && f.code == Rst.NOT_ADB && "the reply is not adb".equals(f.text)) {
                        return true;
                    }
                }
                return false;
            }
        });
        Link.await("aborted", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return local.aborted();
            }
        });
        assertEquals(0, l.computer.stats().streamsOpen);
    }

    @Test
    public void aReplyThatIsNotAdbOnThePipeEndsTheStreamWithNotAdb() throws Exception {
        final Link l = link(WINDOW);
        l.pipes.verify = true;
        MemPipe[] a = open(l, 0);
        a[1].feed("HTTP/1.1 200 OK\r\nServer: x\r\n\r\n".getBytes("US-ASCII"));
        Link.await("not_adb", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return l.computerLog.has("closed 1 3 peer");
            }
        });
        assertEquals(0, a[0].writtenCount());
    }

    @Test
    public void anAdbReplyOnThePipePassesTheCheckAndFlows() throws Exception {
        final Link l = link(WINDOW);
        l.pipes.verify = true;
        MemPipe[] a = open(l, 0);
        byte[] reply = RelayBoundTest.adbdReply();
        a[1].feed(java.util.Arrays.copyOf(reply, 10)); // (arrives in pieces)
        a[1].feed(java.util.Arrays.copyOfRange(reply, 10, reply.length));
        Link.await("reply", size(a[0], reply.length));
        assertArrayEquals(reply, a[0].written());
    }

    @Test
    public void theCarrierEndingWithoutAFinResetsEveryPipeNeverACleanEnd() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] a = open(l, 0);
        MemPipe[] b = open(l, 1);
        a[0].feed(new byte[] {1});
        l.phone.onTransportEnd();
        Link.await("computer aborted", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return a[0].aborted() && b[0].aborted();
            }
        });
        assertTrue(a[1].aborted() && b[1].aborted());
        assertFalse(a[0].outputShut());
        assertTrue(l.computerLog.has("session transport_ended"));
        assertTrue(l.phoneLog.has("session transport_ended"));
    }

    @Test
    public void shutdownSendsRstShutdownForEveryStreamBeforeTheSessionEnds() throws Exception {
        final Link l = link(WINDOW);
        open(l, 0);
        open(l, 1);
        l.phone.shutdown();
        Link.await("session ended", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return l.phoneLog.has("session shutdown");
            }
        });
        int rsts = 0;
        for (RelayFrame f : new ArrayList<>(l.toComputer)) {
            if (f.type == RelayFrame.RST && f.code == Rst.SHUTDOWN) {
                rsts++;
            }
        }
        assertEquals(2, rsts);
    }

    @Test
    public void aHalfClosedStreamWithNoDataIsResetAfterTenSeconds() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] a = open(l, 0);
        a[0].eof();
        Link.await("fin", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return a[1].outputShut();
            }
        });
        l.advance(5_000);
        assertFalse(l.computerLog.has("closed 1 2"));
        l.advance(6_000);
        Link.await("timeout", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                // (either side's timer may be the first: then the other hears it from its peer)
                return l.computerLog.has("closed 1 2") || l.computerLog.has("closed 1 2 peer");
            }
        });
        Link.await("peer", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return l.phoneLog.has("closed 1 2") || l.phoneLog.has("closed 1 2 peer");
            }
        });
        assertTrue(a[1].aborted());
    }

    @Test
    public void aStreamWhoseDataWaitsForCreditTooLongIsResetWhilePongsStillCome() throws Exception {
        final Link l = link(16 * 1024);
        MemPipe[] a = open(l, 0);
        a[1].stopWrites();
        a[0].feed(Link.pattern(8, 200_000));
        Link.await("window used", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return a[0].consumed() >= 16 * 1024;
            }
        });
        Thread.sleep(100);
        // time passes in steps small enough for the PINGs to be answered
        for (int i = 0; i < 40 && !l.computerLog.has("closed 1 2"); i++) {
            l.advance(5_000);
            l.settle();
        }
        assertTrue(l.computerLog.has("closed 1 2") || l.phoneLog.has("closed 1 2"));
        assertFalse(l.computer.isClosed());
    }

    @Test
    public void aSilentPeerIsDeadAfterTwoUnansweredPings() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] a = open(l, 0);
        l.cutToComputer = true; // the phone is mute
        l.cutToPhone = true;
        l.advanceComputer(10_000); // silence: first PING
        l.advanceComputer(6_000); // pong timeout (3/5 of 10 s): first miss, second PING
        assertFalse(l.computer.isClosed());
        l.advanceComputer(6_000); // second miss
        Link.await("dead", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return l.computerLog.has("session dead_peer");
            }
        });
        assertTrue(a[0].aborted());
    }

    @Test
    public void aPeerThatHearsNothingIsDeadEvenWhileItsOwnDataKeepsArriving() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] a = open(l, 0);
        l.cutToPhone = true; // the phone never hears the computer (one way half-open)
        a[1].feed(Link.pattern(9, 20_000)); // ...but its data keeps coming
        Link.await("data", size(a[0], 20_000));
        for (int i = 0; i < 4 && !l.computerLog.has("session dead_peer"); i++) {
            a[1].feed(new byte[] {1});
            Thread.sleep(20);
            l.advanceComputer(7_000);
        }
        Link.await("dead", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return l.computerLog.has("session dead_peer");
            }
        });
        assertTrue(a[0].aborted());
    }

    @Test
    public void aPingIsSentEveryTenSecondsEvenWhenTrafficFlows() throws Exception {
        final Link l = link(WINDOW);
        MemPipe[] a = open(l, 0);
        for (int i = 0; i < 4; i++) {
            a[1].feed(new byte[] {1});
            Thread.sleep(30);
            l.advance(10_000);
            // (the next round's tick must find the last PING answered)
            l.settle();
        }
        // (the last PING may still be in the writer thread: wait for it, never sleep)
        Link.await("three pings", new Callable<Boolean>() {
            @Override
            public Boolean call() {
                int pings = 0;
                for (RelayFrame f : new ArrayList<>(l.toPhone)) {
                    if (f.type == RelayFrame.PING) {
                        pings++;
                    }
                }
                return pings >= 3;
            }
        });
        assertFalse(l.computer.isClosed());
    }

    @Test
    public void aStreamsReaderPumpsKeepNothingWhenTheSessionEnds() throws Exception {
        Link l = link(WINDOW);
        MemPipe[] a = open(l, 0);
        l.computer.onTransportEnd();
        try {
            l.computer.open(5555, new MemPipe());
            fail();
        } catch (RelayError expected) {
            assertTrue(expected.getMessage().contains("over"));
        }
        assertTrue(a[0].aborted());
    }
}
