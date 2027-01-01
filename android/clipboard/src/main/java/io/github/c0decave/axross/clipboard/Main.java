package io.github.c0decave.axross.clipboard;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * axross-adb-clipboard (docs/ADB-CLIPBOARD.md): started by the computer over
 * ADB, as the shell, while its Clipboard page needs it:
 *
 * <pre>
 * CLASSPATH=/data/local/tmp/axross-adb-clipboard-&lt;16 hex&gt;.jar app_process / io.github.c0decave.axross.clipboard.Main \
 *     version=&lt;v&gt; cleanup=&lt;the jar's path&gt;
 * </pre>
 *
 * It reads the clipboard when asked, says when it changes ({@code watch
 * on}), and sets text. It ends when its stdin ends. Nothing is written to a
 * file and nothing of a clip is logged.
 */
public final class Main {
    /** The helper's version: the companion's (gradle.properties; a unit test checks they agree). */
    public static final String VERSION = "0.6.0";
    /** Changes are told at most this often. */
    static final long QUIET_MS = 200;

    private static final Object OUT_LOCK = new Object();
    private static OutputStream out;
    private static Handler handler;
    private static volatile boolean watching;
    private static boolean told;

    private Main() {
    }

    public static void main(String[] argv) {
        out = new FileOutputStream(FileDescriptor.out);
        // (the stream carries clip bytes: nothing else of this process writes to it)
        PrintStream nowhere = new PrintStream(new OutputStream() {
            @Override
            public void write(int b) {
            }
        });
        System.setOut(nowhere);
        System.setErr(nowhere);
        Args args;
        try {
            args = Args.parse(argv, VERSION);
        } catch (Args.Invalid e) {
            delete(Args.cleanupPathOf(argv));
            line(Wire.MARK + e.line);
            System.exit(1);
            return;
        }
        delete(args.cleanup);
        if (Build.VERSION.SDK_INT < Args.MIN_SDK) {
            line(Wire.MARK + "ERROR android " + Build.VERSION.SDK_INT);
            System.exit(1);
            return;
        }
        final Phone phone;
        try {
            Looper.prepareMainLooper();
            phone = Phone.open();
            handler = new Handler(Looper.getMainLooper());
            phone.clipboard.addPrimaryClipChangedListener(Main::changed);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            line(Wire.MARK + "ERROR clipboard " + e.getClass().getSimpleName());
            System.exit(1);
            return;
        }
        line(Wire.MARK + "READY " + Args.PROTOCOL + " " + Build.VERSION.SDK_INT);
        Thread commands = new Thread(() -> {
            serve(phone, new FileInputStream(FileDescriptor.in));
            System.exit(0);
        }, "axross-clipboard-commands");
        commands.start();
        Looper.loop();
    }

    private static void changed() {
        if (!watching || told) {
            return;
        }
        // (main thread: one line for a burst of changes)
        told = true;
        handler.postDelayed(() -> {
            told = false;
            if (watching) {
                line(Wire.MARK + "EVENT changed");
            }
        }, QUIET_MS);
    }

    /** Commands until stdin ends. */
    private static void serve(Phone phone, InputStream in) {
        try {
            String text;
            while ((text = readLine(in)) != null) {
                Wire.Command c = Wire.parse(text);
                switch (c.kind) {
                    case Wire.GET:
                        get(phone, c.reveal);
                        break;
                    case Wire.SET_TEXT:
                        set(phone.clipboard, readExactly(in, c.length), c.secret);
                        break;
                    case Wire.WATCH:
                        watching = c.on;
                        line(Wire.MARK + "OK watch");
                        break;
                    case Wire.QUIT:
                        line(Wire.MARK + "BYE");
                        return;
                    default:
                        line(Wire.MARK + "ERROR command");
                        // (what follows a command not understood may be a
                        // clip's bytes: never read as commands)
                        return;
                }
            }
        } catch (IOException e) {
            // (the computer is gone: as the end)
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                return new String(b.toByteArray(), StandardCharsets.UTF_8);
            }
            if (b.size() > 64) {
                return "";
            }
            b.write(c);
        }
        return null;
    }

    private static byte[] readExactly(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int at = 0;
        while (at < n) {
            int k = in.read(b, at, n - at);
            if (k < 0) {
                throw new IOException("short");
            }
            at += k;
        }
        return b;
    }

    static boolean sensitive(ClipDescription d) {
        PersistableBundle x = d == null ? null : d.getExtras();
        return x != null && (x.getBoolean("android.content.extra.IS_SENSITIVE", false)
                || x.getBoolean("isSensitive", false));
    }

    private static void get(Phone phone, long reveal) {
        long stamp = 0;
        try {
            ClipData data = phone.clipboard.getPrimaryClip();
            if (data == null || data.getItemCount() == 0) {
                line(Wire.clip(0, "none"));
                return;
            }
            ClipDescription d = data.getDescription();
            stamp = d == null ? 0 : Math.max(0, d.getTimestamp());
            if (sensitive(d) && reveal != stamp) {
                line(Wire.clip(stamp, "sensitive"));
                return;
            }
            ClipData.Item item = data.getItemAt(0);
            android.net.Uri uri = item.getUri();
            String mime = null;
            boolean files = false;
            for (int i = 0; d != null && i < d.getMimeTypeCount(); i++) {
                String m = d.getMimeType(i);
                if (m != null && m.startsWith("image/")) {
                    mime = m;
                } else if (m != null && !m.startsWith("text/")) {
                    files = true;
                }
            }
            if (uri != null && mime != null) {
                image(phone, stamp, uri);
                return;
            }
            CharSequence t = item.getText();
            if (t != null) {
                if (t.length() > ClipRules.MAX_TEXT_BYTES) {
                    line(Wire.clip(stamp, "toobig text"));
                    return;
                }
                byte[] bytes = t.toString().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > ClipRules.MAX_TEXT_BYTES) {
                    line(Wire.clip(stamp, "toobig text"));
                    return;
                }
                String also = ClipRules.also(item.getHtmlText() != null, uri != null, data.getItemCount());
                answer(Wire.text(stamp, also, bytes.length), bytes);
                return;
            }
            if (uri != null) {
                line(Wire.clip(stamp, files ? "other files" : "other uri"));
                return;
            }
            line(Wire.clip(stamp, item.getIntent() != null ? "other intent" : "none"));
        } catch (RuntimeException e) {
            line(Wire.clip(stamp, "unreadable"));
        }
    }

    private static void image(Phone phone, long stamp, android.net.Uri uri) {
        if (!"content".equals(uri.getScheme()) || ClipRules.refused(uri.getAuthority())) {
            line(Wire.clip(stamp, "other refused"));
            return;
        }
        byte[] bytes = phone.read(uri, ClipRules.MAX_IMAGE_BYTES);
        if (bytes == null) {
            line(Wire.clip(stamp, "unreadable"));
            return;
        }
        if (bytes.length > ClipRules.MAX_IMAGE_BYTES) {
            line(Wire.clip(stamp, "toobig image"));
            return;
        }
        String mime = ClipRules.sniff(bytes);
        if (mime == null) {
            line(Wire.clip(stamp, "unreadable"));
            return;
        }
        answer(Wire.image(stamp, mime, bytes.length), bytes);
    }

    private static void set(ClipboardManager cm, byte[] utf8, boolean secret) {
        try {
            String s = new String(utf8, StandardCharsets.UTF_8);
            if (!ClipRules.textFits(s)) {
                line(Wire.MARK + "ERROR set TooLarge");
                return;
            }
            ClipData clip = ClipData.newPlainText("axross", s);
            if (secret) {
                PersistableBundle x = new PersistableBundle();
                x.putBoolean("android.content.extra.IS_SENSITIVE", true);
                clip.getDescription().setExtras(x);
            }
            cm.setPrimaryClip(clip);
            line(Wire.MARK + "OK set");
        } catch (RuntimeException e) {
            line(Wire.MARK + "ERROR set " + e.getClass().getSimpleName());
        }
    }

    private static void line(String s) {
        answer(s, null);
    }

    /** A line, and the bytes it announces, in one piece. */
    private static void answer(String head, byte[] payload) {
        synchronized (OUT_LOCK) {
            try {
                out.write((head + "\n").getBytes(StandardCharsets.UTF_8));
                if (payload != null) {
                    out.write(payload);
                }
                out.flush();
            } catch (IOException e) {
                System.exit(0);
            }
        }
    }

    private static void delete(String path) {
        if (path != null) {
            // (the computer deletes it again at the end)
            new File(path).delete();
        }
    }
}
