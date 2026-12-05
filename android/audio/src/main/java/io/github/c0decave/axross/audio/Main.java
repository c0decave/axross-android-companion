package io.github.c0decave.axross.audio;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Looper;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * axross-adb-audio (docs/ADB-AUDIO.md): started by the computer over ADB,
 * as the shell,
 *
 * <pre>
 * CLASSPATH=/data/local/tmp/axross-adb-audio-&lt;16 hex&gt;.jar app_process / io.github.c0decave.axross.audio.Main \
 *     version=&lt;v&gt; socket=axross-audio-&lt;16 hex&gt; [source=playback|submix] [keep=1|0] \
 *     [cleanup=&lt;the jar's path&gt;]
 * </pre>
 *
 * It deletes its jar (cleanup), checks its arguments and the Android
 * version, listens on the abstract socket, prints {@code READY <name>},
 * accepts one client whose uid is root's or the shell's (adbd's forward),
 * and sends it the phone's sound until the connection ends. On stdout only
 * {@code READY} or one {@code ERROR} line; on stderr only short failure
 * lines without content. Nothing is written to a file, nothing logged.
 */
public final class Main {
    /** The helper's version: the companion's (gradle.properties; a unit test checks they agree). */
    public static final String VERSION = "0.3.1";
    /** No client within this long: ERROR timeout. */
    static final long ACCEPT_TIMEOUT_MS = 15_000;
    private static final int UID_ROOT = 0;
    private static final int UID_SHELL = 2000;

    private static final int WAITING = 0;
    private static final int ACCEPTED = 1;
    private static final int TIMED_OUT = 2;

    private Main() {
    }

    public static void main(String[] argv) {
        // the jar goes first: the classes are loaded, nothing stays on the phone
        String cleanup = Args.cleanupPath(argv);
        if (cleanup != null) {
            try {
                if (!new File(cleanup).delete()) {
                    warn("cleanup", null);
                }
            } catch (RuntimeException e) {
                warn("cleanup", e);
            }
        }
        Args args;
        try {
            args = Args.parse(argv, VERSION);
        } catch (Args.Invalid e) {
            out(e.line);
            exitNow(2);
            return;
        }
        int sdk = Build.VERSION.SDK_INT;
        String unsupported = args.unsupported(sdk);
        if (unsupported != null) {
            out(unsupported);
            exitNow(3);
            return;
        }
        Workarounds.apply();
        LocalServerSocket server;
        try {
            server = new LocalServerSocket(args.socket);
        } catch (IOException | RuntimeException e) {
            warn("socket", e);
            out("ERROR socket");
            exitNow(1);
            return;
        }
        final AtomicInteger state = new AtomicInteger(WAITING);
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(ACCEPT_TIMEOUT_MS);
            } catch (InterruptedException e) {
                return;
            }
            if (state.compareAndSet(WAITING, TIMED_OUT)) {
                out("ERROR timeout");
                exitNow(1);
            }
        }, "axross-audio-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        out("READY " + args.socket);
        LocalSocket client = null;
        try {
            while (client == null) {
                LocalSocket s = server.accept();
                int uid;
                try {
                    uid = s.getPeerCredentials().getUid();
                } catch (IOException | RuntimeException e) {
                    uid = -1;
                }
                if (uid == UID_ROOT || uid == UID_SHELL) {
                    client = s;
                } else {
                    // (an app on the phone: closed at once, the helper waits on)
                    warn("a peer that is not the shell was refused", null);
                    close(s);
                }
            }
        } catch (IOException | RuntimeException e) {
            warn("accept", e);
            out("ERROR socket");
            exitNow(1);
            return;
        }
        if (!state.compareAndSet(WAITING, ACCEPTED)) {
            // (the watchdog was first: it exits)
            close(client);
            return;
        }
        watchdog.interrupt();
        try {
            server.close();
        } catch (IOException e) {
            // (closed)
        }
        try {
            new Session(args, client, sdk).start();
        } catch (IOException | RuntimeException e) {
            warn("start", e);
            exitNow(1);
            return;
        }
        // The main thread runs the main looper (the audio policy's events
        // are posted to it); the session's end exits the process.
        try {
            Looper.loop();
        } catch (RuntimeException e) {
            warn("main looper", e);
        }
        try {
            new CountDownLatch(1).await();
        } catch (InterruptedException e) {
            exitNow(1);
        }
    }

    private static void close(LocalSocket s) {
        try {
            s.close();
        } catch (IOException e) {
            // (closed)
        }
    }

    /** One line on stdout, flushed (what the computer reads). */
    static synchronized void out(String line) {
        System.out.println(line);
        System.out.flush();
    }

    /**
     * A short line on stderr: what failed and the exception's class, never
     * its message (it may carry data).
     */
    static void warn(String what, Throwable t) {
        System.err.println("axross-adb-audio: " + what + (t == null ? "" : " (" + t.getClass().getSimpleName() + ")"));
        System.err.flush();
    }

    static void exitNow(int code) {
        System.out.flush();
        System.err.flush();
        System.exit(code);
    }
}
