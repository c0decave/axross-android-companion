package io.github.c0decave.axross.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import io.github.c0decave.axross.companion.relay.ConsentRules;

/**
 * "Stop" in the relay's notification: every relay ends now, cleanly (RST with a reason for every stream, then
 * the relay sessions). The switch stays as it is ("Turn off" is OptOutReceiver's). Not exported: only the
 * app's own PendingIntent reaches it, and it takes only the two actions it sets itself (Stop, and the notice swiped away: it is posted again).
 */
public final class RelayStopReceiver extends BroadcastReceiver {
    static final String ACTION_STOP = ConsentRules.ACTION_STOP;
    static final String ACTION_DISMISSED = ConsentRules.ACTION_DISMISSED;

    @Override
    public void onReceive(Context context, Intent intent) {
        CompanionService cs = CompanionService.get();
        if (cs == null) {
            return;
        }
        final CompanionService service = cs;
        // (swiped away while a relay runs: posted again - Stop must stay reachable; Stop: ConsentRules says the reason)
        ConsentRules.onNoticeAction(intent == null ? null : intent.getAction(), new ConsentRules.Relays() {
            @Override
            public void stop(String why) {
                if (service.relay() != null) {
                    service.relay().stop(why);
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                service.updateNotification();
            }
        });
    }

    static Intent stopIntent(Context c) {
        return new Intent(c, RelayStopReceiver.class).setAction(ACTION_STOP);
    }

    static Intent dismissedIntent(Context c) {
        return new Intent(c, RelayStopReceiver.class).setAction(ACTION_DISMISSED);
    }
}
