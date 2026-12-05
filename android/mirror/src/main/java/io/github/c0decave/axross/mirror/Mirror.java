package io.github.c0decave.axross.mirror;

import android.hardware.camera2.CameraAccessException;
import android.media.MediaCodec;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Surface;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One client's session (docs/ADB-MIRROR.md): HELLO, then the writer (the
 * {@link SendQueue}), the reader of control messages, the encoder loop and
 * the display poll (250 ms: a rotation or size change restarts the encoder
 * and the virtual display), each on a thread of its own. The picture's
 * source is the main display, a camera ({@link CameraSource}) or a display
 * of the session's own with one app on it ({@link AppDisplay}); HID
 * devices go through {@link Uhid}. When the connection ends, or anything
 * fatal happens, everything stops - the camera closed, the app's display
 * and the HID devices removed - and the process exits. Nothing about the
 * screen, the camera's picture or the input is ever logged.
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
    /** The HID devices (null: /dev/uhid not available, or control=0). */
    private final Uhid uhid;
    /** The input port of the HID devices (Android 15+, an app's display), or null. */
    private final String hidPort;
    private final long[] lastError = new long[16];
    /** DEADLINE: late input is not done (read on the control thread). */
    private final Deadline deadline = new Deadline();
    /** The picture's display as the input maps it (null until the source made it). */
    private volatile Capture.Info display;
    // source=camera
    private volatile CameraSource camera;
    private volatile List<Cameras.Info> cameras = Collections.emptyList();
    private volatile String wantCamera;
    private volatile int wantWidth;
    private volatile int wantHeight;
    // source=app
    private volatile AppDisplay appDisplay;
    private volatile int bitRate;
    private volatile int maxSize;
    private volatile Thread writer;
    private volatile Thread encoder;

    Mirror(Args args, LocalSocket socket) {
        this.args = args;
        this.socket = socket;
        this.bitRate = args.bitRate;
        this.maxSize = args.maxSize;
        // (a camera takes no input; an app's display takes it on that display)
        this.injector = args.control && args.source != Args.SOURCE_CAMERA
                ? Injector.create(args.source == Args.SOURCE_APP) : null;
        this.hidPort = args.source == Args.SOURCE_APP && Build.VERSION.SDK_INT >= 35
                ? "axross-mirror:" + android.os.Process.myPid() : null;
        this.uhid = args.control && Uhid.available() ? new Uhid(hidPort) : null;
        this.wantCamera = args.cameraId;
        if (args.cameraSize != null) {
            this.wantWidth = args.cameraSize[0];
            this.wantHeight = args.cameraSize[1];
        }
    }

    /** HELLO, then the threads. */
    void start() throws IOException {
        final OutputStream out = socket.getOutputStream();
        final InputStream in = socket.getInputStream();
        // (DEADLINE always: a computer that sends none sees no change)
        int caps = Packets.CAP_CLOCK | Packets.CAP_DEADLINE;
        if (args.video) {
            caps |= Packets.CAP_VIDEO;
            // (MAXSIZE: the main display's stream only; a camera's and an
            // app's display's size is what the session was made with)
            caps |= args.source == Args.SOURCE_DISPLAY ? Packets.CAP_ADAPT : 0;
        }
        if (args.source == Args.SOURCE_CAMERA) {
            caps |= Packets.CAP_CAMERA;
        } else if (args.source == Args.SOURCE_APP) {
            caps |= Packets.CAP_DISPLAY;
        }
        if (injector != null) {
            caps |= Packets.CAP_TOUCH | Packets.CAP_KEYS | Packets.CAP_TEXT | Packets.CAP_SCROLL;
        }
        if (uhid != null) {
            caps |= Packets.CAP_UHID;
        }
        // (HELLO first of all, written before any thread can queue a PONG)
        out.write(Packets.hello(caps, Main.VERSION));
        out.flush();
        if (args.source == Args.SOURCE_CAMERA) {
            try {
                CameraSource c = CameraSource.create();
                camera = c;
                cameras = c.list();
            } catch (ReflectiveOperationException | CameraAccessException | RuntimeException | LinkageError e) {
                Main.warn("camera list", e);
                cameras = Collections.emptyList();
            }
            if (cameras.isEmpty()) {
                out.write(Packets.bye("camera"));
                out.flush();
                releaseSources();
                exit(1);
                return;
            }
            // (before the first FORMAT: the computer offers the others)
            out.write(Packets.cameras(cameras));
            out.flush();
        } else {
            try {
                // (an app's display: the main one's size and density are its default)
                display = args.source == Args.SOURCE_DISPLAY ? Capture.info() : null;
                if (args.source == Args.SOURCE_DISPLAY) {
                    out.write(Packets.source(Args.SOURCE_DISPLAY, 0, ""));
                    out.flush();
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                Main.warn("display info", e);
                out.write(Packets.bye("display"));
                out.flush();
                exit(1);
                return;
            }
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
        if (c.type == Control.DEADLINE) {
            deadline.set(c.deadline);
            return;
        }
        // (late input - past the last DEADLINE - is dropped, or a HID
        // report made neutral; releases and the other controls go on)
        int when = deadline.decide(c, System.nanoTime() / 1000L);
        if (when == Deadline.DROP) {
            return;
        }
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
                if (args.source != Args.SOURCE_DISPLAY) {
                    error(c.type, "fixed size");
                    return;
                }
                maxSize = c.value;
                restart.set(true);
                return;
            case Control.CAMERA:
                if (args.source != Args.SOURCE_CAMERA) {
                    error(c.type, "no camera");
                    return;
                }
                if (Cameras.camera(cameras, c.cameraId, -1) == null) {
                    error(c.type, "no such camera");
                    return;
                }
                wantCamera = c.cameraId;
                wantWidth = c.width;
                wantHeight = c.height;
                restart.set(true);
                return;
            case Control.HID_OPEN:
            case Control.HID_INPUT:
            case Control.HID_CLOSE:
                hid(c, when == Deadline.NEUTRAL);
                return;
            default:
                break;
        }
        Capture.Info d = display;
        if (injector == null || d == null) {
            error(c.type, !args.control ? "control off" : injector == null ? "input unavailable" : "no display yet");
            return;
        }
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

    /**
     * HID_OPEN, HID_INPUT, HID_CLOSE: through /dev/uhid; HID packets say what
     * opened and closed. {@code neutral}: a late HID_INPUT - the device's
     * neutral report goes instead of it.
     */
    private void hid(Control c, boolean neutral) {
        Uhid u = uhid;
        if (u == null) {
            error(c.type, args.control ? "uhid unavailable" : "control off");
            return;
        }
        switch (c.type) {
            case Control.HID_OPEN: {
                String why = u.open(c.hidId, c.hidKind);
                if (why == null) {
                    queue.urgent(Packets.hid(c.hidId, Packets.HID_OPENED));
                } else {
                    sendError(c.type, why);
                }
                return;
            }
            case Control.HID_INPUT: {
                String why = neutral ? u.neutral(c.hidId) : u.input(c.hidId, c.report);
                if (why != null) {
                    error(c.type, why);
                    if (!u.has(c.hidId)) {
                        queue.urgent(Packets.hid(c.hidId, Packets.HID_CLOSED));
                    }
                }
                return;
            }
            default:
                if (u.close(c.hidId)) {
                    queue.urgent(Packets.hid(c.hidId, Packets.HID_CLOSED));
                }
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
            CameraSource cam = camera;
            if (cam != null && cam.lost() != null) {
                // (another app took the camera, the phone's camera switch went off)
                stop(cam.lost(), 1);
                return;
            }
            if (args.source == Args.SOURCE_DISPLAY) {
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
            if (args.source == Args.SOURCE_CAMERA) {
                cameraLoop();
            } else if (args.source == Args.SOURCE_APP) {
                appLoop();
            } else {
                displayLoop();
            }
        } catch (IOException | RuntimeException e) {
            Main.warn("encoder", e);
            stop("encoder", 1);
        }
    }

    /** The main display, mirrored. */
    private void displayLoop() throws IOException {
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
    }

    /** A camera (another one or another size: CAMERA restarts this loop's round). */
    private void cameraLoop() throws IOException {
        CameraSource cam = camera;
        while (!stopping.get()) {
            String id = wantCamera;
            Cameras.Info info = Cameras.camera(cameras, id, id == null ? args.cameraFacing : -1);
            if (info == null) {
                stop("no such camera", 1);
                return;
            }
            Cameras.Choice ch = Cameras.choose(info, wantWidth, wantHeight, maxSize);
            if (ch == null) {
                stop("camera size", 1);
                return;
            }
            restart.set(false);
            queue.reset();
            display = new Capture.Info(ch.width, ch.height, 0, 0);
            queue.control(Packets.source(Args.SOURCE_CAMERA, 0, info.id));
            queue.control(Packets.format(ch.width, ch.height, ch.width, ch.height, 0));
            newBitRate.set(false);
            MediaCodec codec = VideoEncoder.create(ch.width, ch.height, bitRate, args.maxFps);
            Surface surface = null;
            try {
                surface = codec.createInputSurface();
                try {
                    cam.start(info.id, surface, args.maxFps);
                } catch (CameraAccessException | RuntimeException e) {
                    Main.warn("camera", e);
                    String lost = cam.lost();
                    stop(lost != null ? lost : "camera", 1);
                    return;
                }
                codec.start();
                drain(codec);
            } finally {
                cam.stopSession();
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
    }

    /** A display of the session's own, made once, with the app started on it. */
    private void appLoop() throws IOException {
        Capture.Info main;
        try {
            main = Capture.info();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("display info", e);
            stop("display", 1);
            return;
        }
        int[] want = args.displaySize != null ? args.displaySize : new int[] {main.width, main.height};
        int[] size = Sizes.stream(want[0], want[1], maxSize);
        int wantLonger = Math.max(want[0], want[1]);
        int dpi = DisplayFlags.dpi(args.displayDpi, AppDisplay.mainDpi(), Math.max(main.width, main.height),
                wantLonger);
        dpi = DisplayFlags.scaled(dpi, wantLonger, Math.max(size[0], size[1]));
        while (!stopping.get()) {
            restart.set(false);
            queue.reset();
            newBitRate.set(false);
            MediaCodec codec = VideoEncoder.create(size[0], size[1], bitRate, args.maxFps);
            Surface surface = null;
            try {
                surface = codec.createInputSurface();
                AppDisplay app = appDisplay;
                if (app == null) {
                    try {
                        app = AppDisplay.create(size[0], size[1], dpi, surface);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                        Main.warn("app display", e);
                        stop("display", 1);
                        return;
                    }
                    appDisplay = app;
                    display = new Capture.Info(size[0], size[1], 0, 0);
                    if (injector != null) {
                        injector.setDisplay(app.id);
                    }
                    if (hidPort != null) {
                        associate(app);
                    }
                    final AppDisplay started = app;
                    // (am start may take seconds: not on the encoder's thread)
                    thread("launch", () -> {
                        String why = started.launch(args.startApp);
                        if (why != null) {
                            stop("app", 1);
                        }
                    });
                } else {
                    app.setSurface(surface);
                }
                queue.control(Packets.source(Args.SOURCE_APP, app.id, args.startApp));
                queue.control(Packets.format(size[0], size[1], size[0], size[1], 0));
                codec.start();
                drain(codec);
            } finally {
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
    }

    /**
     * Android 15+: the HID devices' input port tied to the app's display
     * (InputManager.addUniqueIdAssociationByPort, hidden), so what they do
     * goes there. Best effort.
     */
    private void associate(AppDisplay app) {
        String unique = app.uniqueId();
        if (unique == null) {
            return;
        }
        try {
            Object im = FakeContext.get().getSystemService(android.content.Context.INPUT_SERVICE);
            im.getClass().getMethod("addUniqueIdAssociationByPort", String.class, String.class)
                    .invoke(im, hidPort, unique);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("hid display", e);
        }
    }

    private void dissociate() {
        if (hidPort == null || appDisplay == null) {
            return;
        }
        try {
            Object im = FakeContext.get().getSystemService(android.content.Context.INPUT_SERVICE);
            im.getClass().getMethod("removeUniqueIdAssociationByPort", String.class).invoke(im, hidPort);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // (gone with the display)
        }
    }

    /** The camera closed, the app's display and the HID devices removed (idempotent). */
    private void releaseSources() {
        Uhid u = uhid;
        if (u != null) {
            u.closeAll();
        }
        dissociate();
        AppDisplay a = appDisplay;
        appDisplay = null;
        if (a != null) {
            a.release();
        }
        CameraSource c = camera;
        camera = null;
        if (c != null) {
            c.release();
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
        // (the camera, the app's display, the HID devices: gone before the
        // process ends - and with it anyway)
        releaseSources();
        long late = deadline.late();
        if (late > 0) {
            // (a count only: never what the input was)
            Main.warn("late input not done: " + late + " messages", null);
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
