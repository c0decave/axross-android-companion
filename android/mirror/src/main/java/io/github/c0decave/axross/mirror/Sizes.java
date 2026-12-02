package io.github.c0decave.axross.mirror;

/** Sizes and coordinates (docs/ADB-MIRROR.md). Plain Java. */
public final class Sizes {
    private Sizes() {
    }

    /**
     * The stream's size for a display of {@code width} x {@code height}
     * (in its rotation): the longer side capped at {@code maxSize} (0: not
     * capped; the shorter side scaled alike, rounded down), then both sides
     * rounded down to a multiple of 8 (encoders want that), at least 2.
     *
     * @return {width, height}
     */
    public static int[] stream(int width, int height, int maxSize) {
        if (width < 1 || height < 1) {
            throw new IllegalArgumentException("display size");
        }
        int longer = Math.max(width, height);
        long w = width;
        long h = height;
        if (maxSize > 0 && longer > maxSize) {
            w = (long) width * maxSize / longer;
            h = (long) height * maxSize / longer;
        }
        return new int[] {align(w), align(h)};
    }

    private static int align(long v) {
        return (int) Math.max(2, v & ~7L);
    }

    /**
     * A TOUCH or SCROLL coordinate (a fraction of the display times 65535)
     * in pixels of a side of {@code size} pixels: v * (size - 1) / 65535.
     */
    public static float pixel(int v, int size) {
        return (float) ((double) v * (size - 1) / 65535.0);
    }
}
