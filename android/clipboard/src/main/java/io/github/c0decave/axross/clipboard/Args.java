package io.github.c0decave.axross.clipboard;

/**
 * The command line (docs/ADB-CLIPBOARD.md, "Start"):
 *
 * <pre>
 * version=&lt;v&gt; [cleanup=/data/local/tmp/axross-adb-clipboard-&lt;16 hex&gt;.jar]
 * </pre>
 *
 * Pure Java. Anything else is refused with one {@code ERROR} line.
 */
final class Args {
    static final int PROTOCOL = 1;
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
            if (a.startsWith("version=") && version == null) {
                version = a.substring("version=".length());
            } else if (a.startsWith("cleanup=") && cleanup == null && isJarPath(a.substring("cleanup=".length()))) {
                cleanup = a.substring("cleanup=".length());
            } else {
                throw new Invalid("ERROR args");
            }
        }
        if (version == null) {
            throw new Invalid("ERROR args");
        }
        if (!version.equals(mine)) {
            throw new Invalid("ERROR version " + mine);
        }
        return new Args(version, cleanup);
    }

    /** A path the helper may delete: its own jar in /data/local/tmp, nothing else. */
    static boolean isJarPath(String p) {
        String prefix = "/data/local/tmp/axross-adb-clipboard-";
        if (!p.startsWith(prefix) || !p.endsWith(".jar")) {
            return false;
        }
        String id = p.substring(prefix.length(), p.length() - ".jar".length());
        return id.matches("[0-9a-f]{16}");
    }

    /** The own jar named by a refused command line: still deleted. */
    static String cleanupPathOf(String[] argv) {
        for (String a : argv) {
            if (a.startsWith("cleanup=") && isJarPath(a.substring("cleanup=".length()))) {
                return a.substring("cleanup=".length());
            }
        }
        return null;
    }
}
