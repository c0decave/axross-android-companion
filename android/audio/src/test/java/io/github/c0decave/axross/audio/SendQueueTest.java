package io.github.c0decave.axross.audio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

/** The writer's queue: control first and never dropped, the oldest sound dropped when full. */
public class SendQueueTest {
    private static byte[] pcm(int marker) {
        return new byte[] {(byte) marker, 0, 0, 0};
    }

    @Test
    public void controlGoesFirst() throws Exception {
        SendQueue q = new SendQueue(4);
        q.offerPcm(pcm(1), 4, 10);
        q.offerControl(Wire.pong(1, 2));
        assertEquals(Wire.PONG, q.take()[0]);
        byte[] p = q.take();
        assertEquals(Wire.PCM, p[0]);
        assertEquals(0, p[1]);
        assertEquals(1, p[Wire.HEADER]);
        assertTrue(q.drained());
        assertEquals(1, q.sent());
    }

    @Test
    public void theOldestSoundIsDroppedAndTheNextSentSaysSo() throws Exception {
        SendQueue q = new SendQueue(3);
        for (int i = 1; i <= 5; i++) {
            q.offerPcm(pcm(i), 4, i);
        }
        assertEquals(2, q.dropped());
        assertEquals(3, q.waitingPcm());
        byte[] first = q.take();
        assertEquals(3, first[Wire.HEADER]);
        assertEquals(Wire.FLAG_GAP, first[1]);
        assertEquals(0, q.take()[1]);
        assertEquals(5, q.take()[Wire.HEADER]);
        // the copy: the capture's buffer is reused
        byte[] buf = pcm(9);
        q.offerPcm(buf, 4, 0);
        buf[0] = 0;
        assertEquals(9, q.take()[Wire.HEADER]);
    }

    @Test
    public void thePtsGoesInTheHeader() throws Exception {
        SendQueue q = new SendQueue(2);
        q.offerPcm(WireTest.hex("0100ff7f"), 4, 0x0102030405L);
        assertArrayEquals(WireTest.hex("03 00 00000004 0000000102030405 0100ff7f"), q.take());
    }

    @Test
    public void closingEndsAWaitingTake() throws Exception {
        SendQueue q = new SendQueue(2);
        AtomicReference<byte[]> got = new AtomicReference<>(new byte[1]);
        Thread t = new Thread(() -> {
            try {
                got.set(q.take());
            } catch (InterruptedException e) {
                // (not expected)
            }
        });
        t.start();
        Thread.sleep(50);
        q.close();
        t.join(2_000);
        assertFalse(t.isAlive());
        assertNull(got.get());
        assertFalse(q.offerControl(Wire.bye("x")));
        assertFalse(q.offerPcm(pcm(1), 4, 0));
    }
}
