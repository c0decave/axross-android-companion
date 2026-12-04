package io.github.c0decave.axross.mirror;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.Build;
import java.io.IOException;

/**
 * The H.264 encoder (MediaCodec, video/avc, surface input), configured as
 * the companion's (docs/PROTOCOL.md, section 13): realtime priority,
 * KEY_LATENCY 1, KEY_LOW_LATENCY where the encoder has the feature, no B
 * frames, VBR, intra refresh over one second where supported; key frames
 * on demand, KEY_I_FRAME_INTERVAL 10 s as a safety net; a still screen
 * repeats its picture after 100 ms; KEY_MAX_FPS_TO_ENCODER. A configure
 * that fails with the optional keys is tried once more without them.
 */
final class VideoEncoder {
    static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int I_FRAME_INTERVAL_S = 10;
    private static final long REPEAT_AFTER_US = 100_000L;

    private VideoEncoder() {
    }

    /** A configured (not started) encoder. */
    static MediaCodec create(int width, int height, int bitRate, int maxFps) throws IOException {
        try {
            return configured(width, height, bitRate, maxFps, true);
        } catch (IOException | RuntimeException e) {
            Main.warn("low-latency encoder settings refused", e);
            return configured(width, height, bitRate, maxFps, false);
        }
    }

    private static MediaCodec configured(int width, int height, int bitRate, int maxFps, boolean optional)
            throws IOException {
        MediaCodec codec = MediaCodec.createEncoderByType(MIME);
        try {
            MediaCodecInfo.CodecCapabilities caps = null;
            try {
                caps = codec.getCodecInfo().getCapabilitiesForType(MIME);
            } catch (RuntimeException e) {
                // (features unknown: none claimed)
            }
            codec.configure(format(width, height, bitRate, maxFps, caps, optional), null, null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE);
            return codec;
        } catch (RuntimeException e) {
            codec.release();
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

    static MediaFormat format(int width, int height, int bitRate, int maxFps,
            MediaCodecInfo.CodecCapabilities caps, boolean optional) {
        MediaFormat f = MediaFormat.createVideoFormat(MIME, width, height);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, maxFps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_S);
        f.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_AFTER_US);
        if (Build.VERSION.SDK_INT >= 29) {
            f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, maxFps);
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
            f.setInteger(MediaFormat.KEY_INTRA_REFRESH_PERIOD, maxFps);
        }
        return f;
    }
}
