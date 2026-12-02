package io.github.c0decave.axross.companion;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;
import io.github.c0decave.axross.companion.protocol.Frame;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.MediaAge;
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
 *
 * <p>Revision 5 (docs/PROTOCOL.md, section 13): the encoder is configured
 * for low latency (each optional key guarded; a configure that fails with
 * them is tried once more without them, and screen.format says
 * "lowlatency": false), screen.adapt changes the bit rate live and restarts
 * the encoder for a new size or frame rate, a frame the session's writer
 * dropped as too old asks for a key frame, and the JPEG path reuses its
 * bitmaps and its output buffer.
 */
final class ScreenStreamer {
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final long STATS_MS = 2000;
    /** A safety net only: key frames come on demand (a drop, screen.keyframe). */
    private static final int I_FRAME_INTERVAL_S = 10;
    /** A still screen repeats its last picture after this long (µs). */
    private static final long REPEAT_AFTER_US = 250_000L;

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
    private MediaCodec codec;
    private ImageReader reader;
    private Surface surface;
    private DisplayManager.DisplayListener listener;
    private volatile boolean stopped;
    /** Deltas are dropped until a key frame (after a drop, at the start). */
    private boolean needKey = true;
    private byte[] config;
    private boolean configSent;
    private int width;
    private int height;
    private int rotation;
    private int densityDpi;
    private long lastJpegMs;
    private long sent;
    private long dropped;
    private long bytes;
    /** Revision 5: what screen.adapt may change (the handler thread reads them). */
    private final Object adaptLock = new Object();
    private volatile int bitRate;
    private volatile int maxSize;
    private volatile int maxFps;
    /** The encoder took the low-latency keys (screen.format's "lowlatency"). */
    private boolean lowLatency;
    /** The JPEG path's pictures and output, reused while the size stays. */
    private Bitmap jpegFull;
    private Bitmap jpegCrop;
    private Canvas jpegCanvas;
    private Paint jpegPaint;
    private final Bytes jpegOut = new Bytes(64 * 1024);

    /** A ByteArrayOutputStream whose buffer is read without a copy. */
    private static final class Bytes extends ByteArrayOutputStream {
        Bytes(int size) {
            super(size);
        }

        byte[] buffer() {
            return buf;
        }
    }

    ScreenStreamer(Context context, MediaProjection projection, Session session, Remote.ScreenStart params,
            long id, Runnable onFailure) {
        this.context = context;
        this.projection = projection;
        this.session = session;
        this.params = params;
        this.id = id;
        this.onFailure = onFailure;
        this.displays = context.getSystemService(DisplayManager.class);
        this.bitRate = params.bitRate;
        this.maxSize = params.maxSize;
        this.maxFps = params.maxFps;
    }

    private boolean jpeg() {
        return Remote.CODEC_JPEG.equals(params.codec);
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
        // revision 5: a frame the writer dropped as too old - the next
        // picture that goes is a key frame (its config before it)
        session.onMediaDropped(verdict -> {
            Handler h = handler;
            if (h != null && !stopped) {
                h.post(() -> writerDropped(verdict));
            }
        });
        int[] d = display();
        int[] size = Remote.streamSize(d[0], d[1], maxSize);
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
                    follow(false);
                }
            }
        };
        displays.registerDisplayListener(listener, handler);
        handler.postDelayed(this::stats, STATS_MS);
    }

    /** The encoder's input surface, or the ImageReader's, at the current size. */
    private Surface newSurface() throws IOException {
        if (jpeg()) {
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(this::onImage, handler);
            lowLatency = false;
            return reader.getSurface();
        }
        MediaCodec c;
        boolean low = true;
        try {
            c = encoder(true);
        } catch (IOException | RuntimeException e) {
            // (revision 5: an encoder that refuses one of the optional keys
            // gets the plain configuration, as before)
            L.w("the low-latency encoder settings were refused; trying without them", e);
            low = false;
            c = encoder(false);
        }
        Surface s;
        try {
            s = c.createInputSurface();
            codec = c;
            c.start();
        } catch (RuntimeException e) {
            codec = null;
            c.release();
            throw e;
        }
        lowLatency = low;
        needKey = true;
        configSent = false;
        config = null;
        return s;
    }

    /** A configured encoder (released again when that fails). */
    private MediaCodec encoder(boolean optional) throws IOException {
        MediaCodec c = MediaCodec.createEncoderByType(MIME);
        try {
            MediaCodecInfo.CodecCapabilities caps = null;
            try {
                caps = c.getCodecInfo().getCapabilitiesForType(MIME);
            } catch (RuntimeException e) {
                // (features unknown: none claimed)
            }
            c.setCallback(new MediaCodec.Callback() {
                @Override
                public void onInputBufferAvailable(MediaCodec mc, int index) {
                    // (input comes through the surface)
                }

                @Override
                public void onOutputBufferAvailable(MediaCodec mc, int index, MediaCodec.BufferInfo info) {
                    onOutput(mc, index, info);
                }

                @Override
                public void onError(MediaCodec mc, MediaCodec.CodecException e) {
                    L.w("screen encoder error", e);
                    if (mc == codec) {
                        fail();
                    }
                }

                @Override
                public void onOutputFormatChanged(MediaCodec mc, MediaFormat format) {
                }
            }, handler);
            c.configure(format(caps, optional), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            return c;
        } catch (RuntimeException e) {
            c.release();
            throw e;
        }
    }

    private static boolean supports(MediaCodecInfo.CodecCapabilities caps, String feature) {
        try {
            return caps != null && caps.isFeatureSupported(feature);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * The encoder's format. {@code optional}: with the low-latency keys of
     * revision 5, each only where the platform (and the encoder) has it.
     */
    private MediaFormat format(MediaCodecInfo.CodecCapabilities caps, boolean optional) {
        int fps = maxFps;
        MediaFormat f = MediaFormat.createVideoFormat(MIME, width, height);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_S);
        // (a still screen still gives frames: the client is never left waiting)
        f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_AFTER_US);
        if (Build.VERSION.SDK_INT >= 29) {
            f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps);
        }
        if (!optional) {
            return f;
        }
        f.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
        if (Build.VERSION.SDK_INT >= 23) {
            // (0: realtime)
            f.setInteger(MediaFormat.KEY_PRIORITY, 0);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            f.setInteger(MediaFormat.KEY_LATENCY, 1);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            f.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
        }
        if (Build.VERSION.SDK_INT >= 30
                && supports(caps, MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) {
            f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
        if (Build.VERSION.SDK_INT >= 24
                && supports(caps, MediaCodecInfo.CodecCapabilities.FEATURE_IntraRefresh)) {
            // (one second's frames: a lost picture heals within a second)
            f.setInteger(MediaFormat.KEY_INTRA_REFRESH_PERIOD, fps);
        }
        return f;
    }

    private void releaseSurface() {
        if (jpegFull != null) {
            jpegFull.recycle();
            jpegFull = null;
        }
        if (jpegCrop != null) {
            jpegCrop.recycle();
            jpegCrop = null;
            jpegCanvas = null;
        }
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
                "width", (long) width, "height", (long) height, "rotation", (long) (rotation * 90),
                "lowlatency", lowLatency));
    }

    /**
     * The display turned (or changed its size): the stream follows.
     * {@code force}: a new encoder (or reader) also at the same size
     * (screen.adapt's max_size or max_fps).
     */
    private void follow(boolean force) {
        if (stopped) {
            return;
        }
        int[] d = display();
        int[] size = Remote.streamSize(d[0], d[1], maxSize);
        if (!force && size[0] == width && size[1] == height && d[2] == rotation) {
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
            release(oldCodec, oldReader, old);
            fail();
            return;
        }
        sendFormat();
        virtualDisplay.resize(width, height, densityDpi);
        virtualDisplay.setSurface(surface);
        release(oldCodec, oldReader, old);
    }

    private static void release(MediaCodec oldCodec, ImageReader oldReader, Surface old) {
        if (oldCodec != null) {
            try {
                oldCodec.stop();
            } catch (RuntimeException e) {
                // (already stopped)
            }
            oldCodec.release();
        }
        if (oldReader != null) {
            oldReader.close();
        }
        if (old != null) {
            old.release();
        }
    }

    /**
     * Revision 5: screen.adapt. The bit rate is applied live
     * (PARAMETER_KEY_VIDEO_BITRATE); a new max_size or max_fps restarts the
     * encoder (screen.format, then config and a key frame). A JPEG stream
     * takes max_size and max_fps and ignores bit_rate.
     *
     * @return the values now in force {bit_rate, max_size, max_fps}
     */
    int[] adapt(Remote.Adapt a) {
        final boolean newBitRate;
        final boolean restart;
        final int[] v;
        synchronized (adaptLock) {
            boolean h264 = !jpeg();
            v = a.applyTo(bitRate, maxSize, maxFps);
            if (!h264) {
                v[0] = bitRate;
            }
            newBitRate = v[0] != bitRate;
            restart = v[1] != maxSize || (h264 && v[2] != maxFps);
            bitRate = v[0];
            maxSize = v[1];
            maxFps = v[2];
        }
        Handler h = handler;
        if (h != null && (newBitRate || restart)) {
            h.post(() -> {
                if (stopped) {
                    return;
                }
                if (restart) {
                    // (the new encoder takes the new bit rate too)
                    follow(true);
                } else if (codec != null) {
                    Bundle b = new Bundle();
                    b.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitRate);
                    try {
                        codec.setParameters(b);
                    } catch (RuntimeException e) {
                        L.w("the bit rate could not be changed", e);
                    }
                }
            });
        }
        return v;
    }

    /** Revision 5: the session's writer dropped a frame (the handler's thread). */
    private void writerDropped(int verdict) {
        if (stopped) {
            return;
        }
        dropped++;
        if (verdict == MediaAge.DROP_AGED && !jpeg()) {
            needKey = true;
            configSent = false;
            requestKeyFrame();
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
            if (now - lastJpegMs < 1000L / maxFps) {
                return;
            }
            lastJpegMs = now;
            Image.Plane plane = img.getPlanes()[0];
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int w = img.getWidth();
            int h = img.getHeight();
            int fullWidth = rowStride / pixelStride;
            // (revision 5: the bitmaps and the buffer are kept while the size stays)
            if (jpegFull == null || jpegFull.getWidth() != fullWidth || jpegFull.getHeight() != h) {
                if (jpegFull != null) {
                    jpegFull.recycle();
                }
                jpegFull = Bitmap.createBitmap(fullWidth, h, Bitmap.Config.ARGB_8888);
            }
            jpegFull.copyPixelsFromBuffer(plane.getBuffer());
            Bitmap bmp = jpegFull;
            if (fullWidth != w) {
                // (the row padding cut off by drawing into a bitmap of the picture's width)
                if (jpegCrop == null || jpegCrop.getWidth() != w || jpegCrop.getHeight() != h) {
                    if (jpegCrop != null) {
                        jpegCrop.recycle();
                    }
                    jpegCrop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    jpegCanvas = new Canvas(jpegCrop);
                }
                if (jpegPaint == null) {
                    jpegPaint = new Paint();
                    jpegPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC));
                }
                jpegCanvas.drawBitmap(jpegFull, 0, 0, jpegPaint);
                bmp = jpegCrop;
            }
            jpegOut.reset();
            bmp.compress(Bitmap.CompressFormat.JPEG, params.quality, jpegOut);
            send(Remote.TYPE_JPEG, Remote.FLAG_KEY, img.getTimestamp() / 1000, jpegOut.buffer(), jpegOut.size());
        } catch (RuntimeException e) {
            L.w("a screen picture could not be encoded", e);
        } finally {
            img.close();
        }
    }

    /** A MEDIA frame to the session; false when dropped (queue full or closed). */
    private boolean send(int type, int flags, long ptsUs, byte[] data) {
        return send(type, flags, ptsUs, data, data.length);
    }

    private boolean send(int type, int flags, long ptsUs, byte[] data, int count) {
        if (!session.isOpen()) {
            fail();
            return false;
        }
        byte[] frame = Frame.media(id, type, flags, Math.max(0, ptsUs), data, 0, count);
        if (session.media(frame)) {
            sent++;
            bytes += count;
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
