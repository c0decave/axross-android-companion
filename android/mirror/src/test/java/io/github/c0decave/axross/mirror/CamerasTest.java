package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/** Choosing a camera and its size (docs/ADB-MIRROR.md, "Camera"). */
public class CamerasTest {
    private static final Cameras.Info BACK = new Cameras.Info("0", Args.FACING_BACK, 90, 60,
            Cameras.usable(new int[][] {{640, 480}, {4000, 3000}, {1920, 1080}, {1280, 720}, {1920, 1080}}));
    private static final Cameras.Info FRONT = new Cameras.Info("1", Args.FACING_FRONT, 270, 30,
            Cameras.usable(new int[][] {{1280, 720}, {640, 480}}));
    private static final List<Cameras.Info> ALL = Arrays.asList(BACK, FRONT);

    @Test
    public void onlySizesTheEncoderTakes() {
        int[][] u = Cameras.usable(new int[][] {{1920, 1080}, {1920, 1081}, {4, 4}, {176, 144}, {9000, 16},
            {1920, 1080}, {1280, 960}});
        assertEquals(3, u.length);
        assertArrayEquals(new int[] {1920, 1080}, u[0]);
        assertArrayEquals(new int[] {1280, 960}, u[1]);
        assertArrayEquals(new int[] {176, 144}, u[2]);
        assertEquals(4, BACK.sizes.length);
    }

    @Test
    public void theCamera() {
        assertSame(FRONT, Cameras.camera(ALL, "1", -1));
        assertNull(Cameras.camera(ALL, "7", -1));
        assertSame(BACK, Cameras.camera(ALL, null, Args.FACING_BACK));
        assertSame(FRONT, Cameras.camera(ALL, null, Args.FACING_FRONT));
        assertNull(Cameras.camera(ALL, null, Args.FACING_EXTERNAL));
        assertSame(BACK, Cameras.camera(ALL, null, -1));
        // (an id given wins over the facing)
        assertSame(BACK, Cameras.camera(ALL, "0", Args.FACING_FRONT));
    }

    @Test
    public void theSize() {
        Cameras.Choice c = Cameras.choose(BACK, 0, 0, 1920);
        assertEquals(1920, c.width);
        assertEquals(1080, c.height);
        c = Cameras.choose(BACK, 0, 0, 1280);
        assertEquals(1280, c.width);
        c = Cameras.choose(BACK, 0, 0, 0);
        assertEquals(4000, c.width);
        // nothing small enough: the smallest
        c = Cameras.choose(BACK, 0, 0, 320);
        assertEquals(640, c.width);
        // asked for: as asked
        c = Cameras.choose(FRONT, 800, 600, 320);
        assertEquals(800, c.width);
        assertEquals(600, c.height);
        assertNull(Cameras.choose(new Cameras.Info("2", Args.FACING_EXTERNAL, 0, 30, new int[0][]), 0, 0, 1280));
    }

    @Test
    public void theFrameRate() {
        int[][] ranges = {{15, 30}, {30, 30}, {7, 30}, {24, 24}, {60, 60}};
        assertArrayEquals(new int[] {30, 30}, Cameras.fpsRange(ranges, 30));
        assertArrayEquals(new int[] {60, 60}, Cameras.fpsRange(ranges, 60));
        assertArrayEquals(new int[] {24, 24}, Cameras.fpsRange(ranges, 25));
        assertNull(Cameras.fpsRange(ranges, 10));
        assertNull(Cameras.fpsRange(new int[][] {{0, 30}, {40, 30}}, 60));
    }
}
