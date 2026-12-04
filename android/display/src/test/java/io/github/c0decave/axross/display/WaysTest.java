package io.github.c0decave.axross.display;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The way per Android version (scrcpy's Device.setDisplayPower). */
public class WaysTest {
    @Test
    public void builtInBeforeAndroidTen() {
        assertEquals(Ways.BUILT_IN, Ways.choose(26, false));
        assertEquals(Ways.BUILT_IN, Ways.choose(28, true));
    }

    @Test
    public void physicalDisplaysFromSurfaceControlOnTenToThirteen() {
        for (int sdk = 29; sdk <= 33; sdk++) {
            assertEquals(Ways.SURFACE_CONTROL, Ways.choose(sdk, true));
            // (an odd ROM without the method still tries SurfaceControl: DisplayControl is 14+)
            assertEquals(Ways.SURFACE_CONTROL, Ways.choose(sdk, false));
        }
    }

    @Test
    public void displayControlFromFourteenWhereSurfaceControlLostIt() {
        assertEquals(Ways.DISPLAY_CONTROL, Ways.choose(34, false));
        assertEquals(Ways.DISPLAY_CONTROL, Ways.choose(36, false));
        assertEquals(Ways.SURFACE_CONTROL, Ways.choose(34, true));
    }

    @Test
    public void powerModes() {
        assertEquals(0, Ways.POWER_MODE_OFF);
        assertEquals(2, Ways.POWER_MODE_NORMAL);
    }
}
