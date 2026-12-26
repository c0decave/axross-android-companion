package io.github.c0decave.axross.companion.protocol;

/** The error codes of docs/PROTOCOL.md, section 5. */
public final class ErrorCode {
    public static final String BAD_REQUEST = "bad_request";
    public static final String UNKNOWN_METHOD = "unknown_method";
    public static final String HANDSHAKE_REQUIRED = "handshake_required";
    public static final String UNKNOWN_TOKEN = "unknown_token";
    public static final String AUTH_FAILED = "auth_failed";
    public static final String UNSUPPORTED_PROTOCOL = "unsupported_protocol";
    public static final String NOT_IMPLEMENTED = "not_implemented";
    public static final String PERMISSION_DENIED = "permission_denied";
    public static final String NOT_DEFAULT_SMS_APP = "not_default_sms_app";
    public static final String NOT_FOUND = "not_found";
    public static final String TOO_MANY_RECIPIENTS = "too_many_recipients";
    public static final String TOO_LARGE = "too_large";
    public static final String RATE_LIMITED = "rate_limited";
    public static final String NO_SUBSCRIPTION = "no_subscription";
    public static final String BUSY = "busy";
    /** Revision 6 (authenticated channel): the client's key is not the one pinned at pairing. */
    public static final String UNKNOWN_BUDDY = "unknown_buddy";
    /** Revision 6: a pairing the phone's user (or silence) refused. */
    public static final String DENIED = "denied";
    public static final String USER_DENIED = "user_denied";
    public static final String CANCELLED = "cancelled";
    public static final String INTERNAL = "internal";
    // revision 3 (section 11)
    public static final String OPT_IN_REQUIRED = "opt_in_required";
    public static final String SERVICE_DISABLED = "service_disabled";
    public static final String CONSENT_REQUIRED = "consent_required";
    public static final String NO_FOCUS = "no_focus";
    public static final String GESTURE_FAILED = "gesture_failed";
    /** Input that came after its "not_after_ms": refused, not done. */
    public static final String EXPIRED = "expired";
    /** Revision 4: input.text's field no longer has the focus: nothing typed. */
    public static final String FOCUS_CHANGED = "focus_changed";
    /** Revision 4: the phone could not do it now (the clipboard not readable, no such notification). */
    public static final String UNAVAILABLE = "unavailable";

    private ErrorCode() {
    }
}
