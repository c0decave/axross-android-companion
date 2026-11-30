package io.github.c0decave.axross.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * "Turn off" in the notifications of screen sharing and remote control:
 * the switch goes off (and what it allowed stops). Not exported: only the
 * app's own PendingIntents reach it.
 */
public final class OptOutReceiver extends BroadcastReceiver {
    static final String EXTRA_OPTIN = "optin";

    @Override
    public void onReceive(Context context, Intent intent) {
        String name = intent == null ? null : intent.getStringExtra(EXTRA_OPTIN);
        if (OptIns.SCREEN.equals(name) || OptIns.CONTROL.equals(name) || OptIns.CLIPBOARD.equals(name)) {
            OptIns.set(context, name, false);
        }
    }

    static Intent intent(Context c, String optin) {
        return new Intent(c, OptOutReceiver.class).putExtra(EXTRA_OPTIN, optin);
    }
}
