package io.github.c0decave.axross.audio;

import android.net.LocalSocket;
import android.os.SystemClock;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One client's session (docs/ADB-AUDIO.md): HELLO; the capture started
 * (FORMAT, or BYE "capture" when Android refuses); then PCM packets as
 * they are captured, STATS every 2 s, PONG for PING. It ends - and the
 * helper exits - when the client's connection ends, at its BYE, or at a
 * failure (BYE with the reason first). Three threads: the capture, the
 * writer, the control reader; the main thread runs the main looper.
 */
final class Session {
    /** PCM packets waiting at most (about 250 ms): older sound is dropped. */
    static final int MAX_PCM_WAITING = 12;
    /** How long a last BYE is given to go out. */
    private static final long BYE_WAIT_MS = 300;
    private static final long STATS_EVERY_MS = 2_000;

    private final Args args;
    private final LocalSocket client;
    private final int sdk;
    private final SendQueue queue = new SendQueue(MAX_PCM_WAITING);
    private final AtomicBoolean ending = new AtomicBoolean();
    private volatile Thread captureThread;

    Session(Args args, LocalSocket client, int sdk) {
        this.args = args;
        this.client = client;
        this.sdk = sdk;
    }

    /** The capabilities HELLO names on this Android. */
    static int caps(int sdk) {
        int caps = Wire.CAP_CLOCK;
        if (sdk >= 30) {
            caps |= Wire.CAP_SUBMIX;
        }
        if (sdk >= 33) {
            caps |= Wire.CAP_PLAYBACK;
        }
        return caps;
    }

    void start() throws IOException {
        final OutputStream out = client.getOutputStream();
        final DataInputStream in = new DataInputStream(new BufferedInputStream(client.getInputStream()));
        queue.offerControl(Wire.hello(caps(sdk), Main.VERSION));
        Thread writer = new Thread(() -> {
            try {
                while (true) {
                    byte[] p = queue.take();
                    if (p == null) {
                        break;
                    }
                    out.write(p);
                    out.flush();
                }
            } catch (IOException | InterruptedException e) {
                end(null);
            }
        }, "axross-audio-writer");
        Thread control = new Thread(() -> {
            try {
                while (true) {
                    Wire.Control c = Wire.readControl(in);
                    if (c == null || c.type == Wire.CTL_BYE) {
                        end(null);
                        return;
                    }
                    if (c.type == Wire.CTL_PING) {
                        queue.offerControl(Wire.pong(c.value, SystemClock.elapsedRealtimeNanos() / 1000));
                    }
                }
            } catch (Wire.ProtocolError e) {
                end("protocol");
            } catch (IOException e) {
                end(null);
            }
        }, "axross-audio-control");
        Thread capture = new Thread(this::captureLoop, "axross-audio-capture");
        captureThread = capture;
        writer.start();
        control.start();
        capture.start();
    }

    private void captureLoop() {
        Capture c = new Capture(args, sdk);
        try {
            c.start();
        } catch (Exception | LinkageError e) {
            // (what failed, never more: an exception's message may carry data)
            Main.warn("capture", e);
            c.stop();
            end("capture");
            return;
        }
        int source = Args.SUBMIX.equals(args.source) ? Wire.SOURCE_SUBMIX : Wire.SOURCE_PLAYBACK;
        queue.offerControl(Wire.format(Capture.RATE, Capture.CHANNELS, source, args.keep));
        byte[] buf = new byte[Capture.BLOCK_BYTES];
        long statsAt = SystemClock.elapsedRealtime();
        try {
            while (!ending.get()) {
                int n = c.read(buf);
                if (n < 0) {
                    Main.warn("read " + n, null);
                    end("read");
                    break;
                }
                // (whole frames only)
                n -= n % (Capture.CHANNELS * 2);
                if (n > 0) {
                    queue.offerPcm(buf, n, SystemClock.elapsedRealtimeNanos() / 1000);
                }
                long now = SystemClock.elapsedRealtime();
                if (now - statsAt >= STATS_EVERY_MS) {
                    statsAt = now;
                    queue.offerControl(Wire.stats(queue.sent(), queue.dropped()));
                }
            }
        } catch (RuntimeException e) {
            Main.warn("read", e);
            end("read");
        } finally {
            c.stop();
        }
    }

    /**
     * The session ends (once): a BYE with the reason when there is one,
     * then the capture stops and the helper exits.
     */
    void end(String reason) {
        if (!ending.compareAndSet(false, true)) {
            return;
        }
        if (reason != null) {
            queue.offerControl(Wire.bye(reason));
        }
        Thread finisher = new Thread(() -> {
            long until = SystemClock.elapsedRealtime() + BYE_WAIT_MS;
            while (reason != null && !queue.drained() && SystemClock.elapsedRealtime() < until) {
                SystemClock.sleep(10);
            }
            queue.close();
            Thread t = captureThread;
            if (t != null && t != Thread.currentThread()) {
                try {
                    // (a read ends within one block; the capture thread stops it)
                    t.join(1_000);
                } catch (InterruptedException e) {
                    // (exiting anyway)
                }
            }
            try {
                client.close();
            } catch (IOException e) {
                // (closed)
            }
            Main.exitNow(reason == null ? 0 : 1);
        }, "axross-audio-end");
        finisher.start();
    }
}
