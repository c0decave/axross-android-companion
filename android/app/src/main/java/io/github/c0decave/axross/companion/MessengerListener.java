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
    private static final Map<String, StatusBarNotification> KEPT = new LinkedHashMap<>();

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

    /** The switch went off (or the listener away): nothing is kept. */
    static void forgetAll() {
        synchronized (KEPT) {
            KEPT.clear();
        }
    }

    private boolean on(String pkg) {
        return OptIns.on(this, OptIns.NOTIFICATIONS) && Messenger.mirrored(pkg, OptIns.mirrored(this));
    }

    private static String nameOf(StatusBarNotification sbn) {
        return Messenger.name("notification", sbn.getKey());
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

    private static Map<String, Object> entry(String key, StatusBarNotification sbn) {
        Bundle x = sbn.getNotification().extras;
        CharSequence title = x == null ? null : x.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = x == null ? null : x.getCharSequence(Notification.EXTRA_TEXT);
        return Messenger.posted(key, sbn.getPackageName(), title, text, sbn.getPostTime(),
                replyAction(sbn.getNotification()) != null);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || !on(sbn.getPackageName())) {
            return;
        }
        String key = nameOf(sbn);
        synchronized (KEPT) {
            KEPT.remove(key);
            KEPT.put(key, sbn);
            while (KEPT.size() > Messenger.MAX_KEPT) {
                KEPT.remove(KEPT.keySet().iterator().next());
            }
        }
        CompanionService cs = CompanionService.get();
        if (cs != null) {
            cs.backend().broadcast("notification.posted", entry(key, sbn));
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null) {
            return;
        }
        String key = nameOf(sbn);
        boolean had;
        synchronized (KEPT) {
            had = KEPT.remove(key) != null;
        }
        CompanionService cs = CompanionService.get();
        if (had && cs != null) {
            cs.backend().broadcast("notification.removed", Json.obj("key", key));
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
            for (Map.Entry<String, StatusBarNotification> e : KEPT.entrySet()) {
                if (l.on(e.getValue().getPackageName())) {
                    out.add(entry(e.getKey(), e.getValue()));
                }
            }
        }
        return Json.obj("notifications", out);
    }

    private static StatusBarNotification kept(MessengerListener l, String key) throws RequestException {
        StatusBarNotification sbn;
        synchronized (KEPT) {
            sbn = KEPT.get(key);
        }
        if (sbn == null || !l.on(sbn.getPackageName())) {
            throw new RequestException(ErrorCode.NOT_FOUND, "no such notification (gone, or not mirrored)");
        }
        return sbn;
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
        PendingIntent pi = kept(l, key).getNotification().contentIntent;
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
        Notification n = kept(l, key).getNotification();
        Notification.Action a = replyAction(n);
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
