package io.github.c0decave.axross.display;

import android.os.Build;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * axross-adb-display (docs/ADB-DISPLAY.md): started by the computer over
 * ADB, as the shell, while its live view runs:
 *
 * <pre>
 * CLASSPATH=/data/local/tmp/axross-adb-display-&lt;16 hex&gt;.jar app_process / io.github.c0decave.axross.display.Main \
 *     version=&lt;v&gt; cleanup=&lt;the jar's path&gt;
 * </pre>
 *
 * It starts its guard ({@link Guard}), deletes its jar, prints {@code
 * READY <protocol> <way>} and then answers one line per line on stdin:
 * {@code off} - every physical display off ({@code OK off <n>}); {@code on}
 * ({@code OK on}); {@code state} ({@code STATE off|on}); {@code quit}. On
 * its own it says {@code EVENT woke} when the phone's user woke the phone
 * (the power button) while the display was off: Android turned it on, and
 * the helper leaves it so. When stdin ends - the computer stopped it, quit,
 * crashed, or the cable went - the display is turned on again and the
 * helper exits; if the helper itself is killed, the guard does it.
 * Nothing is written to a file, nothing logged.
 */
public final class Main {
    /** The helper's version: the companion's (gradle.properties; a unit test checks they agree). */
    public static final String VERSION = "0.4.0";
    /** How often the phone's wake state is looked at while the display is off. */
    static final long POLL_MS = 1000;
    /** The guard must say ready within this long. */
    static final long GUARD_MS = 10_000;

    private static final Object LOCK = new Object();
    private static boolean off;
    private static boolean wasInteractive = true;
    private static OutputStream guard;
    private static String way;

    private Main() {
    }

    public static void main(String[] argv) {
        Args args;
        try {
            args = Args.parse(argv, VERSION);
        } catch (Args.Invalid e) {
            deleteJar(Args.cleanupPathOf(argv));
            out(e.line);
            exitNow(2);
            return;
        }
        String unsupported = Args.unsupported(Build.VERSION.SDK_INT);
        if (unsupported != null) {
            deleteJar(args.cleanup);
            out(unsupported);
            exitNow(3);
            return;
        }
        way = Power.way();
        // the guard first, while the jar is still there to start it from
        Process g = null;
        String jar = args.cleanup != null ? args.cleanup : System.getenv("CLASSPATH");
        if (args.apkSha256 != null && (jar == null || !args.apkSha256.equals(Args.sha256Of(new File(jar))))) {
            // (run from the companion's APK: it is no longer the one the
            // computer checked - the guard is not started from it; the
            // computer pushes the helper's jar instead)
            out("ERROR companion-apk");
            exitNow(1);
            return;
        }
        try {
            g = startGuard(jar, way);
        } catch (IOException | RuntimeException e) {
            warn("guard", e);
        }
        deleteJar(args.cleanup);
        if (g == null) {
            // (no restore after a crash without it: not run)
            out("ERROR guard");
            exitNow(1);
            return;
        }
        guard = g.getOutputStream();
        out("READY " + Args.PROTOCOL + " " + way);
        Thread poll = new Thread(Main::pollWake, "axross-display-wake");
        poll.setDaemon(true);
        poll.start();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = in.readLine()) != null) {
                if (!handle(Commands.parse(line))) {
                    break;
                }
            }
        } catch (IOException e) {
            // (the computer is gone: as the end)
        }
        end();
    }

    /** One command; false: quit. */
    static boolean handle(int cmd) {
        switch (cmd) {
            case Commands.OFF:
                synchronized (LOCK) {
                    try {
                        // (the guard knows first: a crash right after still restores)
                        tellGuard(true);
                        int n = Power.set(way, Ways.POWER_MODE_OFF);
                        off = true;
                        wasInteractive = true;
                        out("OK off " + n);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                        warn("off", e);
                        tellGuard(off);
                        out("ERROR off " + e.getClass().getSimpleName());
                    }
                }
                return true;
            case Commands.ON:
                synchronized (LOCK) {
                    try {
                        // (a phone asleep keeps its panel dark: its next wake lights it)
                        if (Power.interactive()) {
                            Power.set(way, Ways.POWER_MODE_NORMAL);
                        }
                        off = false;
                        tellGuard(false);
                        out("OK on");
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                        warn("on", e);
                        out("ERROR on " + e.getClass().getSimpleName());
                    }
                }
                return true;
            case Commands.STATE:
                synchronized (LOCK) {
                    out("STATE " + (off ? "off" : "on"));
                }
                return true;
            case Commands.QUIT:
                return false;
            default:
                out("ERROR command");
                return true;
        }
    }

    /** The display on again (if it was off), the guard told, the exit. */
    private static void end() {
        synchronized (LOCK) {
            if (off) {
                Power.restore(way);
                off = false;
            }
            tellGuard(false);
        }
        out("BYE");
        exitNow(0);
    }

    /**
     * The phone's user pressed the power button while the display was off:
     * Android put the phone to sleep, and on waking turned the display on.
     * It stays on (the user wanted it); the computer is told.
     */
    private static void pollWake() {
        while (true) {
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                return;
            }
            synchronized (LOCK) {
                if (!off) {
                    continue;
                }
                boolean now = Power.interactive();
                if (now && !wasInteractive) {
                    off = false;
                    tellGuard(false);
                    out("EVENT woke");
                }
                wasInteractive = now;
            }
        }
    }

    private static Process startGuard(String jar, String way) throws IOException {
        if (jar == null) {
            throw new IOException("no jar");
        }
        ProcessBuilder b = new ProcessBuilder("app_process", "/", Guard.class.getName(), way);
        b.environment().put("CLASSPATH", jar);
        b.redirectError(ProcessBuilder.Redirect.to(new File("/dev/null")));
        Process p = b.start();
        // its "ready": it has its classes and left the session
        final BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
        final String[] said = new String[1];
        Thread t = new Thread(() -> {
            try {
                said[0] = r.readLine();
            } catch (IOException e) {
                said[0] = null;
            }
        }, "axross-display-guard-start");
        t.setDaemon(true);
        t.start();
        try {
            t.join(GUARD_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!"ready".equals(said[0])) {
            p.destroy();
            try {
                p.waitFor(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new IOException("the guard did not start");
        }
        return p;
    }

    private static void tellGuard(boolean isOff) {
        OutputStream g = guard;
        if (g == null) {
            return;
        }
        try {
            g.write(isOff ? '1' : '0');
            g.flush();
        } catch (IOException e) {
            warn("guard gone", e);
        }
    }

    private static void deleteJar(String path) {
        if (path == null) {
            return;
        }
        try {
            if (!new File(path).delete()) {
                warn("cleanup", null);
            }
        } catch (RuntimeException e) {
            warn("cleanup", e);
        }
    }

    /** One line on stdout, flushed (what the computer reads). */
    static synchronized void out(String line) {
        System.out.println(line);
        System.out.flush();
    }

    /**
     * A short line on stderr: what failed and the exception's class, never
     * its message.
     */
    static void warn(String what, Throwable t) {
        System.err.println("axross-adb-display: " + what + (t == null ? "" : " (" + t.getClass().getSimpleName() + ")"));
        System.err.flush();
    }

    static void exitNow(int code) {
        System.out.flush();
        System.err.flush();
        System.exit(code);
    }
}
