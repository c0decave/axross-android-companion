package io.github.c0decave.axross.display;

/**
 * How the display's power is set, per Android version - scrcpy's way
 * (Device.setDisplayPower, its --turn-screen-off), all through
 * SurfaceControl.setDisplayPowerMode on the physical displays' tokens:
 *
 * <ul>
 * <li>Android 8-9: the built-in display's token
 *     (SurfaceControl.getBuiltInDisplay(0));
 * <li>Android 10-13: every physical display
 *     (SurfaceControl.getPhysicalDisplayIds / getPhysicalDisplayToken);
 * <li>Android 14 and newer: where SurfaceControl lost those methods, from
 *     com.android.server.display.DisplayControl, loaded from the system
 *     server's classpath with its native library android_servers.
 * </ul>
 *
 * Android 15's DisplayManager.requestDisplayPower (also behind {@code cmd
 * display power-off}) is not used: scrcpy found it unreliable (its issue
 * 5530) and nothing would turn the display back on after a crash.
 *
 * Pure Java (unit-tested on the JVM).
 */
final class Ways {
    static final String BUILT_IN = "built-in";
    static final String SURFACE_CONTROL = "surface-control";
    static final String DISPLAY_CONTROL = "display-control";

    /** SurfaceControl's power modes. */
    static final int POWER_MODE_OFF = 0;
    static final int POWER_MODE_NORMAL = 2;

    private Ways() {
    }

    /** The way for this Android; {@code surfaceControlHasIds}: SurfaceControl.getPhysicalDisplayIds exists. */
    static String choose(int sdk, boolean surfaceControlHasIds) {
        if (sdk < 29) {
            return BUILT_IN;
        }
        if (sdk >= 34 && !surfaceControlHasIds) {
            return DISPLAY_CONTROL;
        }
        return SURFACE_CONTROL;
    }
}
