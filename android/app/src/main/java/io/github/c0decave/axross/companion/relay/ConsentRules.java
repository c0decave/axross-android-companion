package io.github.c0decave.axross.companion.relay;

/**
 * The rules of the relay's consent that the app's glue (SecureGlue, OptIns, RelayStopReceiver, Notes) applies, as
 * plain Java with no Android in it: the glue only adapts Android types to these three small interfaces, and a JUnit
 * test with fakes runs the rules (docs/PROTOCOL.md section 14, docs/SECURITY.md).
 */
public final class ConsentRules {
    /** The notice's actions (explicit, own intents: nothing else sends them). */
    public static final String ACTION_STOP = "io.github.c0decave.axross.companion.RELAY_STOP";
    public static final String ACTION_DISMISSED = "io.github.c0decave.axross.companion.RELAY_NOTICE_DISMISSED";
    /** The notification importance of a blocked channel (NotificationManager.IMPORTANCE_NONE). */
    public static final int IMPORTANCE_NONE = 0;

    /** The user's switch "relay". */
    public interface Switch {
        boolean relayOn();

        /** Turns it off and ends the relays with {@code why} (a {@link RelayEnd} reason). */
        void relayOff(String why);
    }

    /** What ends the running relays. */
    public interface Relays {
        void stop(String why);
    }

    /** Ends the sessions sealed with the key that is gone (the relays among them), with {@code why}. */
    public interface Sessions {
        void closeSealed(String why);
    }

    private ConsentRules() {
    }

    /**
     * The paired computer was forgotten: the switch goes off FIRST (the consent was for that computer; it never
     * carries over to the next), with the reason {@link RelayEnd#FORGOTTEN} (not the switch's own), only when it was
     * on; then every sealed session ends with the same reason.
     */
    public static void afterForget(Switch relay, Sessions sessions) {
        if (relay.relayOn()) {
            relay.relayOff(RelayEnd.FORGOTTEN);
        }
        sessions.closeSealed(RelayEnd.FORGOTTEN);
    }

    /**
     * A switch was changed: the reason the relays end with, or null when they keep running. Only the relay's own
     * switch, turned off, ends them; {@code given} is the caller's reason (the forget's), else the switch's own.
     */
    public static String relayEndFor(String switchName, boolean on, String given) {
        if (!"relay".equals(switchName) || on) {
            return null;
        }
        return given == null ? RelayEnd.SWITCHED_OFF : given;
    }

    /** The notice's actions: Stop ends the relays (the switch stays on); a notice swiped away is posted again. */
    public static void onNoticeAction(String action, Relays relays, Runnable repost) {
        if (ACTION_DISMISSED.equals(action)) {
            repost.run();
        } else if (ACTION_STOP.equals(action)) {
            relays.stop(RelayEnd.STOPPED_BY_USER);
        }
    }

    /**
     * Whether the relay's notice can be seen: the app's notifications are on (the permission too) and the
     * connection channel is not blocked ({@code importance} null: no such channel, which is not blocked).
     */
    public static boolean connectionShown(boolean notificationsShown, Integer importance) {
        return notificationsShown && (importance == null || importance != IMPORTANCE_NONE);
    }
}
