package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** The writer's queue: bounds, drop to the next key frame, the age limit, what always goes. */
public class SendQueueTest {
    private final long[] now = {1000};
    private final AtomicInteger keyRequests = new AtomicInteger();
    private final SendQueue q = new SendQueue(() -> now[0], keyRequests::incrementAndGet);

    private static byte[] frame(boolean key, int n) {
        return Packets.frame(key, n, new byte[] {(byte) n}, 0, 1);
    }

    private static byte[] config(int n) {
        return Packets.config(0, new byte[] {(byte) n}, 0, 1);
    }

    @Test
    public void inOrderControlFirst() {
        byte[] format = Packets.format(576, 1280, 1080, 2400, 0);
        byte[] cfg = config(1);
        byte[] k = frame(true, 1);
        byte[] d = frame(false, 2);
        q.control(format);
        q.config(cfg);
        assertTrue(q.frame(k, true));
        assertTrue(q.frame(d, false));
        byte[] pong = Packets.pong(1, 2);
        q.urgent(pong);
        assertSame(pong, q.poll());
        assertSame(format, q.poll());
        assertSame(cfg, q.poll());
        assertSame(k, q.poll());
        assertSame(d, q.poll());
        assertNull(q.poll());
        assertEquals(2, q.sent());
        assertEquals(0, q.dropped());
        assertEquals(0, keyRequests.get());
        assertEquals(k.length + d.length, q.sentBytes());
    }

    @Test
    public void aFullQueueDropsUntilAKeyFrameWithItsConfig() {
        byte[] cfg = config(1);
        q.config(cfg);
        assertTrue(q.frame(frame(true, 1), true));
        for (int i = 2; i <= SendQueue.MAX_FRAMES; i++) {
            assertTrue(q.frame(frame(false, i), false));
        }
        assertEquals(SendQueue.MAX_FRAMES, q.frames());
        // the fifth does not fit: dropped, a sync frame asked for once
        assertFalse(q.frame(frame(false, 5), false));
        assertEquals(1, keyRequests.get());
        for (int i = 0; i < SendQueue.MAX_FRAMES; i++) {
            q.poll();
        }
        q.poll();
        // room again, but deltas still go until the key frame
        assertFalse(q.frame(frame(false, 6), false));
        assertEquals(1, keyRequests.get());
        assertEquals(2, q.dropped());
        byte[] key = frame(true, 7);
        assertTrue(q.frame(key, true));
        // the CONFIG again, then the key frame
        assertSame(cfg, q.poll());
        assertSame(key, q.poll());
        assertNull(q.poll());
    }

    @Test
    public void aFrameLargerThanTheBytesLimitIsDropped() {
        byte[] huge = Packets.frame(true, 0, new byte[(int) SendQueue.MAX_BYTES], 0, (int) SendQueue.MAX_BYTES);
        assertFalse(q.frame(huge, true));
        assertEquals(1, keyRequests.get());
        assertEquals(1, q.dropped());
    }

    @Test
    public void anOldFrameIsDroppedThenDeltasUntilAKey() {
        byte[] cfg = config(1);
        q.config(cfg);
        byte[] k1 = frame(true, 1);
        q.frame(k1, true);
        assertSame(cfg, q.poll());
        assertSame(k1, q.poll());
        // queued at 1000, taken at 1201: too old
        q.frame(frame(false, 2), false);
        q.frame(frame(false, 3), false);
        now[0] = 1201;
        byte[] d4 = frame(false, 4);
        // (the producer side drops too once a frame was too old; not before)
        assertTrue(q.frame(d4, false));
        assertNull(q.poll());
        assertEquals(1, keyRequests.get());
        // d2, d3 aged; d4 young but a delta after the gap
        assertEquals(3, q.dropped());
        assertFalse(q.frame(frame(false, 5), false));
        byte[] k6 = frame(true, 6);
        assertTrue(q.frame(k6, true));
        // the producer puts the CONFIG before the key frame; it is not doubled
        assertSame(cfg, q.poll());
        assertSame(k6, q.poll());
        assertNull(q.poll());
        assertEquals(2, q.sent());
    }

    @Test
    public void theAgeLimitIsMoreThan200() {
        q.frame(frame(true, 1), true);
        now[0] += SendQueue.MAX_AGE_MS;
        assertTrue(q.poll() != null);
        q.frame(frame(true, 2), true);
        now[0] += SendQueue.MAX_AGE_MS + 1;
        assertNull(q.poll());
        assertEquals(1, q.dropped());
    }

    @Test
    public void aQueuedKeyFrameAfterAnOldOneGetsTheConfigTakenLast() {
        byte[] cfg = config(9);
        q.config(cfg);
        q.frame(frame(true, 1), true);
        q.poll();
        q.poll();
        q.frame(frame(false, 2), false);
        byte[] k3 = frame(true, 3);
        now[0] = 1150;
        q.frame(k3, true);
        now[0] = 1250;
        // d2 (1000) too old; k3 (1150) young: the CONFIG goes again before it
        assertArrayEquals(cfg, q.poll());
        assertSame(k3, q.poll());
        assertNull(q.poll());
    }

    @Test
    public void aNewEncoderStartsAtItsKeyFrame() {
        q.config(config(1));
        q.frame(frame(true, 1), true);
        q.reset();
        byte[] format = Packets.format(1280, 576, 2400, 1080, 90);
        q.control(format);
        assertFalse(q.frame(frame(false, 2), false));
        byte[] cfg2 = config(2);
        q.config(cfg2);
        byte[] k = frame(true, 3);
        assertTrue(q.frame(k, true));
        q.poll();
        q.poll();
        assertSame(format, q.poll());
        assertSame(cfg2, q.poll());
        assertSame(k, q.poll());
        assertNull(q.poll());
        assertEquals(0, keyRequests.get());
    }

    @Test
    public void finishLeavesOnlyTheUrgent() throws Exception {
        q.frame(frame(true, 1), true);
        byte[] bye = Packets.bye("client");
        q.urgent(bye);
        q.finish();
        q.urgent(Packets.pong(1, 1));
        assertSame(bye, q.take());
        assertNull(q.take());
        assertFalse(q.frame(frame(true, 2), true));
    }

    @Test
    public void takeWaitsForAPacket() throws Exception {
        final byte[] p = Packets.pong(3, 4);
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                return;
            }
            q.urgent(p);
        });
        t.start();
        assertSame(p, q.take());
        t.join();
    }
}
