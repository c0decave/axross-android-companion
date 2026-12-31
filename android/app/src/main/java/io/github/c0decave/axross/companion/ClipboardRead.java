package io.github.c0decave.axross.companion;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.Uri;
import io.github.c0decave.axross.companion.protocol.ClipSource;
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

        /** A picture over the limit asked for (nothing of it kept). */
        boolean tooLarge;
        /** The text was cut at {@link #MAX_TEXT}. */
        boolean truncated;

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

    /**
     * One read asked for: its own latch and result, so a worker that comes
     * back late (a slow provider) can only answer the read it was started
     * for - never a later one (buddy review 5, N5-L5).
     */
    private static final class Pending {
        final CountDownLatch latch = new CountDownLatch(1);
        Clip result;
        final int maxImage;

        Pending(int maxImage) {
            this.maxImage = maxImage;
        }
    }

    private static final Object LOCK = new Object();
    private static Pending waiting;
    /** The worker reading a clip now (a stuck provider keeps it busy). */
    private static Thread reader;

    private ClipboardRead() {
    }

    /** Waits up to {@code ms} for the activity's read (one at a time). */
    static Clip await(long ms, int maxImage) throws RequestException, InterruptedException {
        Pending mine = new Pending(maxImage);
        synchronized (LOCK) {
            if (waiting != null) {
                throw new RequestException(ErrorCode.BUSY, "the clipboard is being read already");
            }
            if (reader != null && reader.isAlive()) {
                // (no pile of threads behind one slow app)
                throw new RequestException(ErrorCode.BUSY, "an earlier read still waits for a slow app");
            }
            waiting = mine;
        }
        try {
            if (!mine.latch.await(ms, TimeUnit.MILLISECONDS)) {
                throw new RequestException(ErrorCode.UNAVAILABLE,
                        "the clipboard could not be read (start ClipboardReadActivity from the shell; the phone must be unlocked)");
            }
            synchronized (LOCK) {
                return mine.result;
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
        synchronized (LOCK) {
            // (one worker at a time, checked and set under one lock)
            final Pending forRead = waiting;
            if (forRead == null || (reader != null && reader.isAlive())) {
                return;
            }
            Thread t = new Thread(() -> {
                Clip clip = read(app, data, forRead.maxImage);
                synchronized (LOCK) {
                    // (only the read it was started for; given up: dropped)
                    if (waiting == forRead) {
                        forRead.result = clip;
                        forRead.latch.countDown();
                    }
                }
            }, "axross-clipboard-read");
            t.setDaemon(true);
            reader = t;
            t.start();
        }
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

    /** The authorities a clip's URI is never opened from ({@link ClipSource}: private data, the companion's own). */
    static boolean refused(Uri uri) {
        return ClipSource.refused(uri.getAuthority());
    }

    private static Clip read(Context c, ClipData data, int maxImage) {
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
                    byte[] b = bytes(c, uri, maxImage);
                    if (b != null && b.length > maxImage) {
                        Clip large = new Clip(null, null, null);
                        large.tooLarge = true;
                        return large;
                    }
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
        Clip clip = new Clip(s, null, null);
        clip.truncated = t.length() > MAX_TEXT;
        return clip;
    }

    /**
     * An image's bytes - more than {@code max} of them only as far as to
     * tell so - or null. At the
     * deadline the stream is closed from a timer, so a read() blocked in a
     * slow provider ends too (N5-L5).
     */
    private static byte[] bytes(Context c, Uri uri, int max) {
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            Thread timer = new Thread(() -> {
                try {
                    Thread.sleep(READ_MS);
                } catch (InterruptedException e) {
                    return;
                }
                try {
                    in.close();
                } catch (Exception ignored) {
                    // (closed already)
                }
            }, "axross-clipboard-deadline");
            timer.setDaemon(true);
            timer.start();
            try {
                return readAll(in, max);
            } finally {
                timer.interrupt();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readAll(InputStream in, int max) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        long until = android.os.SystemClock.elapsedRealtime() + READ_MS;
        while ((n = in.read(buf)) > 0) {
            if (android.os.SystemClock.elapsedRealtime() > until) {
                return null;
            }
            out.write(buf, 0, n);
            if (out.size() > max) {
                break;
            }
        }
        return out.toByteArray();
    }
}
