package io.github.c0decave.axross.mirror;

import java.util.ArrayDeque;

/**
 * The packets waiting for the writer (docs/ADB-MIRROR.md, "Capture and
 * encoding"). Plain Java, the clock injectable (unit-tested on the JVM).
 *
 * <ul>
 * <li>Control-side packets (PONG, ERROR, BYE, STATS) always go, before
 * anything else ({@link #urgent}); HELLO, FORMAT and CONFIG always go, in
 * order with the frames ({@link #control}, {@link #config}).</li>
 * <li>At most {@link #MAX_FRAMES} FRAMEs or {@link #MAX_BYTES} of them wait;
 * a FRAME that does not fit is dropped, a sync frame asked for, and every
 * delta dropped until a key frame is queued (the last CONFIG again before
 * it).</li>
 * <li>A FRAME older than {@link #MAX_AGE_MS} when the writer takes it is
 * dropped the same way: a sync frame asked for, the deltas after it dropped
 * until a key frame goes (the CONFIG taken last again before it, unless it
 * went just before).</li>
 * </ul>
 */
public final class SendQueue {
    /** A clock in milliseconds. */
    public interface Clock {
        long nowMs();
    }

    public static final int MAX_FRAMES = 4;
    public static final long MAX_BYTES = 4L * 1024 * 1024;
    public static final long MAX_AGE_MS = 200;

    private static final int CONTROL = 0;
    private static final int CONFIG = 1;
    private static final int FRAME = 2;

    private static final class Entry {
        final int kind;
        final byte[] bytes;
        final boolean key;
        final long queuedAtMs;

        Entry(int kind, byte[] bytes, boolean key, long queuedAtMs) {
            this.kind = kind;
            this.bytes = bytes;
            this.key = key;
            this.queuedAtMs = queuedAtMs;
        }
    }

    private final Clock clock;
    /** Asks the encoder for a sync frame (called under this queue's lock: must be quick). */
    private final Runnable needKey;
    private final ArrayDeque<byte[]> urgent = new ArrayDeque<>();
    private final ArrayDeque<Entry> queue = new ArrayDeque<>();
    private int frames;
    private long frameBytes;
    /** Producer side: deltas are dropped until a key frame is queued. */
    private boolean dropDeltas;
    /** A CONFIG was queued since the producer side began dropping. */
    private boolean configQueued;
    /** The CONFIG queued last (put again before the key frame after a drop). */
    private byte[] lastConfig;
    /** Writer side: deltas are dropped until a key frame is taken. */
    private boolean skipDeltas;
    /** The CONFIG taken last, and whether it was the packet taken last. */
    private byte[] takenConfig;
    private boolean lastWasConfig;
    /** A key frame taken, waiting behind the CONFIG put before it. */
    private Entry held;
    private boolean finished;
    private long sent;
    private long dropped;
    private long sentBytes;

    public SendQueue(Clock clock, Runnable needKey) {
        this.clock = clock;
        this.needKey = needKey;
    }

    /** PONG, ERROR, BYE, STATS: before anything else, never dropped. */
    public synchronized void urgent(byte[] packet) {
        if (finished) {
            return;
        }
        urgent.addLast(packet);
        notifyAll();
    }

    /** HELLO, FORMAT: in order with the frames, never dropped. */
    public synchronized void control(byte[] packet) {
        if (finished) {
            return;
        }
        queue.addLast(new Entry(CONTROL, packet, false, clock.nowMs()));
        notifyAll();
    }

    /** CONFIG: in order with the frames, never dropped, remembered. */
    public synchronized void config(byte[] packet) {
        if (finished) {
            return;
        }
        lastConfig = packet;
        configQueued = true;
        queue.addLast(new Entry(CONFIG, packet, true, clock.nowMs()));
        notifyAll();
    }

    /** A new encoder: its frames count from its first key frame (its CONFIG comes before it). */
    public synchronized void reset() {
        dropDeltas = true;
        configQueued = false;
    }

    /**
     * A FRAME ({@code key}: flags bit 0).
     *
     * @return false when it was dropped
     */
    public synchronized boolean frame(byte[] packet, boolean key) {
        if (finished) {
            return false;
        }
        if (dropDeltas && !key) {
            dropped++;
            return false;
        }
        if (frames >= MAX_FRAMES || frameBytes + packet.length > MAX_BYTES) {
            dropped++;
            startDropping();
            return false;
        }
        if (dropDeltas) {
            // the key frame after a drop: its CONFIG before it
            if (!configQueued && lastConfig != null) {
                queue.addLast(new Entry(CONFIG, lastConfig, true, clock.nowMs()));
            }
            dropDeltas = false;
        }
        queue.addLast(new Entry(FRAME, packet, key, clock.nowMs()));
        frames++;
        frameBytes += packet.length;
        notifyAll();
        return true;
    }

    private void startDropping() {
        if (!dropDeltas) {
            dropDeltas = true;
            configQueued = false;
            needKey.run();
        }
    }

    /** The next packet to write, or null when none is ready (or the queue is finished and nothing urgent is left). */
    public synchronized byte[] poll() {
        if (!urgent.isEmpty()) {
            return urgent.pollFirst();
        }
        if (finished) {
            return null;
        }
        if (held != null) {
            Entry e = held;
            held = null;
            return emit(e);
        }
        while (!queue.isEmpty()) {
            Entry e = queue.pollFirst();
            if (e.kind != FRAME) {
                lastWasConfig = e.kind == CONFIG;
                if (lastWasConfig) {
                    takenConfig = e.bytes;
                }
                return e.bytes;
            }
            frames--;
            frameBytes -= e.bytes.length;
            if (clock.nowMs() - e.queuedAtMs > MAX_AGE_MS) {
                dropped++;
                if (!skipDeltas) {
                    skipDeltas = true;
                    needKey.run();
                }
                // (the producer stops queuing deltas as well)
                if (!dropDeltas) {
                    dropDeltas = true;
                    configQueued = false;
                }
                continue;
            }
            if (skipDeltas) {
                if (!e.key) {
                    dropped++;
                    continue;
                }
                skipDeltas = false;
                if (!lastWasConfig && takenConfig != null) {
                    held = e;
                    lastWasConfig = true;
                    return takenConfig;
                }
            }
            return emit(e);
        }
        return null;
    }

    private byte[] emit(Entry e) {
        sent++;
        sentBytes += e.bytes.length;
        lastWasConfig = false;
        return e.bytes;
    }

    /** The next packet; waits for one. Null once {@link #finish}ed (after the urgent ones). */
    public synchronized byte[] take() throws InterruptedException {
        while (true) {
            byte[] p = poll();
            if (p != null) {
                return p;
            }
            if (finished) {
                return null;
            }
            wait();
        }
    }

    /** No more packets but the urgent ones already queued (BYE goes before this). */
    public synchronized void finish() {
        finished = true;
        notifyAll();
    }

    public synchronized long sent() {
        return sent;
    }

    public synchronized long dropped() {
        return dropped;
    }

    /** The bytes of the FRAMEs written so far. */
    public synchronized long sentBytes() {
        return sentBytes;
    }

    /** FRAMEs waiting. */
    public synchronized int frames() {
        return frames;
    }
}
