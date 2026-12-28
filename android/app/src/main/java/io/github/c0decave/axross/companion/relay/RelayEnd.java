package io.github.c0decave.axross.companion.relay;

/**
 * Why the phone ended a relay (docs/PROTOCOL.md, section 14, "When the phone's side goes away"): the text of the
 * RST(shutdown) of every stream and, prefixed {@code relay_}, the reason of the session's {@code session.closing}.
 * The computer tells them apart: after {@link #STOPPED_BY_USER}, {@link #SWITCHED_OFF} and {@link #FORGOTTEN} it
 * must not bring the relay back until its user acts again.
 */
public final class RelayEnd {
    /** The user tapped Stop in the notification (the switch stays on). */
    public static final String STOPPED_BY_USER = "stopped_by_user";
    /** The user turned the switch off (the screen's, or the notification's Turn off). */
    public static final String SWITCHED_OFF = "switched_off";
    /** The paired computer was forgotten (the switch goes off with it). */
    public static final String FORGOTTEN = "forgotten";
    /** Android ended the foreground service's time. */
    public static final String FGS_TIMEOUT = "fgs_timeout";
    /** Notifications were blocked while a relay ran: the relay needs its notice and Stop. */
    public static final String NOTIFICATIONS_OFF = "notifications_off";
    /** Any other orderly end (the service stops). */
    public static final String SHUTDOWN = "shutdown";

    private RelayEnd() {
    }

    /** {@code why} when it is one of the reasons above, else {@link #SHUTDOWN}. */
    public static String of(String why) {
        if (STOPPED_BY_USER.equals(why) || SWITCHED_OFF.equals(why) || FORGOTTEN.equals(why)
                || FGS_TIMEOUT.equals(why) || NOTIFICATIONS_OFF.equals(why)) {
            return why;
        }
        return SHUTDOWN;
    }
}
