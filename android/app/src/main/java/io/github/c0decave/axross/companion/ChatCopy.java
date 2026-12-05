package io.github.c0decave.axross.companion;

import android.app.Notification;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.service.notification.StatusBarNotification;
import io.github.c0decave.axross.companion.protocol.ChatStore;
import io.github.c0decave.axross.companion.protocol.OneTimeCodes;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Revision 5: the kept copy of chat messages (switch {@code chat_copy}, off
 * by default). From the moment the switch is on, the messages the SMS apps
 * (Google Messages, Samsung Messages) show in their notifications - RCS
 * chats among them, which no other app can read from their database - are
 * kept on the phone, encrypted with an AES-256-GCM key held in the Android
 * keystore, in the app's no-backup folder; at most
 * {@link ChatStore#MAX_MESSAGES}, none older than {@link ChatStore#KEEP_DAYS}
 * days (pruned whenever they are read or served, not only when a new one
 * comes). Turning the switch off deletes them, as does the app's "Delete
 * the kept chat messages" and {@code chats.clear}. Nothing of them is
 * logged.
 *
 * <p>One-time codes are not kept (buddy 0.2.0 privacy review I2): on
 * Android 15 and later, no message of a notification Android marks as
 * sensitive ({@code Ranking#hasSensitiveContent}, MessengerListener);
 * below that (or when Android's ranking can't be read), no message that
 * looks like one ({@link OneTimeCodes}: a 4-8 digit code next to a word
 * like code, OTP, PIN or password).
 */
final class ChatCopy {
    private static final String KEY_ALIAS = "axross-chat-copy";
    private static final String FILE = "chat_copy.bin";
    private static final int VERSION = 1;
    private static final int IV_BYTES = 12;
    /** The stored form is never read beyond this (a damaged file is not followed). */
    private static final int MAX_FILE = 16 * 1024 * 1024;

    /** One thread for reading, keeping and writing: never the main thread. */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "chat-copy");
        t.setDaemon(true);
        return t;
    });

    private static ChatStore store;

    private ChatCopy() {
    }

    private static File file(Context c) {
        return new File(c.getApplicationContext().getNoBackupFilesDir(), FILE);
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        KeyStore.Entry e = ks.getEntry(KEY_ALIAS, null);
        if (e instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) e).getSecretKey();
        }
        if (!create) {
            return null;
        }
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return g.generateKey();
    }

    /** The store, read from disk once (an unreadable file: an empty store, the file gone). */
    private static ChatStore load(Context c) {
        if (store != null) {
            return store;
        }
        File f = file(c);
        ChatStore s = null;
        if (f.isFile() && f.length() > 1 + IV_BYTES && f.length() <= MAX_FILE) {
            try (InputStream in = new FileInputStream(f)) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0 && b.size() <= MAX_FILE) {
                    b.write(buf, 0, n);
                }
                byte[] all = b.toByteArray();
                SecretKey k = key(false);
                if (k != null && all[0] == VERSION) {
                    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(128, all, 1, IV_BYTES));
                    byte[] plain = cipher.doFinal(all, 1 + IV_BYTES, all.length - 1 - IV_BYTES);
                    s = ChatStore.fromJson(new String(plain, StandardCharsets.UTF_8), System.currentTimeMillis());
                }
            } catch (Exception e) {
                // (the key gone - a restore, a cleared keystore - or the file damaged)
                L.w("the kept chat messages could not be read: starting empty", e);
            }
        }
        if (s == null) {
            s = new ChatStore();
            f.delete();
        }
        store = s;
        return s;
    }

    private static void save(Context c, ChatStore s) {
        File f = file(c);
        File tmp = new File(f.getPath() + ".tmp");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            byte[] iv = cipher.getIV();
            byte[] sealed = cipher.doFinal(s.toJson().getBytes(StandardCharsets.UTF_8));
            if (iv == null || iv.length != IV_BYTES) {
                throw new IOException("unexpected IV");
            }
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(VERSION);
                out.write(iv);
                out.write(sealed);
                out.getFD().sync();
            }
            if (!tmp.renameTo(f)) {
                throw new IOException("rename failed");
            }
        } catch (Exception e) {
            tmp.delete();
            L.w("the kept chat messages could not be written", e);
        }
    }

    /** Whether an app's notification is kept: the switch on, an SMS app. */
    static boolean wanted(Context c, String pkg) {
        return OptIns.on(c, OptIns.CHAT_COPY) && ChatStore.APPS.contains(pkg);
    }

    /**
     * A notification of an SMS app: its messages kept (MessagingStyle only:
     * a chat's notification - not the app's other notifications).
     * {@code sensitive}: true, Android 15+ marked it as sensitive content
     * (a one-time code): nothing of it is kept; null, Android said nothing
     * (below 15, or its ranking unreadable): each message that looks like
     * a one-time code ({@link OneTimeCodes}) is left out.
     */
    static void capture(Context c, StatusBarNotification sbn, Boolean sensitive) {
        if (sbn == null || Boolean.TRUE.equals(sensitive) || !wanted(c, sbn.getPackageName())) {
            return;
        }
        final boolean guess = sensitive == null;
        Notification n = sbn.getNotification();
        if (n == null || n.extras == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return;
        }
        Bundle x = n.extras;
        Parcelable[] messages = x.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages == null || messages.length == 0) {
            return;
        }
        CharSequence title = x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        if (title == null) {
            title = x.getCharSequence(Notification.EXTRA_TITLE);
        }
        boolean group = Build.VERSION.SDK_INT >= 28 && x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false);
        String conversationId = null;
        if (Build.VERSION.SDK_INT >= 29) {
            conversationId = n.getShortcutId();
        }
        if (conversationId == null) {
            conversationId = title == null ? sbn.getTag() + "#" + sbn.getId() : title.toString();
        }
        final String app = sbn.getPackageName();
        final String id = conversationId;
        final String t = title == null ? "" : title.toString();
        final Object[][] rows = new Object[messages.length][];
        for (int i = 0; i < messages.length; i++) {
            if (!(messages[i] instanceof Bundle)) {
                continue;
            }
            Bundle m = (Bundle) messages[i];
            CharSequence text = m.getCharSequence("text");
            if (guess && OneTimeCodes.looksLikeOne(text)) {
                // (below Android 15 nothing marks a one-time code: the
                // heuristic keeps it out)
                continue;
            }
            long when = m.getLong("time", 0);
            CharSequence sender = m.getCharSequence("sender");
            if (sender == null && Build.VERSION.SDK_INT >= 28) {
                Parcelable p = m.getParcelable("sender_person");
                if (p instanceof android.app.Person) {
                    sender = ((android.app.Person) p).getName();
                    if (sender == null) {
                        sender = "";
                    }
                }
            }
            // (no sender at all: the phone's own user - MessagingStyle's rule)
            rows[i] = new Object[] {text == null ? null : text.toString(), when,
                    sender == null ? null : sender.toString()};
        }
        final Context app0 = c.getApplicationContext();
        IO.execute(() -> {
            if (!OptIns.on(app0, OptIns.CHAT_COPY)) {
                return;
            }
            ChatStore s = load(app0);
            String conv = s.conversation(app, id);
            long now = System.currentTimeMillis();
            boolean added = false;
            for (Object[] r : rows) {
                if (r != null && s.add(app, conv, t, (String) r[2], (String) r[0], (Long) r[1], group, now)) {
                    added = true;
                }
            }
            boolean pruned = s.takePruned();
            if (added || pruned) {
                save(app0, s);
            }
        });
    }

    /**
     * chats.list: a page (read on the store's own thread). What grew too
     * old is pruned first and the file written without it.
     */
    static Map<String, Object> page(Context c, int limit, long before) throws Exception {
        final Context app = c.getApplicationContext();
        return IO.submit(() -> {
            ChatStore s = load(app);
            Map<String, Object> page = s.page(limit, before, System.currentTimeMillis());
            if (s.takePruned()) {
                save(app, s);
            }
            return page;
        }).get();
    }

    /** How many are kept (0 with the switch off). */
    static long kept(Context c) {
        if (!OptIns.on(c, OptIns.CHAT_COPY)) {
            return 0;
        }
        final Context app = c.getApplicationContext();
        try {
            return IO.submit(() -> {
                ChatStore s = load(app);
                long n = s.kept(System.currentTimeMillis());
                if (s.takePruned()) {
                    save(app, s);
                }
                return n;
            }).get();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Everything kept is deleted: the switch off, the app's button, chats.clear. */
    static void clear(Context c) {
        final Context app = c.getApplicationContext();
        IO.execute(() -> {
            if (store != null) {
                store.clear();
            }
            store = null;
            file(app).delete();
            new File(file(app).getPath() + ".tmp").delete();
            try {
                KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                ks.load(null);
                ks.deleteEntry(KEY_ALIAS);
            } catch (Exception e) {
                L.w("the chat copy's key could not be deleted", e);
            }
        });
    }
}
