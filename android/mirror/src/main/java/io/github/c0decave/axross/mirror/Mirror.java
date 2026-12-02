package io.github.c0decave.axross.mirror;

import android.media.MediaCodec;
import android.net.LocalSocket;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Surface;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One client's session (docs/ADB-MIRROR.md): HELLO, then the writer (the
 * {@link SendQueue}), the reader of control messages, the encoder loop and
 * the display poll (250 ms: a rotation or size change restarts the encoder
 * and the virtual display), each on a thread of its own. When the
 * connection ends, or anything fatal happens, everything stops and the
 * process exits. Nothing about the screen or the input is ever logged.
 */
final class Mirror {
    private static final long POLL_MS = 250;
    private static final long STATS_MS = 2000;
    /** At most one ERROR a second for each control type (a failing injection must not flood). */
    private static final long ERROR_EVERY_MS = 1000;

    private final Args args;
    private final LocalSocket socket;
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicBoolean keyRequest = new AtomicBoolean();
    private final AtomicBoolean restart = new AtomicBoolean();
    private final AtomicBoolean newBitRate = new AtomicBoolean();
    private final SendQueue queue = new SendQueue(SystemClock::uptimeMillis, () -> keyRequest.set(true));
    private final CountDownLatch writerDone = new CountDownLatch(1);
    private final Injector injector;
    private final long[] lastError = new long[16];
    private volatile Capture.Info display;
    private volatile int bitRate;
    private volatile int maxSize;
    private volatile Thread writer;
    private volatile Thread encoder;

    Mirror(Args args, LocalSocket socket) {
        this.args = args;
        this.socket = socket;
        this.bitRate = args.bitRate;
        this.maxSize = args.maxSize;
        this.injector = args.control ? Injector.create() : null;
    }

    /** HELLO, then the threads. */
    void start() throws IOException {
        final OutputStream out = socket.getOutputStream();
        final InputStream in = socket.getInputStream();
        int caps = Packets.CAP_CLOCK;
        if (args.video) {
            caps |= Packets.CAP_VIDEO | Packets.CAP_ADAPT;
        }
        if (injector != null) {
            caps |= Packets.CAP_TOUCH | Packets.CAP_KEYS | Packets.CAP_TEXT | Packets.CAP_SCROLL;
        }
        // (HELLO first of all, written before any thread can queue a PONG)
        out.write(Packets.hello(caps, Main.VERSION));
        out.flush();
        try {
            display = Capture.info();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("display info", e);
            out.write(Packets.bye("display"));
            out.flush();
            exit(1);
            return;
        }
        writer = thread("writer", () -> writeLoop(out));
        if (args.video) {
            encoder = thread("encoder", this::videoLoop);
        }
        thread("display", this::pollLoop);
        thread("control", () -> readLoop(in));
    }

    private static Thread thread(String name, Runnable r) {
        Thread t = new Thread(r, "axross-mirror-" + name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    // -- the writer -------------------------------------------------------------------------

    private void writeLoop(OutputStream out) {
        try {
            byte[] p;
            while ((p = queue.take()) != null) {
                out.write(p);
                out.flush();
            }
        } catch (IOException e) {
            stop(null, 0);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            writerDone.countDown();
        }
    }

    // -- the control messages ---------------------------------------------------------------

    private void readLoop(InputStream in) {
        DataInputStream data = new DataInputStream(new BufferedInputStream(in));
        try {
            while (!stopping.get()) {
                Control c;
                try {
                    c = Control.read(data);
                } catch (Control.ProtocolError e) {
                    Main.warn("protocol error", null);
                    stop("protocol", 1);
                    return;
                }
                if (c == null) {
                    // (the computer closed the connection)
                    stop(null, 0);
                    return;
                }
                handle(c);
            }
        } catch (IOException e) {
            stop(null, 0);
        } catch (RuntimeException e) {
            Main.warn("control", e);
            stop("internal", 1);
        }
    }

    private void handle(Control c) {
        switch (c.type) {
            case Control.PING:
                queue.urgent(Packets.pong(c.ping, System.nanoTime() / 1000L));
                return;
            case Control.BYE:
                stop(null, 0);
                return;
            case Control.KEYFRAME:
                if (!args.video) {
                    error(c.type, "no video");
                    return;
                }
                keyRequest.set(true);
                return;
            case Control.BITRATE:
                if (!args.video) {
                    error(c.type, "no video");
                    return;
                }
                bitRate = c.value;
                newBitRate.set(true);
                return;
            case Control.MAXSIZE:
                if (!args.video) {
                    error(c.type, "no video");
                    return;
                }
                maxSize = c.value;
                restart.set(true);
                return;
            default:
                break;
        }
        if (injector == null) {
            error(c.type, args.control ? "input unavailable" : "control off");
            return;
        }
        Capture.Info d = display;
        switch (c.type) {
            case Control.TOUCH:
                if (!injector.touch(c.action, c.pointer, Sizes.pixel(c.x, d.width), Sizes.pixel(c.y, d.height),
                        c.pressure / 65535f)) {
                    error(c.type, "refused");
                }
                return;
            case Control.KEY:
                if (!injector.key(c.action, c.keycode, c.repeat, c.metaState)) {
                    error(c.type, "refused");
                }
                return;
            case Control.TEXT: {
                int skipped = injector.text(c.text);
                if (skipped < 0) {
                    error(c.type, "refused");
                } else if (skipped > 0) {
                    // (one ERROR for the message: how many, never which)
                    sendError(c.type, skipped + " characters skipped");
                }
                return;
            }
            case Control.SCROLL:
                if (!injector.scroll(Sizes.pixel(c.x, d.width), Sizes.pixel(c.y, d.height), c.hScroll / 128f,
                        c.vScroll / 128f)) {
                    error(c.type, "refused");
                }
                return;
            default:
                // (Control.decode knows no other type)
                break;
        }
    }

    /** An ERROR, at most one a second for each control type. */
    private void error(int type, String text) {
        long now = SystemClock.uptimeMillis();
        int i = type & 15;
        if (lastError[i] != 0 && now - lastError[i] < ERROR_EVERY_MS) {
            return;
        }
        lastError[i] = now;
        sendError(type, text);
    }

    private void sendError(int type, String text) {
        queue.urgent(Packets.error(type, text));
    }

    // -- the display poll and the statistics ------------------------------------------------

    private void pollLoop() {
        long lastStats = SystemClock.uptimeMillis();
        long lastBytes = 0;
        int failures = 0;
        while (!stopping.get()) {
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                return;
            }
            try {
                Capture.Info now = Capture.info();
                failures = 0;
                if (!now.sameAs(display)) {
                    display = now;
                    restart.set(true);
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                // (a moment without display info is borne; two seconds of it are not)
                if (++failures >= 8) {
                    Main.warn("display info", e);
                    stop("display", 1);
                    return;
                }
            }
            long t = SystemClock.uptimeMillis();
            if (args.video && t - lastStats >= STATS_MS) {
                long bytes = queue.sentBytes();
                long kbps = (bytes - lastBytes) * 8 / Math.max(1, t - lastStats);
                queue.urgent(Packets.stats(queue.sent(), queue.dropped(), kbps));
                lastBytes = bytes;
                lastStats = t;
            }
        }
    }

    // -- the encoder ------------------------------------------------------------------------

    private void videoLoop() {
        try {
            while (!stopping.get()) {
                Capture.Info d = display;
                int[] size = Sizes.stream(d.width, d.height, maxSize);
                restart.set(false);
                queue.reset();
                queue.control(Packets.format(size[0], size[1], d.width, d.height, d.rotation * 90));
                // (cleared before the bit rate is read: a BITRATE that comes
                // meanwhile is applied to this encoder by drain)
                newBitRate.set(false);
                MediaCodec codec = VideoEncoder.create(size[0], size[1], bitRate, args.maxFps);
                Surface surface = null;
                Capture.Handle vd = null;
                try {
                    surface = codec.createInputSurface();
                    vd = Capture.mirror("axross-mirror", size[0], size[1], d, surface);
                    if (vd == null) {
                        stop("display", 1);
                        return;
                    }
                    codec.start();
                    drain(codec);
                } finally {
                    if (vd != null) {
                        vd.release();
                    }
                    try {
                        codec.stop();
                    } catch (RuntimeException e) {
                        // (not started, or stopped)
                    }
                    codec.release();
                    if (surface != null) {
                        surface.release();
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            Main.warn("encoder", e);
            stop("encoder", 1);
        }
    }

    /** The encoder's output into the queue, until a restart or the end. */
    private void drain(MediaCodec codec) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (!stopping.get() && !restart.get()) {
            if (newBitRate.getAndSet(false)) {
                Bundle b = new Bundle();
                b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitRate);
                codec.setParameters(b);
            }
            if (keyRequest.getAndSet(false)) {
                Bundle b = new Bundle();
                b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                codec.setParameters(b);
            }
            int index = codec.dequeueOutputBuffer(info, 100_000L);
            if (index < 0) {
                // (no output yet, or its format or buffers changed)
                continue;
            }
            try {
                ByteBuffer buf = codec.getOutputBuffer(index);
                if (buf == null || info.size <= 0 || info.size > Packets.MAX_PAYLOAD) {
                    continue;
                }
                buf.position(info.offset);
                buf.limit(info.offset + info.size);
                if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    queue.config(Packets.packet(Packets.CONFIG, Packets.FLAG_KEY, info.presentationTimeUs, buf,
                            info.size));
                } else {
                    boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    queue.frame(Packets.packet(Packets.FRAME, key ? Packets.FLAG_KEY : 0,
                            Math.max(0, info.presentationTimeUs), buf, info.size), key);
                }
            } finally {
                codec.releaseOutputBuffer(index, false);
            }
        }
    }

    // -- the end ----------------------------------------------------------------------------

    /**
     * Everything stops: BYE {@code reason} first (null: the computer ended
     * it, nothing to say), what is queued for the writer goes out (at most
     * a second), then the process exits with {@code code}.
     */
    void stop(String reason, int code) {
        if (!stopping.compareAndSet(false, true)) {
            return;
        }
        if (reason != null) {
            queue.urgent(Packets.bye(reason));
        }
        queue.finish();
        Thread self = Thread.currentThread();
        try {
            if (self != writer) {
                writerDone.await(1, TimeUnit.SECONDS);
            }
            // (the encoder releases the virtual display on its way out)
            Thread e = encoder;
            if (e != null && self != e) {
                e.join(1000);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        try {
            socket.close();
        } catch (IOException ex) {
            // (gone)
        }
        exit(code);
    }

    private static void exit(int code) {
        System.out.flush();
        System.err.flush();
        System.exit(code);
    }
}
