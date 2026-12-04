package io.github.c0decave.axross.mirror;

import java.util.ArrayList;
import java.util.List;

/**
 * The cameras as the helper offers them and how one is chosen
 * (docs/ADB-MIRROR.md, "Camera"). Plain Java (unit-tested on the JVM); the
 * Camera2 side that fills it in is {@link CameraSource}.
 */
public final class Cameras {
    private Cameras() {
    }

    /** One camera: its id, facing (Args.FACING_*), sensor orientation, highest frame rate and sizes. */
    public static final class Info {
        public final String id;
        public final int facing;
        public final int orientation;
        public final int maxFps;
        /** {width, height}, only those the encoder takes as they are (both multiples of 8). */
        public final int[][] sizes;

        public Info(String id, int facing, int orientation, int maxFps, int[][] sizes) {
            this.id = id;
            this.facing = facing;
            this.orientation = orientation;
            this.maxFps = maxFps;
            this.sizes = sizes;
        }
    }

    /** What the session captures: a camera and a size. */
    public static final class Choice {
        public final Info camera;
        public final int width;
        public final int height;

        Choice(Info camera, int width, int height) {
            this.camera = camera;
            this.width = width;
            this.height = height;
        }
    }

    /**
     * The sizes of a camera's list the encoder takes as they are: both
     * sides multiples of 8 and at least 16, at most 8192; largest first,
     * no doubles.
     */
    public static int[][] usable(int[][] declared) {
        List<int[]> out = new ArrayList<>();
        for (int[] s : declared) {
            int w = s[0];
            int h = s[1];
            if (w < 16 || h < 16 || w > 8192 || h > 8192 || w % 8 != 0 || h % 8 != 0) {
                continue;
            }
            boolean seen = false;
            for (int[] o : out) {
                if (o[0] == w && o[1] == h) {
                    seen = true;
                    break;
                }
            }
            if (!seen) {
                out.add(new int[] {w, h});
            }
        }
        out.sort((a, b) -> {
            long pa = (long) a[0] * a[1];
            long pb = (long) b[0] * b[1];
            if (pa != pb) {
                return Long.compare(pb, pa);
            }
            return Integer.compare(b[0], a[0]);
        });
        return out.toArray(new int[0][]);
    }

    /**
     * The camera: {@code id} when given (null when there is no such camera),
     * else the first of {@code facing} (-1: the first camera); null when none.
     */
    public static Info camera(List<Info> cameras, String id, int facing) {
        for (Info c : cameras) {
            if (id != null ? c.id.equals(id) : facing < 0 || c.facing == facing) {
                return c;
            }
        }
        return null;
    }

    /**
     * The size: {@code width} x {@code height} when given (any size the
     * camera may take, as scrcpy's --camera-size); else the largest of the
     * camera's sizes whose longer side is at most {@code maxSize} (0: no
     * limit), else its smallest. Null when the camera has no usable size.
     */
    public static Choice choose(Info camera, int width, int height, int maxSize) {
        if (width > 0 && height > 0) {
            return new Choice(camera, width, height);
        }
        if (camera.sizes.length == 0) {
            return null;
        }
        for (int[] s : camera.sizes) {
            if (maxSize <= 0 || Math.max(s[0], s[1]) <= maxSize) {
                return new Choice(camera, s[0], s[1]);
            }
        }
        int[] last = camera.sizes[camera.sizes.length - 1];
        return new Choice(camera, last[0], last[1]);
    }

    /**
     * The target frame rate range for {@code maxFps} among the camera's
     * ({lower, upper} pairs): the one with the highest upper end not above
     * maxFps, of those the highest lower end (a steady rate); null when none
     * fits (the camera's default then).
     */
    public static int[] fpsRange(int[][] ranges, int maxFps) {
        int[] best = null;
        for (int[] r : ranges) {
            if (r[1] > maxFps || r[0] > r[1] || r[0] < 1) {
                continue;
            }
            if (best == null || r[1] > best[1] || (r[1] == best[1] && r[0] > best[0])) {
                best = r;
            }
        }
        return best;
    }
}
