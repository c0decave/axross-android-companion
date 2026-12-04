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
 * </pre>
 */
public final class Args {
    public static final Pattern SOCKET = Pattern.compile("axross-mirror-[0-9a-f]{16}");
    public static final Pattern CLEANUP = Pattern.compile("/data/local/tmp/axross-adb-mirror-[0-9a-f]{16}\\.jar");
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]{0,8}");
    private static final Pattern KEY = Pattern.compile("[a-z_]{1,16}");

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

    private Args(String socket, int maxSize, int bitRate, int maxFps, boolean video, boolean control, String cleanup) {
        this.socket = socket;
        this.maxSize = maxSize;
        this.bitRate = bitRate;
        this.maxFps = maxFps;
        this.video = video;
        this.control = control;
        this.cleanup = cleanup;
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
                default:
                    throw bad(key);
            }
        }
        if (socket == null) {
            throw bad("socket");
        }
        return new Args(socket, maxSize, bitRate, maxFps, video, control, cleanup);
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
