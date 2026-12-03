package io.github.c0decave.axross.companion;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.c0decave.axross.companion.protocol.ShowOptIn;

/**
 * For phones where the shell may not start the service itself
 * ({@code am start-foreground-service} refused): {@code am start -n
 * <package>/io.github.c0decave.axross.companion.ShellStartActivity --es
 * token <64 hex>} starts it from here, with the token, and the activity
 * finishes at once. No screen (a translucent theme, finished in onCreate),
 * not in the launcher, not in recents. Exported only to holders of
 * android.permission.DUMP - the shell, not apps (as the service) - so that
 * no app can push the client's token out with tokens of its own.
 *
 * <p>With {@code --es show_optin <switch>} (capability {@code optins.show})
 * it opens the app's screen at that switch, marked, for the phone's user
 * to tap ({@link ShowOptIn}); it changes no switch, and starts the service
 * only when a token came too.
 */
public final class ShellStartActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        String token;
        boolean hasShow;
        String show;
        try {
            token = intent == null ? null : intent.getStringExtra(CompanionService.EXTRA_TOKEN);
            hasShow = intent != null && intent.hasExtra(ShowOptIn.EXTRA);
            show = hasShow ? intent.getStringExtra(ShowOptIn.EXTRA) : null;
        } catch (RuntimeException e) {
            // (extras that do not unparcel)
            token = null;
            hasShow = false;
            show = null;
        }
        if (intent != null) {
            // (not kept with the activity's intent)
            intent.removeExtra(CompanionService.EXTRA_TOKEN);
        }
        ShowOptIn.Plan plan = ShowOptIn.plan(token, hasShow, show);
        if (plan.startService) {
            Intent start = new Intent(this, CompanionService.class);
            if (token != null) {
                start.putExtra(CompanionService.EXTRA_TOKEN, token);
            }
            try {
                startForegroundService(start);
            } catch (RuntimeException e) {
                L.w("the service could not be started", e);
            }
        }
        if (plan.show != null) {
            // (handed over in this process only: MainActivity takes
            // nothing from its intent, as any app may start it)
            MainActivity.SHOW.offer(plan.show, SystemClock.elapsedRealtime());
            try {
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (RuntimeException e) {
                L.w("the app's screen could not be opened", e);
            }
            L.i("opened the switch " + plan.show + " for the user");
        } else if (hasShow) {
            L.i("show_optin: not a switch, nothing shown");
        }
        finish();
    }
}
