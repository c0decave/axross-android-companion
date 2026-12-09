package io.github.c0decave.axross.companion;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.media.MediaFormat;
import java.util.Map;
import org.junit.Test;

/** The screen stream's encoder is configured for latency (buddy: "input to picture"). */
public class EncoderSettingsTest {
    @Test
    public void latencyKeysOnEveryPhone() {
        Map<String, Number> k = EncoderSettings.keys(26, 4_000_000, 60, false, true);
        assertEquals(0, k.get(MediaFormat.KEY_PRIORITY));
        assertEquals(1, k.get(MediaFormat.KEY_LATENCY));
        assertEquals(100_000L, k.get(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER));
        assertEquals(10, k.get(MediaFormat.KEY_I_FRAME_INTERVAL));
        assertEquals(4_000_000, k.get(MediaFormat.KEY_BIT_RATE));
        assertEquals(60, k.get(MediaFormat.KEY_FRAME_RATE));
        // (keys of later Androids only on them)
        assertFalse(k.containsKey(MediaFormat.KEY_MAX_B_FRAMES));
        assertFalse(k.containsKey(MediaFormat.KEY_MAX_FPS_TO_ENCODER));
        assertFalse(k.containsKey(MediaFormat.KEY_LOW_LATENCY));
    }

    @Test
    public void noBFramesFromAndroid10AndLowLatencyWhereTheEncoderHasIt() {
        Map<String, Number> k = EncoderSettings.keys(29, 4_000_000, 60, true, true);
        assertEquals(0, k.get(MediaFormat.KEY_MAX_B_FRAMES));
        assertEquals(60f, k.get(MediaFormat.KEY_MAX_FPS_TO_ENCODER));
        assertFalse("low latency is Android 11's", k.containsKey(MediaFormat.KEY_LOW_LATENCY));
        assertEquals(1, EncoderSettings.keys(30, 4_000_000, 60, true, true).get(MediaFormat.KEY_LOW_LATENCY));
        assertFalse(EncoderSettings.keys(30, 4_000_000, 60, false, true).containsKey(MediaFormat.KEY_LOW_LATENCY));
    }

    @Test
    public void theFallbackHasOnlyTheBasics() {
        Map<String, Number> k = EncoderSettings.keys(34, 4_000_000, 60, true, false);
        assertFalse(k.containsKey(MediaFormat.KEY_PRIORITY));
        assertFalse(k.containsKey(MediaFormat.KEY_LATENCY));
        assertFalse(k.containsKey(MediaFormat.KEY_LOW_LATENCY));
        // (a still screen repeats its picture in the fallback too)
        assertEquals(100_000L, k.get(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER));
        assertTrue(k.containsKey(MediaFormat.KEY_COLOR_FORMAT));
    }

    @Test
    public void theValuesHaveTheirFormatTypes() {
        for (Map.Entry<String, Number> e : EncoderSettings.keys(34, 4_000_000, 60, true, true).entrySet()) {
            String key = e.getKey();
            Class<?> want = MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER.equals(key) ? Long.class
                    : MediaFormat.KEY_MAX_FPS_TO_ENCODER.equals(key) ? Float.class : Integer.class;
            assertEquals(key, want, e.getValue().getClass());
        }
    }
}
