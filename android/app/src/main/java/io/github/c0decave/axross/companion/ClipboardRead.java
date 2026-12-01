package io.github.c0decave.axross.companion;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.Uri;
import io.github.c0decave.axross.companion.protocol.ErrorCode;
import io.github.c0decave.axross.companion.protocol.Messenger;
import io.github.c0decave.axross.companion.protocol.RequestException;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Revision 4 (clipboard.get): Android 10+ lets only the app in front (or
 * the keyboard) read the clipboard. The call waits here; the shell starts
 * {@link ClipboardReadActivity} (a translucent window, DUMP-guarded like
 * ShellStartActivity), which reads the clip once it has the focus, hands
 * it over and finishes. Nothing of it is kept or logged.
 */
final class ClipboardRead {
    /** What was read: text, or an image's bytes and type, or nothing. */
    static final class Clip {
        final String text;
        final byte[] image;
        final String mime;
        /** Marked sensitive on the phone: its content is not taken at all. */
        final boolean sensitive;

        Clip(String text, byte[] image, String mime) {
            this(text, image, mime, false);
        }

        Clip(String text, byte[] image, String mime, boolean sensitive) {
            this.text = text;
            this.image = image;
            this.mime = mime;
            this.sensitive = sensitive;
        }
    }

    /** The longest text sent (UTF-16 units). */
    static final int MAX_TEXT = 100_000;
    /** Reading a picture's bytes may take this long (a slow provider). */
    static final long READ_MS = 3_000;

    private static final Object LOCK = new Object();
    private static CountDownLatch waiting;
    private static Clip result;

    private ClipboardRead() {
    }

    /** Waits up to {@code ms} for the activity's read (one at a time). */
    static Clip await(long ms) throws RequestException, InterruptedException {
        CountDownLatch mine = new CountDownLatch(1);
        synchronized (LOCK) {
            if (waiting != null) {
                throw new RequestException(ErrorCode.BUSY, "the clipboard is being read already");
            }
            waiting = mine;
            result = null;
        }
        try {
            if (!mine.await(ms, TimeUnit.MILLISECONDS)) {
                throw new RequestException(ErrorCode.UNAVAILABLE,
                        "the clipboard could not be read (start ClipboardReadActivity from the shell; the phone must be unlocked)");
            }
            synchronized (LOCK) {
                return result;
            }
        } finally {
            synchronized (LOCK) {
                if (waiting == mine) {
                    waiting = null;
                }
            }
        }
    }

    /** Whether a read is awaited (the activity reads nothing otherwise). */
    static boolean awaited() {
        synchronized (LOCK) {
            return waiting != null;
        }
    }

    /**
     * Called by the activity with the focus: the clip is taken there (only
     * the app in front may), its content read on a worker with a deadline
     * (a slow provider never holds the main thread: review 4, N4-L3), and
     * handed over.
     */
    static void deliver(Context c) {
        ClipboardManager cm = c.getSystemService(ClipboardManager.class);
        ClipData data = cm == null ? null : cm.getPrimaryClip();
        Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            Clip clip = read(app, data);
            synchronized (LOCK) {
                if (waiting != null) {
                    result = clip;
                    waiting.countDown();
                }
            }
        }, "axross-clipboard-read");
        t.setDaemon(true);
        t.start();
    }

    /** Whether the phone marks the clip sensitive (a password manager's copy). */
    static boolean sensitive(ClipDescription d) {
        if (d == null) {
            return false;
        }
        android.os.PersistableBundle x = d.getExtras();
        if (x == null) {
            return false;
        }
        // Android 13's EXTRA_IS_SENSITIVE, and the same key older apps set
        // by hand; some keyboards' own flag
        return x.getBoolean("android.content.extra.IS_SENSITIVE", false)
                || x.getBoolean("isSensitive", false);
    }

    /** The authorities a clip's URI is never opened from (private data, the companion's own). */
    static boolean refused(Uri uri) {
        String a = uri.getAuthority();
        if (a == null) {
            return true;
        }
        return a.startsWith("io.github.c0decave.axross.companion")
                || a.equals("sms") || a.equals("mms") || a.equals("mms-sms")
                || a.equals("com.android.contacts") || a.equals("contacts")
                || a.equals("call_log") || a.startsWith("telephony");
    }

    private static Clip read(Context c, ClipData data) {
        if (data == null || data.getItemCount() == 0) {
            return new Clip(null, null, null);
        }
        ClipDescription d = data.getDescription();
        if (sensitive(d)) {
            return new Clip(null, null, null, true);
        }
        ClipData.Item item = data.getItemAt(0);
        Uri uri = item.getUri();
        if (uri != null) {
            // a picture by a content URI only, from an app's provider, at
            // most 8 MiB - else nothing (never the URI as text: J4-1)
            if (!"content".equals(uri.getScheme()) || refused(uri) || d == null) {
                return new Clip(null, null, null);
            }
            for (int i = 0; i < d.getMimeTypeCount(); i++) {
                String mime = d.getMimeType(i);
                if (mime != null && mime.startsWith("image/")) {
                    byte[] b = bytes(c, uri);
                    return b == null ? new Clip(null, null, null) : new Clip(null, b, mime);
                }
            }
            return new Clip(null, null, null);
        }
        CharSequence t = item.getText();
        if (t == null) {
            return new Clip(null, null, null);
        }
        String s = t.length() > MAX_TEXT ? Messenger.cut(t, MAX_TEXT) : t.toString();
        return new Clip(s, null, null);
    }

    /** An image's bytes (at most Messenger.MAX_CLIP_IMAGE), or null. */
    private static byte[] bytes(Context c, Uri uri) {
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            long until = android.os.SystemClock.elapsedRealtime() + READ_MS;
            while ((n = in.read(buf)) > 0) {
                if (android.os.SystemClock.elapsedRealtime() > until) {
                    return null;
                }
                if (out.size() + n > Messenger.MAX_CLIP_IMAGE) {
                    return null;
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }
}
