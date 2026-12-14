package io.github.c0decave.axross.companion;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import io.github.c0decave.axross.companion.protocol.OptOut;

/**
 * "Turn off" in the app's notifications (remote control, "the computer
 * read the clipboard"): the switch goes off (and what it allowed stops).
 * It only ever turns a switch off. Not exported: only the
 * app's own PendingIntents reach it.
 */
public final class OptOutReceiver extends BroadcastReceiver {
    static final String EXTRA_OPTIN = "optin";

    @Override
    public void onReceive(Context context, Intent intent) {
        String name = intent == null ? null : intent.getStringExtra(EXTRA_OPTIN);
        // (every switch a notification offers "Turn off" for: OptOut, JVM-tested)
        if (!OptOut.takes(name)) {
            return;
        }
        OptIns.set(context, name, false);
        if (OptIns.CLIPBOARD_READ.equals(name)) {
            // (its notice has done its work: gone with the switch)
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.cancel(Notes.ID_CLIPBOARD_READ);
            }
        }
    }

    static Intent intent(Context c, String optin) {
        return new Intent(c, OptOutReceiver.class).putExtra(EXTRA_OPTIN, optin);
    }
}
