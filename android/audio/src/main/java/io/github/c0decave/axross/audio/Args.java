package io.github.c0decave.axross.audio;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The command line (docs/ADB-AUDIO.md, "Start"): {@code key=value}
 * arguments, every one checked. Plain Java (unit-tested on the JVM).
 *
 * <pre>
 * version=&lt;v&gt; socket=axross-audio-&lt;16 hex&gt; [source=playback|submix] [keep=1|0]
 * [cleanup=/data/local/tmp/axross-adb-audio-&lt;16 hex&gt;.jar]
 * </pre>
 */
public final class Args {
    public static final Pattern SOCKET = Pattern.compile("axross-audio-[0-9a-f]{16}");
    public static final Pattern CLEANUP = Pattern.compile("/data/local/tmp/axross-adb-audio-[0-9a-f]{16}\\.jar");
    private static final Pattern KEY = Pattern.compile("[a-z_]{1,16}");

    /** Android 13: playback capture (an audio policy's loopback mix). */
    public static final String PLAYBACK = "playback";
    /** Android 11 and 12: the remote submix (the whole output; the phone is quiet). */
    public static final String SUBMIX = "submix";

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
    /** {@link #PLAYBACK} or {@link #SUBMIX}. */
    public final String source;
    /** The phone plays on while its sound is captured (playback only). */
    public final boolean keep;
    /** The jar to delete at the start, or null. */
    public final String cleanup;

    private Args(String socket, String source, boolean keep, String cleanup) {
        this.socket = socket;
        this.source = source;
        this.keep = keep;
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
        String source = PLAYBACK;
        boolean keep = true;
        boolean keepGiven = false;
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
                case "source":
                    if (!PLAYBACK.equals(value) && !SUBMIX.equals(value)) {
                        throw bad(key);
                    }
                    source = value;
                    break;
                case "keep":
                    if ("1".equals(value)) {
                        keep = true;
                    } else if ("0".equals(value)) {
                        keep = false;
                    } else {
                        throw bad(key);
                    }
                    keepGiven = true;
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
        if (SUBMIX.equals(source)) {
            // (the remote submix takes the whole output away from the phone:
            // it cannot keep playing - said, not silently changed)
            if (keepGiven && keep) {
                throw bad("keep");
            }
            keep = false;
        }
        return new Args(socket, source, keep, cleanup);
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

    /**
     * Whether this Android ({@code sdk}, its API level) can capture from
     * this source: null, or the one line printed ({@code ERROR android
     * <level>} before Android 11, {@code ERROR source} for playback before
     * Android 13).
     */
    public String unsupported(int sdk) {
        if (sdk < 30) {
            return "ERROR android " + sdk;
        }
        if (PLAYBACK.equals(source) && sdk < 33) {
            return "ERROR source";
        }
        return null;
    }

    private static Invalid bad(String key) {
        return new Invalid("ERROR args " + key);
    }
}
