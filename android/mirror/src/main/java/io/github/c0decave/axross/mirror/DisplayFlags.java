package io.github.c0decave.axross.mirror;

/**
 * The flags and size of the display an app gets of its own
 * (docs/ADB-MIRROR.md, "An app on a display of its own"), per Android
 * version: the values of DisplayManager's (partly hidden)
 * VIRTUAL_DISPLAY_FLAG_* constants. Plain Java (unit-tested on the JVM).
 */
public final class DisplayFlags {
    private DisplayFlags() {
    }

    public static final int PUBLIC = 1;
    public static final int PRESENTATION = 1 << 1;
    public static final int SECURE = 1 << 2;
    public static final int OWN_CONTENT_ONLY = 1 << 3;
    public static final int SUPPORTS_TOUCH = 1 << 6;
    public static final int DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    public static final int TRUSTED = 1 << 10;
    public static final int OWN_DISPLAY_GROUP = 1 << 11;
    public static final int ALWAYS_UNLOCKED = 1 << 12;
    public static final int TOUCH_FEEDBACK_DISABLED = 1 << 13;
    public static final int OWN_FOCUS = 1 << 14;
    public static final int DEVICE_DISPLAY_GROUP = 1 << 15;

    /** The oldest Android (API level) the helper makes an app display on. */
    public static final int MIN_SDK = 29;

    /**
     * The flags for API level {@code sdk}:
     * <ul>
     * <li>10+ (29): public, a presentation display, its own content only,
     * touch, its content (the app's task) removed with it;</li>
     * <li>13+ (33): also trusted (system windows, the app's own IME
     * decisions), its own display group, usable while the phone is locked,
     * no touch feedback;</li>
     * <li>14+ (34): also its own focus (the keyboard goes to the app the
     * user last touched there) and the device's display group (as scrcpy's
     * --new-display).</li>
     * </ul>
     * Never SECURE (the shell may not: protected windows stay black) and
     * never ROTATES_WITH_CONTENT (the display keeps the size it was made
     * with: the picture is never turned).
     */
    public static int flags(int sdk) {
        if (sdk < MIN_SDK) {
            throw new IllegalArgumentException("sdk");
        }
        int f = PUBLIC | PRESENTATION | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL;
        if (sdk >= 33) {
            f |= TRUSTED | OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED | TOUCH_FEEDBACK_DISABLED;
        }
        if (sdk >= 34) {
            f |= OWN_FOCUS | DEVICE_DISPLAY_GROUP;
        }
        return f;
    }

    /**
     * The new display's density: {@code asked} when given, else the main
     * display's {@code mainDpi} scaled by the ratio of the longer sides
     * (the app sees the same physical size of things), within 72..1000.
     */
    public static int dpi(int asked, int mainDpi, int mainLonger, int longer) {
        int d = asked > 0 ? asked : (int) ((long) Math.max(mainDpi, 72) * longer / Math.max(1, mainLonger));
        return Math.max(72, Math.min(1000, d));
    }

    /**
     * The display's density once it is made at {@code made} instead of the
     * {@code asked} longer side (max_size made it smaller): scaled alike.
     */
    public static int scaled(int dpi, int asked, int made) {
        if (asked <= made || asked < 1) {
            return dpi;
        }
        return Math.max(72, (int) ((long) dpi * made / asked));
    }
}
