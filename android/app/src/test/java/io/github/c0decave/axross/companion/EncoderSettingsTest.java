package io.github.c0decave.axross.companion;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.media.MediaFormat;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/** What 0.4.1 changes in the screen stream's encoder - exactly that (buddy: "input to picture"). */
public class EncoderSettingsTest {
    @Test
    public void theLatencySettings() {
        Map<String, Number> k = EncoderSettings.keys(26, 4_000_000, 60, true);
        assertEquals(1, k.get(MediaFormat.KEY_LATENCY));
        assertEquals(0, k.get(MediaFormat.KEY_PRIORITY));
        assertEquals(100_000L, k.get(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER));
        assertEquals(10, k.get(MediaFormat.KEY_I_FRAME_INTERVAL));
        assertEquals(4_000_000, k.get(MediaFormat.KEY_BIT_RATE));
        assertEquals(60, k.get(MediaFormat.KEY_FRAME_RATE));
        assertFalse(k.containsKey(MediaFormat.KEY_MAX_FPS_TO_ENCODER));
    }

    @Test
    public void exactlyTheseKeysAndNoOthers() {
        // (no KEY_LOW_LATENCY - decoders only -, no KEY_MAX_B_FRAMES - a
        // no-op -, no bitrate mode, no intra refresh, no profile)
        Set<String> want = new HashSet<>(Arrays.asList(MediaFormat.KEY_COLOR_FORMAT, MediaFormat.KEY_BIT_RATE,
                MediaFormat.KEY_FRAME_RATE, MediaFormat.KEY_I_FRAME_INTERVAL,
                MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, MediaFormat.KEY_MAX_FPS_TO_ENCODER,
                MediaFormat.KEY_PRIORITY, MediaFormat.KEY_LATENCY));
        for (int sdk : new int[] {26, 29, 30, 34, 36}) {
            Set<String> got = EncoderSettings.keys(sdk, 4_000_000, 60, true).keySet();
            assertTrue(sdk + ": " + got, want.containsAll(got));
            assertEquals(sdk >= 29, got.contains(MediaFormat.KEY_MAX_FPS_TO_ENCODER));
        }
        assertEquals(60f, EncoderSettings.keys(29, 4_000_000, 60, true).get(MediaFormat.KEY_MAX_FPS_TO_ENCODER));
    }

    @Test
    public void theFallbackHasOnlyTheBasics() {
        Map<String, Number> k = EncoderSettings.keys(34, 4_000_000, 60, false);
        assertFalse(k.containsKey(MediaFormat.KEY_PRIORITY));
        assertFalse(k.containsKey(MediaFormat.KEY_LATENCY));
        assertFalse(k.containsKey(MediaFormat.KEY_BITRATE_MODE));
        assertFalse(k.containsKey(MediaFormat.KEY_MAX_B_FRAMES));
        // (a still screen repeats its picture in the fallback too)
        assertEquals(100_000L, k.get(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER));
        assertTrue(k.containsKey(MediaFormat.KEY_COLOR_FORMAT));
    }

    @Test
    public void theValuesHaveTheirFormatTypes() {
        // (repeat-previous-frame-after must be a Long: ACodec reads it as
        // int64 and ignores an Integer)
        for (Map.Entry<String, Number> e : EncoderSettings.keys(34, 4_000_000, 60, true).entrySet()) {
            String key = e.getKey();
            Class<?> want = MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER.equals(key) ? Long.class
                    : MediaFormat.KEY_MAX_FPS_TO_ENCODER.equals(key) ? Float.class : Integer.class;
            assertEquals(key, want, e.getValue().getClass());
        }
    }
}
