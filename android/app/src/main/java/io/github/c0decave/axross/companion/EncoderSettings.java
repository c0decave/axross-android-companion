package io.github.c0decave.axross.companion;

import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The screen stream's H.264 encoder settings, as the ADB mirror helper's
 * (axross-adb-mirror's VideoEncoder): built for latency, not for the
 * smallest stream. Realtime priority, KEY_LATENCY 1, no B frames,
 * KEY_LOW_LATENCY where the encoder has the feature, VBR; a key frame on
 * request and every 10 s as a safety net; a still screen repeats its
 * picture after 100 ms. The buddy's "input to picture" showed up to
 * ~770 ms with the earlier settings (no latency keys, a repeat after
 * 250 ms): an encoder that holds a few pictures before it gives the
 * first out holds the one picture a tap changed until the repeats push
 * it through.
 *
 * <p>Pure Java (the keys' names and values only): the unit tests check
 * them without a phone; {@link ScreenStreamer} puts them into a
 * MediaFormat.
 */
final class EncoderSettings {
    static final int I_FRAME_INTERVAL_S = 10;
    static final long REPEAT_AFTER_US = 100_000L;

    private EncoderSettings() {
    }

    /**
     * The keys and values, in order ({@code Integer}, {@code Long} or
     * {@code Float}). {@code optional}: with the latency keys (a configure
     * that refuses them is tried once more without them).
     */
    static Map<String, Number> keys(int sdk, int bitRate, int maxFps, boolean lowLatencyFeature,
            boolean optional) {
        Map<String, Number> k = new LinkedHashMap<>();
        k.put(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        k.put(MediaFormat.KEY_BIT_RATE, bitRate);
        k.put(MediaFormat.KEY_FRAME_RATE, maxFps);
        k.put(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_S);
        // (a still screen still gives frames: the client is never left
        // waiting, and an encoder that holds pictures lets them go)
        k.put(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_AFTER_US);
        if (sdk >= 29) {
            k.put(MediaFormat.KEY_MAX_FPS_TO_ENCODER, (float) maxFps);
        }
        if (!optional) {
            return Collections.unmodifiableMap(k);
        }
        k.put(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
        // (0: realtime)
        k.put(MediaFormat.KEY_PRIORITY, 0);
        k.put(MediaFormat.KEY_LATENCY, 1);
        if (sdk >= 29) {
            k.put(MediaFormat.KEY_MAX_B_FRAMES, 0);
        }
        if (sdk >= 30 && lowLatencyFeature) {
            k.put(MediaFormat.KEY_LOW_LATENCY, 1);
        }
        return Collections.unmodifiableMap(k);
    }

    /** The keys put into a format for the encoder. */
    static MediaFormat format(String mime, int width, int height, Map<String, Number> keys) {
        MediaFormat f = MediaFormat.createVideoFormat(mime, width, height);
        for (Map.Entry<String, Number> e : keys.entrySet()) {
            Number v = e.getValue();
            if (v instanceof Long) {
                f.setLong(e.getKey(), v.longValue());
            } else if (v instanceof Float) {
                f.setFloat(e.getKey(), v.floatValue());
            } else {
                f.setInteger(e.getKey(), v.intValue());
            }
        }
        return f;
    }
}
