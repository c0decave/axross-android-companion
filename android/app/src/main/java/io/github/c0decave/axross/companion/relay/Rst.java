package io.github.c0decave.axross.companion.relay;

/** The reason codes of an RST (docs/PROTOCOL.md, section 14). */
public final class Rst {
    public static final int REFUSED = 1;
    public static final int TIMEOUT = 2;
    public static final int NOT_ADB = 3;
    /** A limit or a rule: rate, port, too many streams, the phone's switch. */
    public static final int POLICY = 4;
    public static final int ADBD_CLOSED = 5;
    public static final int RESET = 6;
    public static final int SHUTDOWN = 7;
    public static final int PROTOCOL = 8;
    public static final int INTERNAL = 9;

    private Rst() {
    }

    public static boolean valid(int code) {
        return code >= REFUSED && code <= INTERNAL;
    }

    public static String name(int code) {
        switch (code) {
            case REFUSED:
                return "refused";
            case TIMEOUT:
                return "timeout";
            case NOT_ADB:
                return "not_adb";
            case POLICY:
                return "policy";
            case ADBD_CLOSED:
                return "adbd_closed";
            case RESET:
                return "reset";
            case SHUTDOWN:
                return "shutdown";
            case PROTOCOL:
                return "protocol";
            case INTERNAL:
                return "internal";
            default:
                return "unknown";
        }
    }
}
