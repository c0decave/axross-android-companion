package io.github.c0decave.axross.companion;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;
import io.github.c0decave.axross.companion.protocol.Frame;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Remote;
import io.github.c0decave.axross.companion.protocol.Session;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * One screen stream: a virtual display of the projection drawn into an
 * H.264 encoder (MediaCodec, its input surface) or an ImageReader whose
 * pictures become JPEGs; every picture a MEDIA frame to the session that
 * started it. Runs on a thread of its own. When the session's queue is full
 * a frame is dropped and the stream waits for the next key frame (and asks
 * the encoder for one), so a slow client sees a lower frame rate, never a
 * growing delay. A rotation resizes the virtual display (Android 14 allows
 * one per consent: it is never made twice) and restarts the encoder.
 */
final class ScreenStreamer {
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final long STATS_MS = 2000;

    final Session session;
    private final Context context;
    private final MediaProjection projection;
    private final Remote.ScreenStart params;
    private final long id;
    private final Runnable onFailure;
    private final DisplayManager displays;

    private HandlerThread thread;
    private Handler handler;
    private VirtualDisplay virtualDisplay;
    /** The encoder giving the stream's pictures (its buffers only are taken). */
    private volatile MediaCodec codec;
    private ImageReader reader;
    private Surface surface;
    private DisplayManager.DisplayListener listener;
    private volatile boolean stopped;
    /** Deltas are dropped until a key frame (after a drop, at the start). */
    private volatile boolean needKey = true;
    private volatile byte[] config;
    private volatile boolean configSent;
    /** The key frame asked for again while one is waited for (F2). */
    private final KeyRequests keyRequests = new KeyRequests();
    /** The encoder took only the basic settings (the latency ones failed). */
    private volatile boolean basicsOnly;
    private int width;
    private int height;
    private int rotation;
    private int densityDpi;
    private long lastJpegMs;
    private long sent;
    private long dropped;
    private long bytes;

    ScreenStreamer(Context context, MediaProjection projection, Session session, Remote.ScreenStart params,
            long id, Runnable onFailure) {
        this.context = context;
        this.projection = projection;
        this.session = session;
        this.params = params;
        this.id = id;
        this.onFailure = onFailure;
        this.displays = context.getSystemService(DisplayManager.class);
    }

    /** The display's size now (in its current rotation), its rotation and dpi. */
    private int[] display() {
        Display d = displays.getDisplay(Display.DEFAULT_DISPLAY);
        Point size = new Point();
        d.getRealSize(size);
        DisplayMetrics m = new DisplayMetrics();
        d.getRealMetrics(m);
        return new int[] {size.x, size.y, d.getRotation(), m.densityDpi};
    }

    void start() throws IOException {
        thread = new HandlerThread("axross-screen-" + id);
        thread.start();
        handler = new Handler(thread.getLooper());
        int[] d = display();
        int[] size = Remote.streamSize(d[0], d[1], params.maxSize);
        width = size[0];
        height = size[1];
        rotation = d[2];
        densityDpi = d[3];
        surface = newSurface();
        sendFormat();
        virtualDisplay = projection.createVirtualDisplay("axross-screen", width, height, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler);
        listener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int displayId) {
            }

            @Override
            public void onDisplayRemoved(int displayId) {
            }

            @Override
            public void onDisplayChanged(int displayId) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    rotated();
                }
            }
        };
        displays.registerDisplayListener(listener, handler);
        handler.postDelayed(this::stats, STATS_MS);
    }

    /** The encoder's input surface, or the ImageReader's, at the current size. */
    private Surface newSurface() throws IOException {
        if (Remote.CODEC_JPEG.equals(params.codec)) {
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(this::onImage, handler);
            return reader.getSurface();
        }
        // (the stream's state for a new encoder, before it can give anything
        // out: its config is never wiped after it came)
        needKey = true;
        configSent = false;
        config = null;
        int sdk = android.os.Build.VERSION.SDK_INT;
        try {
            CodecEncoder e = (CodecEncoder) EncoderBringUp.start(CodecEncoder::new,
                    EncoderSettings.keys(sdk, params.bitRate, params.maxFps, true),
                    EncoderSettings.keys(sdk, params.bitRate, params.maxFps, false),
                    err -> {
                        basicsOnly = true;
                        L.w("low-latency encoder settings refused", err);
                    });
            return e.surface;
        } catch (IOException | RuntimeException e) {
            throw new EncoderStartException(e);
        }
    }

    /** The encoder could not be brought up (with or without the latency settings). */
    static final class EncoderStartException extends IOException {
        EncoderStartException(Throwable cause) {
            super("the encoder could not start", cause);
        }
    }

    /** A MediaCodec encoder of this stream, as EncoderBringUp brings it up. */
    private final class CodecEncoder implements EncoderBringUp.Encoder {
        private final MediaCodec c;
        Surface surface;

        CodecEncoder() throws IOException {
            c = MediaCodec.createEncoderByType(MIME);
            c.setCallback(new MediaCodec.Callback() {
                @Override
                public void onInputBufferAvailable(MediaCodec m, int index) {
                    // (input comes through the surface)
                }

                @Override
                public void onOutputBufferAvailable(MediaCodec m, int index, MediaCodec.BufferInfo info) {
                    onOutput(m, index, info);
                }

                @Override
                public void onError(MediaCodec m, MediaCodec.CodecException e) {
                    L.w("screen encoder error", e);
                    if (m == codec) {
                        fail();
                    }
                }

                @Override
                public void onOutputFormatChanged(MediaCodec m, MediaFormat format) {
                    // (what the encoder took: its latency, when it says it)
                    String latency = format.containsKey(MediaFormat.KEY_LATENCY)
                            ? String.valueOf(format.getInteger(MediaFormat.KEY_LATENCY)) : "not said";
                    L.i("screen encoder " + m.getName() + ": latency " + latency
                            + (basicsOnly ? " (the latency settings were refused)" : ""));
                }
            }, handler);
        }

        @Override
        public void configure(java.util.Map<String, Number> keys) {
            c.configure(EncoderSettings.format(MIME, width, height, keys), null, null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE);
        }

        @Override
        public void createInputSurface() {
            surface = c.createInputSurface();
        }

        @Override
        public void start() {
            // (the stream's encoder before it starts: onOutput takes only
            // its buffers)
            codec = c;
            c.start();
        }

        @Override
        public void release() {
            if (codec == c) {
                codec = null;
            }
            try {
                c.stop();
            } catch (RuntimeException e) {
                // (not started, or stopped)
            }
            c.release();
            if (surface != null) {
                surface.release();
                surface = null;
            }
        }
    }

    private void releaseSurface() {
        if (codec != null) {
            try {
                codec.stop();
            } catch (RuntimeException e) {
                // (already stopped)
            }
            codec.release();
            codec = null;
        }
        if (reader != null) {
            reader.close();
            reader = null;
        }
        if (surface != null) {
            surface.release();
            surface = null;
        }
    }

    private void sendFormat() {
        session.event("screen.format", Json.obj("stream", id, "codec", params.codec,
                "width", (long) width, "height", (long) height, "rotation", (long) (rotation * 90)));
    }

    /** The display turned (or changed its size): the stream follows. */
    private void rotated() {
        if (stopped) {
            return;
        }
        int[] d = display();
        int[] size = Remote.streamSize(d[0], d[1], params.maxSize);
        if (size[0] == width && size[1] == height && d[2] == rotation) {
            return;
        }
        width = size[0];
        height = size[1];
        rotation = d[2];
        Surface old = surface;
        MediaCodec oldCodec = codec;
        ImageReader oldReader = reader;
        codec = null;
        reader = null;
        surface = null;
        try {
            surface = newSurface();
        } catch (IOException | RuntimeException e) {
            L.w("the stream could not follow the rotation", e);
            // (the old encoder is released too: no field holds it any more)
            release(oldCodec, oldReader, old);
            fail();
            return;
        }
        sendFormat();
        virtualDisplay.resize(width, height, densityDpi);
        virtualDisplay.setSurface(surface);
        release(oldCodec, oldReader, old);
    }

    private static void release(MediaCodec c, ImageReader r, Surface s) {
        if (c != null) {
            try {
                c.stop();
            } catch (RuntimeException e) {
                // (already stopped)
            }
            c.release();
        }
        if (r != null) {
            r.close();
        }
        if (s != null) {
            s.release();
        }
    }

    private void onOutput(MediaCodec c, int index, MediaCodec.BufferInfo info) {
        try {
            if (stopped || c != codec || info.size <= 0) {
                return;
            }
            ByteBuffer buf = c.getOutputBuffer(index);
            if (buf == null) {
                return;
            }
            byte[] data = new byte[info.size];
            buf.position(info.offset);
            buf.get(data, 0, info.size);
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                // (kept: it goes again before the key frame after a drop)
                config = data;
                configSent = false;
                return;
            }
            boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
            if (needKey && !key) {
                dropped++;
                // (asked again while it is waited for: a request can be lost)
                if (keyRequests.due(SystemClock.elapsedRealtime())) {
                    requestKeyFrame();
                }
                return;
            }
            if (key && config != null && !configSent) {
                if (!send(Remote.TYPE_CONFIG, Remote.FLAG_KEY, info.presentationTimeUs, config)) {
                    requestKeyFrame();
                    return;
                }
                configSent = true;
            }
            if (send(Remote.TYPE_H264, key ? Remote.FLAG_KEY : 0, info.presentationTimeUs, data)) {
                if (key) {
                    needKey = false;
                }
            } else {
                // dropped: the next picture that goes is a key frame, its
                // config before it
                needKey = true;
                configSent = false;
                requestKeyFrame();
            }
        } finally {
            try {
                c.releaseOutputBuffer(index, false);
            } catch (RuntimeException e) {
                // (the codec was stopped meanwhile)
            }
        }
    }

    private void onImage(ImageReader r) {
        Image img;
        try {
            img = r.acquireLatestImage();
        } catch (RuntimeException e) {
            return;
        }
        if (img == null) {
            return;
        }
        try {
            if (stopped || r != reader) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (now - lastJpegMs < 1000L / params.maxFps) {
                return;
            }
            lastJpegMs = now;
            Image.Plane plane = img.getPlanes()[0];
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int w = img.getWidth();
            int h = img.getHeight();
            Bitmap full = Bitmap.createBitmap(rowStride / pixelStride, h, Bitmap.Config.ARGB_8888);
            full.copyPixelsFromBuffer(plane.getBuffer());
            Bitmap bmp = full.getWidth() == w ? full : Bitmap.createBitmap(full, 0, 0, w, h);
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            bmp.compress(Bitmap.CompressFormat.JPEG, params.quality, out);
            if (bmp != full) {
                bmp.recycle();
            }
            full.recycle();
            send(Remote.TYPE_JPEG, Remote.FLAG_KEY, img.getTimestamp() / 1000, out.toByteArray());
        } catch (RuntimeException e) {
            L.w("a screen picture could not be encoded", e);
        } finally {
            img.close();
        }
    }

    /** A MEDIA frame to the session; false when dropped (queue full or closed). */
    private boolean send(int type, int flags, long ptsUs, byte[] data) {
        if (!session.isOpen()) {
            fail();
            return false;
        }
        byte[] frame = Frame.media(id, type, flags, Math.max(0, ptsUs), data, 0, data.length);
        if (session.media(frame)) {
            sent++;
            bytes += data.length;
            return true;
        }
        dropped++;
        return false;
    }

    void requestKeyFrame() {
        Handler h = handler;
        if (h == null) {
            return;
        }
        keyRequests.asked(SystemClock.elapsedRealtime());
        h.post(() -> {
            if (codec != null && !stopped) {
                Bundle b = new Bundle();
                b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                try {
                    codec.setParameters(b);
                } catch (RuntimeException e) {
                    // (stopping)
                }
            }
        });
    }

    private void stats() {
        if (stopped) {
            return;
        }
        session.event("screen.stats", Json.obj("stream", id, "sent", sent, "dropped", dropped,
                "kbps", bytes * 8 / STATS_MS));
        bytes = 0;
        handler.postDelayed(this::stats, STATS_MS);
    }

    private void fail() {
        if (!stopped) {
            onFailure.run();
        }
    }

    /** Stops the stream; the projection is the service's to stop. */
    void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        Handler h = handler;
        Runnable release = () -> {
            if (listener != null) {
                displays.unregisterDisplayListener(listener);
            }
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
            releaseSurface();
            if (thread != null) {
                thread.quitSafely();
            }
        };
        if (h != null) {
            h.post(release);
        } else {
            release.run();
        }
    }
}
