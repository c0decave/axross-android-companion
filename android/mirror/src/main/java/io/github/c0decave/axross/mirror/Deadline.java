package io.github.c0decave.axross.mirror;

/**
 * DEADLINE (buddy 0.2.0 robustness review M3, helper side): input the
 * computer sent before a silent drop must not be done when the link comes
 * back, onto whatever the phone shows then.
 *
 * <p>A DEADLINE sets the deadline - microseconds of the helper's clock,
 * System.nanoTime() / 1000, the clock PONG reports - of the input messages
 * that follow it, until the next DEADLINE. Before the first there is none
 * (a computer that sends no DEADLINE sees no change). An input message
 * handled when the clock is past the deadline is late:
 * <ul>
 *   <li>TOUCH down or move, KEY down, TEXT, SCROLL: dropped ({@link #DROP});
 *   <li>TOUCH up or cancel, KEY up: done all the same - they only release
 *       ({@link #DO});
 *   <li>HID_INPUT: the device's neutral report ({@link Hid#neutral}) instead
 *       of the late one, so nothing stays pressed and nothing late is done
 *       ({@link #NEUTRAL});
 *   <li>every other control message (PING, BITRATE, MAXSIZE, KEYFRAME,
 *       CAMERA, HID_OPEN, HID_CLOSE, BYE, DEADLINE) is never affected.
 * </ul>
 * The deadline and the clock are unsigned 64-bit values. Late messages are
 * counted (the count is logged at the session's end; no packet carries
 * it). Plain Java (unit-tested on the JVM).
 */
public final class Deadline {
    /** What to do with a message. */
    public static final int DO = 0;
    public static final int DROP = 1;
    public static final int NEUTRAL = 2;

    private boolean set;
    private long deadlineUs;
    private long late;

    /** A DEADLINE: the deadline of the input that follows. */
    public synchronized void set(long us) {
        set = true;
        deadlineUs = us;
    }

    /** Whether {@code nowUs} is past the deadline (never without one). */
    public synchronized boolean past(long nowUs) {
        // (unsigned: both flipped by the sign bit)
        return set && (nowUs ^ Long.MIN_VALUE) > (deadlineUs ^ Long.MIN_VALUE);
    }

    /**
     * What is done with {@code c} at {@code nowUs} (the helper's clock):
     * {@link #DO}, {@link #DROP} or {@link #NEUTRAL}. A late DROP or
     * NEUTRAL is counted.
     */
    public synchronized int decide(Control c, long nowUs) {
        int what = decide(c.type, c.action, past(nowUs));
        if (what != DO) {
            late++;
        }
        return what;
    }

    /** The rule, for a message's type and action, late or not. */
    public static int decide(int type, int action, boolean late) {
        if (!late) {
            return DO;
        }
        switch (type) {
            case Control.TOUCH:
                return action == Control.TOUCH_UP || action == Control.TOUCH_CANCEL ? DO : DROP;
            case Control.KEY:
                return action == Control.KEY_UP ? DO : DROP;
            case Control.TEXT:
            case Control.SCROLL:
                return DROP;
            case Control.HID_INPUT:
                return NEUTRAL;
            default:
                return DO;
        }
    }

    /** How many messages were late (dropped, or a HID report made neutral). */
    public synchronized long late() {
        return late;
    }
}
