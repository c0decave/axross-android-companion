package io.github.c0decave.axross.companion;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Asks the phone's user for MediaProjection's consent (Android's own "Start
 * recording or casting?" dialog), then hands the answer to
 * {@link ScreenService}. Started by the client over ADB ({@code am start -n
 * <package>/io.github.c0decave.axross.companion.ScreenCaptureActivity})
 * after {@code screen.prepare} said "needed": a service may not open the
 * dialog from the background. Exported only to holders of DUMP (the shell),
 * as ShellStartActivity; it takes nothing from its intent. With the
 * "screen" switch off it says so and opens the app instead, at that
 * switch (marked, as ShellStartActivity's show_optin does: not changed).
 */
public final class ScreenCaptureActivity extends Activity {
    private static final int REQUEST_CAPTURE = 1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            return; // (recreated while the dialog is open: it answers us still)
        }
        if (!OptIns.on(this, OptIns.SCREEN)) {
            Toast.makeText(this, R.string.screen_off_toast, Toast.LENGTH_LONG).show();
            // (the app opens at the switch, marked - shown, not changed)
            MainActivity.SHOW.offer(OptIns.SCREEN, android.os.SystemClock.elapsedRealtime());
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            ScreenService.announce("denied", "opt_in_required");
            finish();
            return;
        }
        MediaProjectionManager mpm = getSystemService(MediaProjectionManager.class);
        try {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST_CAPTURE);
        } catch (RuntimeException e) {
            L.w("the screen capture consent could not be asked", e);
            ScreenService.announce("denied", "unavailable");
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CAPTURE) {
            return;
        }
        if (resultCode == RESULT_OK && data != null && OptIns.on(this, OptIns.SCREEN)) {
            ScreenService.begin(this, resultCode, data);
        } else {
            L.i("screen capture: not allowed by the user");
            ScreenService.announce("denied", "user");
        }
        finish();
    }
}
