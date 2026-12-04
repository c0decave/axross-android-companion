package io.github.c0decave.axross.mirror;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The command line (docs/ADB-MIRROR.md, "Start"): {@code key=value}
 * arguments, every one checked. Plain Java (unit-tested on the JVM).
 *
 * <pre>
 * version=&lt;v&gt; socket=axross-mirror-&lt;16 hex&gt; [max_size=1280] [bit_rate=8000000]
 * [max_fps=60] [video=1] [control=1] [cleanup=/data/local/tmp/axross-adb-mirror-&lt;16 hex&gt;.jar]
 * [source=display|camera|app]
 * [camera_id=&lt;id&gt; | camera_facing=front|back|external] [camera_size=&lt;w&gt;x&lt;h&gt;]
 * [start_app=&lt;package&gt;] [display_size=&lt;w&gt;x&lt;h&gt;] [display_dpi=&lt;dpi&gt;]
 * </pre>
 *
 * A camera or an app's own display needs {@code video=1}; the camera keys
 * only with {@code source=camera}, the display keys only with
 * {@code source=app}, which needs {@code start_app}.
 */
public final class Args {
    public static final Pattern SOCKET = Pattern.compile("axross-mirror-[0-9a-f]{16}");
    public static final Pattern CLEANUP = Pattern.compile("/data/local/tmp/axross-adb-mirror-[0-9a-f]{16}\\.jar");
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,8}");
    private static final Pattern KEY = Pattern.compile("[a-z_]{1,16}");
    /** A camera id as Camera2 names it (digits, on every phone seen; letters allowed). */
    public static final Pattern CAMERA_ID = Pattern.compile("[0-9A-Za-z_]{1,32}");
    /** A size: two plain decimal numbers. */
    private static final Pattern SIZE = Pattern.compile("([1-9][0-9]{0,3})x([1-9][0-9]{0,3})");
    /** An Android package name (at least two parts). */
    public static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    public static final int MAX_PACKAGE = 200;

    /** What is captured. */
    public static final int SOURCE_DISPLAY = 0;
    public static final int SOURCE_CAMERA = 1;
    public static final int SOURCE_APP = 2;

    /** camera_facing; -1: not given. */
    public static final int FACING_FRONT = 0;
    public static final int FACING_BACK = 1;
    public static final int FACING_EXTERNAL = 2;

    public static final int DEFAULT_MAX_SIZE = 1280;
    public static final int DEFAULT_BIT_RATE = 8_000_000;
    public static final int DEFAULT_MAX_FPS = 60;
    public static final int MIN_BIT_RATE = 250_000;
    public static final int MAX_BIT_RATE = 32_000_000;

    /** A command line that is refused: the one line printed, and the exit code (2). */
    public static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;
        public final String line;

        Invalid(String line) {
            super(line);
            this.line = line;
        }
    }

    public final String socket;
    /** The longer side of the stream; 0: the display's own size. */
    public final int maxSize;
    public final int bitRate;
    public final int maxFps;
    public final boolean video;
    public final boolean control;
    /** The jar to delete at the start, or null. */
    public final String cleanup;
    /** SOURCE_DISPLAY, SOURCE_CAMERA or SOURCE_APP. */
    public final int source;
    /** The camera asked for (null: by its facing, or the first one). */
    public final String cameraId;
    /** FACING_*, or -1 (any). */
    public final int cameraFacing;
    /** The camera's capture size, {width, height}, or null (picked by max_size). */
    public final int[] cameraSize;
    /** The app started on the new display (source=app). */
    public final String startApp;
    /** The new display's size, {width, height}, or null (the main display's). */
    public final int[] displaySize;
    /** The new display's density, or 0 (the main display's, scaled). */
    public final int displayDpi;

    private Args(String socket, int maxSize, int bitRate, int maxFps, boolean video, boolean control, String cleanup,
            int source, String cameraId, int cameraFacing, int[] cameraSize, String startApp, int[] displaySize,
            int displayDpi) {
        this.socket = socket;
        this.maxSize = maxSize;
        this.bitRate = bitRate;
        this.maxFps = maxFps;
        this.video = video;
        this.control = control;
        this.cleanup = cleanup;
        this.source = source;
        this.cameraId = cameraId;
        this.cameraFacing = cameraFacing;
        this.cameraSize = cameraSize;
        this.startApp = startApp;
        this.displaySize = displaySize;
        this.displayDpi = displayDpi;
    }

    /**
     * Checks the command line against the helper's own {@code version}
     * first (another version: {@code ERROR version <own>}), then every
     * argument ({@code ERROR args <key>}).
     */
    public static Args parse(String[] argv, String version) throws Invalid {
        String given = null;
        for (String a : argv) {
            if (a.startsWith("version=")) {
                given = a.substring("version=".length());
                break;
            }
        }
        if (!version.equals(given)) {
            throw new Invalid("ERROR version " + version);
        }
        String socket = null;
        int maxSize = DEFAULT_MAX_SIZE;
        int bitRate = DEFAULT_BIT_RATE;
        int maxFps = DEFAULT_MAX_FPS;
        boolean video = true;
        boolean control = true;
        String cleanup = null;
        int source = SOURCE_DISPLAY;
        String cameraId = null;
        int cameraFacing = -1;
        int[] cameraSize = null;
        String startApp = null;
        int[] displaySize = null;
        int displayDpi = 0;
        Set<String> seen = new HashSet<>();
        for (String a : argv) {
            int eq = a.indexOf('=');
            String key = eq < 0 ? a : a.substring(0, eq);
            String value = eq < 0 ? null : a.substring(eq + 1);
            if (!KEY.matcher(key).matches()) {
                // (never echoed: it is not one of ours)
                throw new Invalid("ERROR args ?");
            }
            if (value == null || !seen.add(key)) {
                throw bad(key);
            }
            switch (key) {
                case "version":
                    break;
                case "socket":
                    if (!SOCKET.matcher(value).matches()) {
                        throw bad(key);
                    }
                    socket = value;
                    break;
                case "max_size":
                    maxSize = number(key, value, 0, 4096);
                    if (maxSize != 0 && maxSize < 320) {
                        throw bad(key);
                    }
                    break;
                case "bit_rate":
                    bitRate = number(key, value, MIN_BIT_RATE, MAX_BIT_RATE);
                    break;
                case "max_fps":
                    maxFps = number(key, value, 1, 60);
                    break;
                case "video":
                    video = number(key, value, 0, 1) == 1;
                    break;
                case "control":
                    control = number(key, value, 0, 1) == 1;
                    break;
                case "cleanup":
                    if (!CLEANUP.matcher(value).matches()) {
                        throw bad(key);
                    }
                    cleanup = value;
                    break;
                case "source":
                    if ("display".equals(value)) {
                        source = SOURCE_DISPLAY;
                    } else if ("camera".equals(value)) {
                        source = SOURCE_CAMERA;
                    } else if ("app".equals(value)) {
                        source = SOURCE_APP;
                    } else {
                        throw bad(key);
                    }
                    break;
                case "camera_id":
                    if (!CAMERA_ID.matcher(value).matches()) {
                        throw bad(key);
                    }
                    cameraId = value;
                    break;
                case "camera_facing":
                    if ("front".equals(value)) {
                        cameraFacing = FACING_FRONT;
                    } else if ("back".equals(value)) {
                        cameraFacing = FACING_BACK;
                    } else if ("external".equals(value)) {
                        cameraFacing = FACING_EXTERNAL;
                    } else {
                        throw bad(key);
                    }
                    break;
                case "camera_size":
                    // (the encoder takes the camera's picture as it is: multiples of 8)
                    cameraSize = size(key, value, 16, 8192);
                    if (cameraSize[0] % 8 != 0 || cameraSize[1] % 8 != 0) {
                        throw bad(key);
                    }
                    break;
                case "start_app":
                    if (value.length() > MAX_PACKAGE || !PACKAGE.matcher(value).matches()) {
                        throw bad(key);
                    }
                    startApp = value;
                    break;
                case "display_size":
                    displaySize = size(key, value, 200, 4096);
                    break;
                case "display_dpi":
                    displayDpi = number(key, value, 72, 1000);
                    break;
                default:
                    throw bad(key);
            }
        }
        if (socket == null) {
            throw bad("socket");
        }
        // what belongs to one source only, and what a source needs
        if (source != SOURCE_DISPLAY && !video) {
            throw bad("source");
        }
        if (source != SOURCE_CAMERA) {
            if (seen.contains("camera_id")) {
                throw bad("camera_id");
            }
            if (seen.contains("camera_facing")) {
                throw bad("camera_facing");
            }
            if (seen.contains("camera_size")) {
                throw bad("camera_size");
            }
        } else if (cameraId != null && cameraFacing >= 0) {
            // (the id names the camera already)
            throw bad("camera_facing");
        }
        if (source != SOURCE_APP) {
            if (seen.contains("start_app")) {
                throw bad("start_app");
            }
            if (seen.contains("display_size")) {
                throw bad("display_size");
            }
            if (seen.contains("display_dpi")) {
                throw bad("display_dpi");
            }
        } else if (startApp == null) {
            throw bad("start_app");
        }
        return new Args(socket, maxSize, bitRate, maxFps, video, control, cleanup, source, cameraId, cameraFacing,
                cameraSize, startApp, displaySize, displayDpi);
    }

    /**
     * The jar to delete, from a command line that may be refused otherwise:
     * the helper removes itself also when it does not run (null: none, or
     * not exactly the allowed form).
     */
    public static String cleanupPath(String[] argv) {
        String found = null;
        for (String a : argv) {
            if (a.startsWith("cleanup=")) {
                if (found != null) {
                    return null;
                }
                found = a.substring("cleanup=".length());
            }
        }
        return found != null && CLEANUP.matcher(found).matches() ? found : null;
    }

    private static Invalid bad(String key) {
        return new Invalid("ERROR args " + key);
    }

    /** {@code <w>x<h>}, each side in min..max. */
    private static int[] size(String key, String value, int min, int max) throws Invalid {
        java.util.regex.Matcher m = SIZE.matcher(value);
        if (!m.matches()) {
            throw bad(key);
        }
        int w = Integer.parseInt(m.group(1));
        int h = Integer.parseInt(m.group(2));
        if (w < min || w > max || h < min || h > max) {
            throw bad(key);
        }
        return new int[] {w, h};
    }

    private static int number(String key, String value, int min, int max) throws Invalid {
        if (!NUMBER.matcher(value).matches()) {
            throw bad(key);
        }
        int v = Integer.parseInt(value);
        if (v < min || v > max) {
            throw bad(key);
        }
        return v;
    }
}
