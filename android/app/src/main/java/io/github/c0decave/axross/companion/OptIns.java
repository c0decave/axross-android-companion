package io.github.c0decave.axross.companion;

import android.content.Context;
import android.content.SharedPreferences;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Protocol;
import java.util.Map;

/**
 * The phone-side switches of revision 3 (docs/PROTOCOL.md, section 11):
 * "screen" (share the screen) and "control" (tap, swipe, type). All off
 * until the phone's user turns one on in MainActivity. Nothing else sets
 * them: no protocol method, no intent, no extra - the shell cannot write
 * another app's private preferences either. Turning one off stops what it
 * allowed at once.
 */
final class OptIns {
    static final String SCREEN = "screen";
    static final String CONTROL = "control";
    static final String CLIPBOARD = "clipboard";
    private static final String PREFS = "optins";

    private OptIns() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean on(Context c, String name) {
        return Protocol.OPTINS.contains(name) && prefs(c).getBoolean(name, false);
    }

    /** Only MainActivity's switches and the notifications' "Turn off" call this. */
    static void set(Context c, String name, boolean on) {
        if (!Protocol.OPTINS.contains(name)) {
            return;
        }
        prefs(c).edit().putBoolean(name, on).apply();
        L.i("opt-in " + name + (on ? " on" : " off"));
        if (SCREEN.equals(name) && !on) {
            ScreenService.stopAll(c, "opt_out");
        }
        if (CONTROL.equals(name)) {
            ControlService.optInChanged();
        }
        CompanionService cs = CompanionService.get();
        if (cs != null) {
            // (the service's notification says when the clipboard is on)
            cs.timers().execute(cs::updateNotification);
            // every client is told at once: one that steers the phone by
            // other means (keys over adb) must stop (buddy review 3, N3-M1)
            Map<String, Object> now = state(c);
            cs.timers().execute(() -> cs.backend().toAll("optins.changed", now));
        }
    }

    /** hello's and status's "optins". */
    static Map<String, Object> state(Context c) {
        Map<String, Object> m = Json.obj();
        for (String name : Protocol.OPTINS) {
            m.put(name, on(c, name));
        }
        return m;
    }
}
