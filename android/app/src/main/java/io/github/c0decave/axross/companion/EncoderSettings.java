package io.github.c0decave.axross.companion;

import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The screen stream's H.264 encoder settings. What changed for latency
 * (0.4.1; the buddy's "input to picture" was up to ~770 ms):
 * <ul>
 * <li>{@code KEY_LATENCY} 1 (API 26+): the encoder is asked to hold at most
 * one picture before it gives one out - a request: an encoder without the
 * feature ignores it (its output format says what it took, logged);
 * <li>{@code KEY_PRIORITY} 0 (API 23+): realtime;
 * <li>after a change the picture is repeated after 100 ms (was 250 ms):
 * an encoder that keeps pictures lets the one a tap changed out sooner
 * (Android's input surface repeats it up to about ten times; then a still
 * screen sends nothing);
 * <li>a safety key frame every 10 s (was 2 s): key frames come on request
 * (asked again every 500 ms while one is waited for: {@link KeyRequests}),
 * and a big one every 2 s was a latency spike of its own.
 * </ul>
 * No low-latency key ({@code KEY_LOW_LATENCY} is for decoders only) and no
 * B-frame key ({@code KEY_MAX_B_FRAMES} 0 is the default and changes
 * nothing on Codec2); no intra refresh either - the stream drops to the
 * next key frame, which intra refresh would not give.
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
     * {@code Float}). {@code optional}: with the latency keys (a bring-up
     * that fails with them is tried once more without them:
     * {@link EncoderBringUp}).
     */
    static Map<String, Number> keys(int sdk, int bitRate, int maxFps, boolean optional) {
        Map<String, Number> k = new LinkedHashMap<>();
        k.put(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        k.put(MediaFormat.KEY_BIT_RATE, bitRate);
        k.put(MediaFormat.KEY_FRAME_RATE, maxFps);
        k.put(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_S);
        // (a changed picture repeated: an encoder that holds pictures lets
        // it out. A Long: ACodec reads it as int64, an Integer is ignored)
        k.put(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_AFTER_US);
        if (sdk >= 29) {
            k.put(MediaFormat.KEY_MAX_FPS_TO_ENCODER, (float) maxFps);
        }
        if (!optional) {
            return Collections.unmodifiableMap(k);
        }
        // (0: realtime; API 23)
        k.put(MediaFormat.KEY_PRIORITY, 0);
        // (API 26, this app's minSdk)
        k.put(MediaFormat.KEY_LATENCY, 1);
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
