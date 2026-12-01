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

        Clip(String text, byte[] image, String mime) {
            this.text = text;
            this.image = image;
            this.mime = mime;
        }
    }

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

    /** Called by the activity with the focus: reads the clip and hands it over. */
    static void deliver(Context c) {
        Clip clip = read(c);
        synchronized (LOCK) {
            if (waiting != null) {
                result = clip;
                waiting.countDown();
            }
        }
    }

    private static Clip read(Context c) {
        ClipboardManager cm = c.getSystemService(ClipboardManager.class);
        ClipData data = cm == null ? null : cm.getPrimaryClip();
        if (data == null || data.getItemCount() == 0) {
            return new Clip(null, null, null);
        }
        ClipData.Item item = data.getItemAt(0);
        Uri uri = item.getUri();
        ClipDescription d = data.getDescription();
        if (uri != null && d != null) {
            for (int i = 0; i < d.getMimeTypeCount(); i++) {
                String mime = d.getMimeType(i);
                if (mime != null && mime.startsWith("image/")) {
                    byte[] b = bytes(c, uri);
                    if (b != null) {
                        return new Clip(null, b, mime);
                    }
                }
            }
        }
        CharSequence t = item.coerceToText(c);
        return new Clip(t == null ? null : t.toString(), null, null);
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
            while ((n = in.read(buf)) > 0) {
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
