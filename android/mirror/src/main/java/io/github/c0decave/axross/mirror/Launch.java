package io.github.c0decave.axross.mirror;

import java.util.Arrays;
import java.util.List;

/**
 * Starting an app on the session's own display (docs/ADB-MIRROR.md, "An
 * app on a display of its own"): the shell's own {@code am start}, which
 * resolves the package's launcher activity and takes {@code --display}
 * (Android 10+ for a display that is not the main one). Plain Java
 * (unit-tested on the JVM): the command and how its answer is read.
 */
public final class Launch {
    private Launch() {
    }

    /** FLAG_ACTIVITY_NEW_TASK. */
    static final String NEW_TASK = "0x10000000";

    /**
     * The command: {@code am start --user current --display <id> -f
     * NEW_TASK -a MAIN -c LAUNCHER -p <package>}. The package was checked
     * (Args.PACKAGE) before; it is one argument, never through a shell.
     */
    public static List<String> command(int displayId, String pkg) {
        if (displayId < 0 || pkg.length() > Args.MAX_PACKAGE || !Args.PACKAGE.matcher(pkg).matches()) {
            throw new IllegalArgumentException("launch");
        }
        return Arrays.asList("am", "start", "--user", "current", "--display", Integer.toString(displayId), "-f",
                NEW_TASK, "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", pkg);
    }

    /**
     * Whether {@code am}'s output says the app did not start (am prints
     * "Error: ..." lines, and exits 0 on some versions all the same).
     */
    public static boolean failed(int exitCode, String output) {
        if (exitCode != 0) {
            return true;
        }
        for (String line : output.split("\n")) {
            String t = line.trim();
            if (t.startsWith("Error") || t.startsWith("Exception") || t.startsWith("java.lang.")
                    || t.contains("unable to resolve Intent")) {
                return true;
            }
        }
        return false;
    }
}
