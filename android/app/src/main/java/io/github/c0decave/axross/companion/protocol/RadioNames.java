package io.github.c0decave.axross.companion.protocol;

/**
 * telephony.info's names and values (revision 5): plain Java, so it is
 * tested without a phone. The numbers are Android's TelephonyManager
 * constants, written out (they are part of the public API and never
 * change); Radio reads the phone and hands them here.
 */
public final class RadioNames {
    private RadioNames() {
    }

    /** Android's CellInfo.UNAVAILABLE (Integer.MAX_VALUE): no value. */
    public static final int UNAVAILABLE = Integer.MAX_VALUE;

    /** TelephonyManager.NETWORK_TYPE_* as a name ("unknown" for any other). */
    public static String networkType(int type) {
        switch (type) {
            case 1:
                return "gprs";
            case 2:
                return "edge";
            case 3:
                return "umts";
            case 4:
                return "cdma";
            case 5:
                return "evdo_0";
            case 6:
                return "evdo_a";
            case 7:
                return "1xrtt";
            case 8:
                return "hsdpa";
            case 9:
                return "hsupa";
            case 10:
                return "hspa";
            case 11:
                return "iden";
            case 12:
                return "evdo_b";
            case 13:
                return "lte";
            case 14:
                return "ehrpd";
            case 15:
                return "hspap";
            case 16:
                return "gsm";
            case 17:
                return "td_scdma";
            case 18:
                return "iwlan";
            case 19:
                return "lte_ca";
            case 20:
                return "nr";
            default:
                return "unknown";
        }
    }

    /** TelephonyManager.SIM_STATE_* as a name ("unknown" for any other). */
    public static String simState(int state) {
        switch (state) {
            case 1:
                return "absent";
            case 2:
                return "pin_required";
            case 3:
                return "puk_required";
            case 4:
                return "network_locked";
            case 5:
                return "ready";
            case 6:
                return "not_ready";
            case 7:
                return "perm_disabled";
            case 8:
                return "card_io_error";
            case 9:
                return "card_restricted";
            default:
                return "unknown";
        }
    }

    /**
     * A measurement as the answer carries it: a Long, or null when Android
     * has none (UNAVAILABLE) or it is outside [min, max] (a modem's
     * placeholder).
     */
    public static Object value(int v, int min, int max) {
        if (v == UNAVAILABLE || v < min || v > max) {
            return null;
        }
        return (long) v;
    }
}
