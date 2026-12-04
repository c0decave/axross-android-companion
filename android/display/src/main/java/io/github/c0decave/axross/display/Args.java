package io.github.c0decave.axross.display;

/**
 * The command line (docs/ADB-DISPLAY.md, "Start"):
 *
 * <pre>
 * version=&lt;v&gt; [cleanup=/data/local/tmp/axross-adb-display-&lt;16 hex&gt;.jar]
 * </pre>
 *
 * Pure Java (unit-tested on the JVM). Anything else is refused with one
 * {@code ERROR} line - the computer reads it and says why.
 */
final class Args {
    /** The protocol of the lines on stdin and stdout. */
    static final int PROTOCOL = 1;
    /** The oldest Android the helper runs on (8.0, as the companion). */
    static final int MIN_SDK = 26;

    /** Why the arguments were refused: the line to print. */
    static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;
        final String line;

        Invalid(String line) {
            super(line);
            this.line = line;
        }
    }

    final String version;
    /** The jar to delete once started (null: none). */
    final String cleanup;

    private Args(String version, String cleanup) {
        this.version = version;
        this.cleanup = cleanup;
    }

    static Args parse(String[] argv, String mine) throws Invalid {
        String version = null;
        String cleanup = null;
        for (String a : argv) {
            int eq = a.indexOf('=');
            if (eq <= 0) {
                throw new Invalid("ERROR args");
            }
            String k = a.substring(0, eq);
            String v = a.substring(eq + 1);
            switch (k) {
                case "version":
                    if (version != null) {
                        throw new Invalid("ERROR args");
                    }
                    version = v;
                    break;
                case "cleanup":
                    if (cleanup != null || !isJarPath(v)) {
                        throw new Invalid("ERROR args");
                    }
                    cleanup = v;
                    break;
                default:
                    throw new Invalid("ERROR args");
            }
        }
        if (version == null) {
            throw new Invalid("ERROR args");
        }
        if (!version.equals(mine)) {
            // (the computer pushed the jar it pinned: another version is a mix-up)
            throw new Invalid("ERROR version " + mine);
        }
        return new Args(version, cleanup);
    }

    /** A path the helper may delete: its own jar in /data/local/tmp, nothing else. */
    static boolean isJarPath(String p) {
        String prefix = "/data/local/tmp/axross-adb-display-";
        if (!p.startsWith(prefix) || !p.endsWith(".jar")) {
            return false;
        }
        String id = p.substring(prefix.length(), p.length() - ".jar".length());
        if (id.length() != 16) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The cleanup path of a command line that was refused: still deleted
     * when it is the helper's own jar (nothing stays on the phone).
     */
    static String cleanupPathOf(String[] argv) {
        for (String a : argv) {
            if (a.startsWith("cleanup=") && isJarPath(a.substring("cleanup=".length()))) {
                return a.substring("cleanup=".length());
            }
        }
        return null;
    }

    /** Null when the helper runs on this Android, else its ERROR line. */
    static String unsupported(int sdk) {
        return sdk < MIN_SDK ? "ERROR android " + sdk : null;
    }
}
