package io.github.c0decave.axross.companion.protocol;

import java.util.function.LongSupplier;

/**
 * {@code thread.open}'s rule (buddy 0.2.0 confirmation review L5): opening
 * a conversation on the phone's screen acts as the phone's user, so it
 * needs what the companion's other such requests need, in this order:
 * <ol>
 *   <li>the remote-control switch ({@code control}), as
 *       {@code notification.open} ({@link Messenger#alsoNeeds}):
 *       {@code opt_in_required} {"optin": "control"};
 *   <li>READ_SMS - a conversation is the SMS store's:
 *       {@code permission_denied} {"permission": "READ_SMS"};
 *   <li>the accessibility service (Android lets it start an activity from
 *       the background): {@code service_disabled} {"service": "accessibility"};
 *   <li>the session's input rate limit (the input.* budget):
 *       {@code rate_limited} {"retry_after_ms"}.
 * </ol>
 * The limiter is asked last, so a refused request takes no token. Plain
 * Java (JVM-tested); Backend passes what Android says.
 */
public final class ThreadOpen {
    public static final String OPT_IN = "control";

    private ThreadOpen() {
    }

    /**
     * Throws the first rule {@code thread.open} breaks.
     *
     * @param limiter the session's input limiter's tryAcquire: 0, or how
     *     many ms to wait
     */
    public static void check(boolean controlOn, boolean readSms, boolean accessibilityOn, LongSupplier limiter)
            throws RequestException {
        if (!controlOn) {
            throw new RequestException(ErrorCode.OPT_IN_REQUIRED, "remote control is off on the phone",
                    Json.obj("optin", OPT_IN));
        }
        if (!readSms) {
            throw RequestException.permission("READ_SMS");
        }
        if (!accessibilityOn) {
            throw new RequestException(ErrorCode.SERVICE_DISABLED,
                    "the companion's accessibility service is off: the conversation can't be opened from here",
                    Json.obj("service", "accessibility"));
        }
        long wait = limiter.getAsLong();
        if (wait > 0) {
            throw new RequestException(ErrorCode.RATE_LIMITED, "too many input requests",
                    Json.obj("retry_after_ms", wait));
        }
    }
}
