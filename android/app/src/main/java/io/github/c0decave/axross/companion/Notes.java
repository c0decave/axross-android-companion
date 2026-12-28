package io.github.c0decave.axross.companion;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import io.github.c0decave.axross.companion.relay.ConsentRules;

/**
 * The notifications: the service's ("axross is connected"), a restore's
 * question, and the reminders while the companion is the default SMS app.
 * None of them shows a message's text, a number or a name.
 */
public final class Notes {
    static final String CHANNEL_CONNECTION = "connection";
    static final String CHANNEL_ASK = "ask";
    static final int ID_SERVICE = 1;
    static final int ID_RESTORE = 2;
    static final int ID_DEFAULT_APP = 3;
    /** Revision 3: screen sharing (ScreenService) and remote control (ControlService). */
    static final int ID_SCREEN = 4;
    static final int ID_CONTROL = 5;
    /** Review 4: each read of the clipboard by the computer is said on the phone. */
    static final int ID_CLIPBOARD_READ = 6;
    /** The authenticated channel's pairing question. */
    static final int ID_PAIR = 7;

    private Notes() {
    }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        NotificationChannel connection = new NotificationChannel(CHANNEL_CONNECTION,
                c.getString(R.string.channel_connection), NotificationManager.IMPORTANCE_LOW);
        connection.setShowBadge(false);
        nm.createNotificationChannel(connection);
        NotificationChannel ask = new NotificationChannel(CHANNEL_ASK,
                c.getString(R.string.channel_ask), NotificationManager.IMPORTANCE_HIGH);
        nm.createNotificationChannel(ask);
    }

    /**
     * Whether the service's notification can be seen: notifications are on for the app (Android 13+: the
     * permission too) and its connection channel is not blocked. The relay needs it: it is the phone's
     * statement of what runs, and carries Stop.
     */
    static boolean connectionShown(Context c) {
        boolean shown = Perms.notificationsShown(c);
        Integer importance = null;
        if (shown) {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            NotificationChannel ch = nm == null ? null : nm.getNotificationChannel(CHANNEL_CONNECTION);
            importance = ch == null ? null : ch.getImportance();
        }
        return ConsentRules.connectionShown(shown, importance);
    }

    /** "The computer read the clipboard" (each read; with Turn off). */
    static void clipboardRead(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        PendingIntent off = PendingIntent.getBroadcast(c, 12, OptOutReceiver.intent(c, OptIns.CLIPBOARD_READ),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CHANNEL_CONNECTION)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(c.getString(R.string.note_clipboard_read))
                .setContentIntent(openApp(c))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(null, c.getString(R.string.turn_off), off).build())
                .build();
        try {
            nm.notify(ID_CLIPBOARD_READ, n);
        } catch (SecurityException e) {
            L.w("the clipboard notice could not be shown", e);
        }
    }

    static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** The service's notification: waiting, or connected (with the client's name). */
    static Notification service(Context c, int sessions, String client) {
        return service(c, sessions, client, 0, 0, "");
    }

    /**
     * The same while the sealed adb relay may run: {@code relays} relay sessions, {@code streams} adb
     * connections open in them, {@code computer} the paired computer (its key's fingerprint: the phone
     * knows no name). With Stop (every relay ends, cleanly) and Turn off (the switch).
     */
    static Notification service(Context c, int sessions, String client, int relays, int streams, String computer) {
        String title = sessions > 0 ? c.getString(R.string.note_connected) : c.getString(R.string.note_waiting);
        String text = sessions > 0
                ? c.getResources().getQuantityString(R.plurals.note_sessions, sessions, sessions, client)
                : c.getString(R.string.note_waiting_text);
        if (relays > 0) {
            title = c.getString(R.string.note_relay_title, computer);
            text = c.getResources().getQuantityString(R.plurals.note_relay_text, streams, streams);
        }
        if (OptIns.on(c, OptIns.CLIPBOARD)) {
            // revision 3: visible while the computer may set the clipboard
            text = text + " · " + c.getString(R.string.note_clipboard_on);
        }
        Notification.Builder b = new Notification.Builder(c, CHANNEL_CONNECTION)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(openApp(c));
        if (relays > 0) {
            // (Android 14+ lets the user swipe a foreground service's notice away: the relay then goes on, and
            // the notice is posted again at once, so that the phone keeps saying so and Stop stays reachable)
            b.setDeleteIntent(PendingIntent.getBroadcast(c, 15, RelayStopReceiver.dismissedIntent(c),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            PendingIntent stop = PendingIntent.getBroadcast(c, 13, RelayStopReceiver.stopIntent(c),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent off = PendingIntent.getBroadcast(c, 14, OptOutReceiver.intent(c, OptIns.RELAY),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, c.getString(R.string.relay_stop), stop).build());
            b.addAction(new Notification.Action.Builder(null, c.getString(R.string.turn_off), off).build());
        }
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    static void restoreQuestion(Context c, long restoreId, int count) {
        Intent i = new Intent(c, RestoreActivity.class)
                .putExtra(RestoreActivity.EXTRA_RESTORE_ID, restoreId)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 1, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CHANNEL_ASK)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(c.getString(R.string.note_restore_title))
                .setContentText(c.getResources().getQuantityString(R.plurals.note_restore_text, count, count))
                .setCategory(Notification.CATEGORY_RECOMMENDATION)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build();
        notify(c, ID_RESTORE, n);
    }

    /** "axross wants to pair its key": the number is on the screen it opens, never here. */
    static void pairQuestion(Context c) {
        Intent i = new Intent(c, PairActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 7, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CHANNEL_ASK)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(c.getString(R.string.note_pair_title))
                .setContentText(c.getString(R.string.note_pair_text))
                .setCategory(Notification.CATEGORY_RECOMMENDATION)
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build();
        notify(c, ID_PAIR, n);
    }

    static void cancelPairQuestion(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.cancel(ID_PAIR);
        }
    }

    static void cancelRestoreQuestion(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.cancel(ID_RESTORE);
        }
    }

    /** "Make your messaging app the default again" (text: which situation). */
    static void giveDefaultBack(Context c, int textRes) {
        Intent i = new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, 2, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CHANNEL_ASK)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(c.getString(R.string.note_default_title))
                .setContentText(c.getString(textRes))
                .setStyle(new Notification.BigTextStyle().bigText(c.getString(textRes)))
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build();
        notify(c, ID_DEFAULT_APP, n);
    }

    private static void notify(Context c, int id, Notification n) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        try {
            nm.notify(id, n);
        } catch (SecurityException e) {
            // (POST_NOTIFICATIONS not granted)
            L.w("a notification could not be shown", e);
        }
    }
}
