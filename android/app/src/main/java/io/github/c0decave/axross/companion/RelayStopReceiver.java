package io.github.c0decave.axross.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * "Stop" in the relay's notification: every relay ends now, cleanly (RST with a reason for every stream, then
 * the relay sessions). The switch stays as it is ("Turn off" is OptOutReceiver's). Not exported: only the
 * app's own PendingIntent reaches it, and it takes nothing from its intent.
 */
public final class RelayStopReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        CompanionService cs = CompanionService.get();
        if (cs != null && cs.relay() != null) {
            cs.relay().stop("stopped_by_user");
        }
    }

    static Intent intent(Context c) {
        return new Intent(c, RelayStopReceiver.class);
    }
}
