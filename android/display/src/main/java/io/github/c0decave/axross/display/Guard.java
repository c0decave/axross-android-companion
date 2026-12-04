package io.github.c0decave.axross.display;

import android.system.Os;
import java.io.IOException;
import java.io.InputStream;

/**
 * The guard: a second process the helper starts first, while its jar is
 * still there (docs/ADB-DISPLAY.md, "Restore"). It leaves the helper's
 * session (setsid: adbd ending the helper's process group does not end
 * it), says {@code ready} once, and then only reads its stdin - a pipe
 * from the helper, one byte per change ({@link GuardState}). When the pipe
 * ends, however the helper ended, and the display was off, it turns the
 * display back on (unless the phone sleeps) and exits. It writes nothing
 * after {@code ready}: the helper may be gone.
 *
 * <pre>
 * CLASSPATH=&lt;jar&gt; app_process / io.github.c0decave.axross.display.Guard &lt;way&gt;
 * </pre>
 */
public final class Guard {
    private Guard() {
    }

    public static void main(String[] argv) {
        try {
            Os.setsid();
        } catch (Exception e) {
            // (already a session leader, or refused: it goes on - the pipe
            // still tells the helper's end)
        }
        String way = argv.length == 1 ? argv[0] : Power.way();
        // (the classes the restore needs, loaded now: the jar is deleted
        // once this process said ready)
        GuardState state = new GuardState();
        Power.interactive();
        Ways.choose(0, false);
        Main.class.getName();
        System.out.println("ready");
        System.out.flush();
        InputStream in = System.in;
        try {
            int b;
            while ((b = in.read()) >= 0) {
                state.feed(b);
            }
        } catch (IOException e) {
            // (the helper is gone: as an end)
        }
        if (state.restoreAtEnd()) {
            Power.restore(way);
        }
        System.exit(0);
    }
}
