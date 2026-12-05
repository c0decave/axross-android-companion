package io.github.c0decave.axross.companion;

import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import io.github.c0decave.axross.companion.protocol.ErrorCode;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Messenger;
import io.github.c0decave.axross.companion.protocol.RequestException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Revision 4: the notification mirror. Android binds it only once the
 * phone's user has given the companion notification access in Settings;
 * on top of that the "notifications" switch must be on, and only the apps
 * the user ticked in the app are mirrored. A mirrored notification is its
 * app, title and text as Android gives them to a listener - kept in memory
 * only (at most Messenger.MAX_KEPT), never written or logged, gone when the
 * switch goes off. The computer knows it by an opaque name (a hash): the
 * notification's own key can carry a phone number.
 */
public final class MessengerListener extends NotificationListenerService {
    private static volatile MessengerListener instance;

    /**
     * What is kept of a mirrored notification: its app, title and text (cut),
     * when, and its own two actions - never the whole notification, its
     * history, pictures or extras (review 4, J4-3).
     */
    private static final class Kept {
        final String pkg;
        final String title;
        final String text;
        final long when;
        final PendingIntent open;
        final Notification.Action reply;

        Kept(String pkg, String title, String text, long when, PendingIntent open, Notification.Action reply) {
            this.pkg = pkg;
            this.title = title;
            this.text = text;
            this.when = when;
            this.open = open;
            this.reply = reply;
        }
    }

    private static final Map<String, Kept> KEPT = new LinkedHashMap<>();

    /**
     * The key notifications are named by for the computer: random per run
     * of the companion, so a name can't be traced back to a phone number by
     * trying them all (an HMAC, not a plain hash: review 4, J4-4).
     */
    private static final byte[] NAME_KEY = new byte[32];

    static {
        new java.security.SecureRandom().nextBytes(NAME_KEY);
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) {
            instance = null;
        }
        forgetAll();
        super.onListenerDisconnected();
    }

    /** Whether Android has bound the listener (notification access given). */
    static boolean connected() {
        return instance != null;
    }

    /** The switch went off (or the listener away): nothing is kept. */
    static void forgetAll() {
        synchronized (KEPT) {
            KEPT.clear();
        }
    }

    /** An app was unticked: its notifications are forgotten at once (J4-2). */
    static void forgetPackage(String pkg) {
        synchronized (KEPT) {
            KEPT.values().removeIf(k -> k.pkg.equals(pkg));
        }
    }

    private boolean on(String pkg) {
        return OptIns.on(this, OptIns.NOTIFICATIONS) && Messenger.mirrored(pkg, OptIns.mirrored(this));
    }

    private static String nameOf(StatusBarNotification sbn) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(NAME_KEY, "HmacSHA256"));
            byte[] h = mac.doFinal(sbn.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                sb.append(String.format("%02x", h[i] & 0xff));
            }
            return sb.toString();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RemoteInput replyInput(Notification.Action a) {
        RemoteInput[] r = a.getRemoteInputs();
        if (r == null) {
            return null;
        }
        for (RemoteInput i : r) {
            if (i.getAllowFreeFormInput()) {
                return i;
            }
        }
        return null;
    }

    private static Notification.Action replyAction(Notification n) {
        if (n.actions == null) {
            return null;
        }
        for (Notification.Action a : n.actions) {
            if (a != null && a.actionIntent != null && replyInput(a) != null) {
                return a;
            }
        }
        return null;
    }

    private static Map<String, Object> entry(String key, Kept k) {
        return Messenger.posted(key, k.pkg, k.title, k.text, k.when, k.reply != null);
    }

    /** Someone at the computer is listening (else nothing is kept: J4-2). */
    private static boolean listened() {
        CompanionService cs = CompanionService.get();
        return cs != null && cs.backend().anySubscribed("notification.posted");
    }

    /**
     * Android 15 and later mark notifications with sensitive content (one-
     * time codes) in their ranking (buddy 0.2.0 privacy review I2). Null
     * when Android says nothing - below 15, or the ranking can't be read:
     * ChatCopy's heuristic decides then.
     *
     * <p>{@code Ranking#hasSensitiveContent} is not in the public SDK the
     * app compiles against (a flagged/system API), so it is looked up by
     * reflection on Android 15+ only; where the platform hides or lacks it
     * the answer is null and the heuristic decides - never "not sensitive".
     */
    private Boolean sensitive(StatusBarNotification sbn) {
        if (Build.VERSION.SDK_INT < 35) {
            return null;
        }
        try {
            RankingMap map = getCurrentRanking();
            Ranking r = new Ranking();
            if (map == null || !map.getRanking(sbn.getKey(), r)) {
                return null;
            }
            Object v = Ranking.class.getMethod("hasSensitiveContent").invoke(r);
            return v instanceof Boolean ? (Boolean) v : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) {
            return;
        }
        // revision 5: the SMS apps' chats kept (their own switch; whether a
        // computer listens or not - that is the point of it); never what
        // Android marks as sensitive (one-time codes)
        ChatCopy.capture(this, sbn, ChatCopy.wanted(this, sbn.getPackageName()) ? sensitive(sbn) : null);
        // (the check, the keeping and the event under one lock with the
        // switch's forgetAll: nothing is kept or sent once it is off - J4-5)
        synchronized (KEPT) {
            if (!on(sbn.getPackageName()) || !listened()) {
                return;
            }
            Notification n = sbn.getNotification();
            Bundle x = n.extras;
            CharSequence title = x == null ? null : x.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence text = x == null ? null : x.getCharSequence(Notification.EXTRA_TEXT);
            Kept k = new Kept(sbn.getPackageName(), Messenger.cut(title, Messenger.MAX_TITLE),
                    Messenger.cut(text, Messenger.MAX_TEXT), sbn.getPostTime(), n.contentIntent, replyAction(n));
            String key = nameOf(sbn);
            KEPT.remove(key);
            KEPT.put(key, k);
            while (KEPT.size() > Messenger.MAX_KEPT) {
                KEPT.remove(KEPT.keySet().iterator().next());
            }
            CompanionService cs = CompanionService.get();
            if (cs != null) {
                cs.backend().broadcast("notification.posted", entry(key, k));
            }
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) {
            return;
        }
        String key = nameOf(sbn);
        synchronized (KEPT) {
            boolean had = KEPT.remove(key) != null;
            CompanionService cs = CompanionService.get();
            if (had && cs != null) {
                cs.backend().broadcast("notification.removed", Json.obj("key", key));
            }
        }
    }

    private static MessengerListener require() throws RequestException {
        MessengerListener l = instance;
        if (l == null) {
            throw new RequestException(ErrorCode.SERVICE_DISABLED, "notification access is not given to the companion",
                    Json.obj("service", "notifications"));
        }
        return l;
    }

    /** notifications.list: the mirrored notifications there now. */
    static Map<String, Object> list() throws RequestException {
        MessengerListener l = require();
        List<Object> out = new ArrayList<>();
        synchronized (KEPT) {
            for (Map.Entry<String, Kept> e : KEPT.entrySet()) {
                if (l.on(e.getValue().pkg)) {
                    out.add(entry(e.getKey(), e.getValue()));
                }
            }
        }
        return Json.obj("notifications", out);
    }

    private static Kept kept(MessengerListener l, String key) throws RequestException {
        Kept k;
        synchronized (KEPT) {
            k = KEPT.get(key);
        }
        if (k == null || !l.on(k.pkg)) {
            throw new RequestException(ErrorCode.NOT_FOUND, "no such notification (gone, or not mirrored)");
        }
        return k;
    }

    private static Bundle allowStart() {
        if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions o = ActivityOptions.makeBasic();
            o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            return o.toBundle();
        }
        return null;
    }

    /** notification.open: the app's own action for the notification (its chat). */
    static void open(String key) throws RequestException {
        MessengerListener l = require();
        PendingIntent pi = kept(l, key).open;
        if (pi == null) {
            throw new RequestException(ErrorCode.UNAVAILABLE, "the notification opens nothing");
        }
        try {
            pi.send(l, 0, null, null, null, null, allowStart());
        } catch (PendingIntent.CanceledException e) {
            throw new RequestException(ErrorCode.UNAVAILABLE, "the app no longer takes it");
        }
    }

    /** notification.reply: the text into the notification's own quick reply. */
    static void reply(String key, String text) throws RequestException {
        MessengerListener l = require();
        Notification.Action a = kept(l, key).reply;
        if (a == null) {
            throw new RequestException(ErrorCode.UNAVAILABLE, "the app offers no quick reply here");
        }
        RemoteInput in = replyInput(a);
        Intent fill = new Intent();
        Bundle results = new Bundle();
        results.putCharSequence(in.getResultKey(), text);
        RemoteInput.addResultsToIntent(new RemoteInput[] {in}, fill, results);
        try {
            a.actionIntent.send(l, 0, fill, null, null, null, allowStart());
        } catch (PendingIntent.CanceledException e) {
            throw new RequestException(ErrorCode.UNAVAILABLE, "the app no longer takes it");
        }
    }
}
