package io.github.c0decave.axross.companion;

import android.content.Context;
import android.content.SharedPreferences;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Protocol;
import io.github.c0decave.axross.companion.relay.ConsentRules;
import io.github.c0decave.axross.companion.relay.RelayEnd;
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
    /** Revision 4: the computer may read the clipboard (clipboard.get). */
    static final String CLIPBOARD_READ = "clipboard_read";
    /** Revision 4: the computer may share files into apps (checked by the computer: the shell does it). */
    static final String SHARE = "share";
    /** Revision 4: messenger notifications are mirrored (the apps on the list only). */
    static final String NOTIFICATIONS = "notifications";
    /** Review 4: the screen may be kept on while the computer controls it. */
    static final String KEEP_AWAKE = "keep_awake";
    /**
     * Revision 5: the SMS apps' chat notifications (RCS among them) are kept,
     * encrypted, on the phone for the computer (ChatCopy); off deletes them.
     */
    static final String CHAT_COPY = "chat_copy";
    /** Revision 6: the paired computer may use the sealed adb relay (docs/PROTOCOL.md, section 14). */
    static final String RELAY = "relay";
    private static final String MIRRORED = "mirrored";
    private static final String PREFS = "optins";

    private OptIns() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean on(Context c, String name) {
        return Protocol.OPTINS.contains(name) && prefs(c).getBoolean(name, false);
    }

    /** The relay switch as the consent rules see it (see {@link ConsentRules#afterForget}). */
    static ConsentRules.Switch relaySwitch(final Context c) {
        return new ConsentRules.Switch() {
            @Override
            public boolean relayOn() {
                return on(c, RELAY);
            }

            @Override
            public void relayOff(String why) {
                set(c, RELAY, false, why);
            }
        };
    }

    /** Only MainActivity's switches and the notifications' "Turn off" call this. */
    static void set(Context c, String name, boolean on) {
        set(c, name, on, RelayEnd.SWITCHED_OFF);
    }

    private static void set(Context c, String name, boolean on, String relayEnd) {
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
        if (NOTIFICATIONS.equals(name) && !on) {
            MessengerListener.forgetAll();
        }
        if (CHAT_COPY.equals(name) && !on) {
            ChatCopy.clear(c);
        }
        String endRelays = ConsentRules.relayEndFor(name, on, relayEnd);
        if (endRelays != null) {
            // (every relay ends now, with a reason the computer is told; a new OPEN is refused at once)
            CompanionService relayService = CompanionService.get();
            if (relayService != null && relayService.relay() != null) {
                relayService.relay().stop(endRelays);
            }
        }
        CompanionService cs = CompanionService.get();
        if (cs != null) {
            // (the service's notification says when the clipboard is on)
            cs.timers().execute(cs::updateNotification);
            // every client is told at once: one that steers the phone by
            // other means (keys over adb) must stop (buddy review 3, N3-M1)
            // (sent here, in the order the switches changed - never through a
            // pool that could reorder two quick toggles: review 4, J4-6)
            cs.backend().toAll("optins.changed", state(c));
            if (KEEP_AWAKE.equals(name) && !on) {
                cs.backend().releaseAwake();
            }
        }
    }

    /** The apps whose notifications are mirrored (the user ticks them in the app). */
    static java.util.List<String> mirrored(Context c) {
        return io.github.c0decave.axross.companion.protocol.Messenger.allowList(prefs(c).getString(MIRRORED, ""));
    }

    /** Only MainActivity's list calls this. */
    static void setMirrored(Context c, String pkg, boolean on) {
        java.util.List<String> now = mirrored(c);
        now.remove(pkg);
        if (on) {
            now.add(pkg);
        }
        prefs(c).edit().putString(MIRRORED, String.join(",", now)).apply();
        if (!on) {
            MessengerListener.forgetPackage(pkg);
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
