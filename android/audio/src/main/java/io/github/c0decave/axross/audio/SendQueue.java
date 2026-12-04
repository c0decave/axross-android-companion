package io.github.c0decave.axross.audio;

import java.util.ArrayDeque;

/**
 * What the writer sends, in order: control packets (HELLO, FORMAT, PONG,
 * STATS, BYE) always and ahead of the sound; PCM packets at most
 * {@code maxPcm} waiting. A computer that reads too slowly loses the
 * oldest sound, never gets it late: a PCM packet that does not fit pushes
 * the oldest one out, and the next one sent carries the GAP flag. Plain
 * Java (unit-tested on the JVM).
 */
public final class SendQueue {
    private static final class Pcm {
        final long pts;
        final byte[] data;

        Pcm(long pts, byte[] data) {
            this.pts = pts;
            this.data = data;
        }
    }

    private final int maxPcm;
    private final ArrayDeque<byte[]> control = new ArrayDeque<>();
    private final ArrayDeque<Pcm> pcm = new ArrayDeque<>();
    private boolean gap;
    private boolean closed;
    private int sent;
    private int dropped;

    public SendQueue(int maxPcm) {
        this.maxPcm = Math.max(1, maxPcm);
    }

    /** A control packet (never dropped; false once closed). */
    public synchronized boolean offerControl(byte[] packet) {
        if (closed) {
            return false;
        }
        control.addLast(packet);
        notifyAll();
        return true;
    }

    /**
     * Whether nothing waits to be sent (the BYE at the end is waited for
     * this way).
     */
    public synchronized boolean drained() {
        return control.isEmpty() && pcm.isEmpty();
    }

    /** {@code len} bytes of PCM from {@code buf} (copied), captured at {@code pts} (us). */
    public synchronized boolean offerPcm(byte[] buf, int len, long pts) {
        if (closed) {
            return false;
        }
        byte[] copy = new byte[len];
        System.arraycopy(buf, 0, copy, 0, len);
        while (pcm.size() >= maxPcm) {
            pcm.removeFirst();
            dropped++;
            gap = true;
        }
        pcm.addLast(new Pcm(pts, copy));
        notifyAll();
        return true;
    }

    /**
     * The next packet's bytes, waiting for one; null once closed (what was
     * left is not sent).
     */
    public synchronized byte[] take() throws InterruptedException {
        while (!closed && control.isEmpty() && pcm.isEmpty()) {
            wait();
        }
        if (closed) {
            return null;
        }
        if (!control.isEmpty()) {
            return control.removeFirst();
        }
        Pcm p = pcm.removeFirst();
        int flags = gap ? Wire.FLAG_GAP : 0;
        gap = false;
        sent++;
        return Wire.packet(Wire.PCM, flags, p.pts, p.data, 0, p.data.length);
    }

    public synchronized void close() {
        closed = true;
        notifyAll();
    }

    public synchronized int sent() {
        return sent;
    }

    public synchronized int dropped() {
        return dropped;
    }

    public synchronized int waitingPcm() {
        return pcm.size();
    }
}
