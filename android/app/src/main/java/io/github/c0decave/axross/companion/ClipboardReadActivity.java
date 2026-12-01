package io.github.c0decave.axross.companion;

import android.app.Activity;
import android.os.Bundle;

/**
 * Revision 4: reads the clipboard for a waiting clipboard.get - Android 10+
 * lets only the app in front read it. Started by the shell (am start -n
 * ...ClipboardReadActivity), exported only to holders of DUMP like
 * ShellStartActivity; translucent, no screen, not in recents; takes nothing
 * from its intent; reads only while a call waits and the "clipboard_read"
 * switch is on; finishes at once.
 */
public final class ClipboardReadActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!OptIns.on(this, OptIns.CLIPBOARD_READ) || !ClipboardRead.awaited()) {
            finish();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !isFinishing()) {
            ClipboardRead.deliver(this);
            finish();
        }
    }
}
