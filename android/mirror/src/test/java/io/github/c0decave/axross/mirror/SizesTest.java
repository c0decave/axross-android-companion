package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The stream's size and the coordinates' mapping. */
public class SizesTest {
    @Test
    public void streamSizes() {
        // (the FORMAT vector: 1080x2400 at 1280)
        assertArrayEquals(new int[] {576, 1280}, Sizes.stream(1080, 2400, 1280));
        assertArrayEquals(new int[] {1280, 576}, Sizes.stream(2400, 1080, 1280));
        assertArrayEquals(new int[] {1080, 2400}, Sizes.stream(1080, 2400, 0));
        assertArrayEquals(new int[] {1080, 2400}, Sizes.stream(1080, 2400, 4096));
        // 1440x3120 at 1280: 590.7 -> 590 -> 584
        assertArrayEquals(new int[] {584, 1280}, Sizes.stream(1440, 3120, 1280));
        // 720x1600 at 1000: 450 -> 448, 1000 -> 1000
        assertArrayEquals(new int[] {448, 1000}, Sizes.stream(720, 1600, 1000));
        // a side not a multiple of 8 at its own size is rounded down too
        assertArrayEquals(new int[] {1072, 2392}, Sizes.stream(1079, 2399, 0));
        assertArrayEquals(new int[] {320, 320}, Sizes.stream(1000, 1000, 320));
        // never below 2
        assertArrayEquals(new int[] {2, 320}, Sizes.stream(5, 2000, 320));
        for (int w = 100; w < 3000; w += 37) {
            int[] s = Sizes.stream(w, 2400, 1280);
            assertEquals(0, s[0] % 8);
            assertEquals(0, s[1] % 8);
        }
    }

    @Test
    public void coordinates() {
        assertEquals(0f, Sizes.pixel(0, 1080), 0f);
        assertEquals(1079f, Sizes.pixel(65535, 1080), 0f);
        assertEquals(32768.0 * 1079 / 65535, Sizes.pixel(0x8000, 1080), 1e-3);
        assertEquals(16384.0 * 2399 / 65535, Sizes.pixel(0x4000, 2400), 1e-3);
    }
}
