package io.github.c0decave.axross.companion.protocol;

/**
 * Revision 5 (docs/PROTOCOL.md, section 13): input.touch's stroke, as
 * pieces Android's accessibility gestures can play one after another
 * (GestureDescription.StrokeDescription with willContinue, then
 * continueStroke). Plain Java: the caller dispatches each {@link Segment}
 * and reports its end with {@link #done}; the times come from the caller.
 *
 * <ul>
 * <li>{@code down} starts a stroke that continues (a new down ends the one
 * before: Android cancels a gesture when another is dispatched);</li>
 * <li>each {@code move} adds a segment from the last point; while one is
 * being played, moves are merged into one segment to the newest point;
 * a segment lasts as long as the time since the event before it, clamped
 * to {@link #MIN_SEGMENT_MS}..{@link #MAX_SEGMENT_MS};</li>
 * <li>{@code up} ends the stroke at its point, {@code cancel} where it
 * is; a stroke with no event for {@link #IDLE_MS} is ended;</li>
 * <li>a {@code move} or {@code up} without a stroke of the same session is
 * refused ({@code bad_request}, field {@code action}); a {@code cancel}
 * without one does nothing;</li>
 * <li>a segment Android cancelled (a finger on the screen, another
 * gesture) loses the stroke: its further moves and its up are taken and
 * ignored.</li>
 * </ul>
 *
 * Not thread-safe: the caller holds one lock around every call (the
 * dispatch must keep the order).
 */
public final class TouchStroke {
    public static final long IDLE_MS = 3000;
    public static final long MIN_SEGMENT_MS = 1;
    public static final long MAX_SEGMENT_MS = 100;

    /** One piece of a stroke for Android. */
    public static final class Segment {
        /** The stroke it belongs to (its segments continue one another). */
        public final long stroke;
        /** Starts the stroke (a new StrokeDescription, no continueStroke). */
        public final boolean first;
        public final int fromX;
        public final int fromY;
        public final int toX;
        public final int toY;
        public final long durationMs;
        /** More segments follow (the finger stays down). */
        public final boolean willContinue;

        Segment(long stroke, boolean first, int fromX, int fromY, int toX, int toY, long durationMs,
                boolean willContinue) {
            this.stroke = stroke;
            this.first = first;
            this.fromX = fromX;
            this.fromY = fromY;
            this.toX = toX;
            this.toY = toY;
            this.durationMs = durationMs;
            this.willContinue = willContinue;
        }

        @Override
        public String toString() {
            return "Segment{" + stroke + (first ? " first " : " ") + fromX + "," + fromY + "->" + toX + "," + toY
                    + " " + durationMs + "ms" + (willContinue ? " more" : " end") + "}";
        }
    }

    private long strokeNo;
    private long owner = -1;
    /** A down came, and no up, cancel or idle end yet. */
    private boolean active;
    /** Android cancelled a segment: the rest of the stroke is ignored. */
    private boolean lost;
    /** A segment is being played (its callback has not come). */
    private boolean inFlight;
    /** Where the last dispatched segment ends, and the time of its event. */
    private int lastX;
    private int lastY;
    private long lastEventMs;
    /** The last event's time (for the idle end). */
    private long lastSeenMs;
    private boolean pendingMove;
    private int moveX;
    private int moveY;
    private long moveMs;
    private boolean pendingEnd;
    private int endX;
    private int endY;
    private long endMs;

    /**
     * One input.touch event of session {@code owner}.
     *
     * @return the segment to dispatch now, or null (nothing, or one is being
     *     played: the event waits, merged)
     */
    public Segment event(long owner, String action, int x, int y, long nowMs) throws RequestException {
        switch (action) {
            case "down":
                strokeNo++;
                this.owner = owner;
                active = true;
                lost = false;
                pendingMove = false;
                pendingEnd = false;
                inFlight = true;
                lastX = x;
                lastY = y;
                lastEventMs = nowMs;
                lastSeenMs = nowMs;
                return new Segment(strokeNo, true, x, y, x, y, MIN_SEGMENT_MS, true);
            case "move":
                mine(owner);
                lastSeenMs = nowMs;
                if (lost) {
                    return null;
                }
                pendingMove = true;
                moveX = x;
                moveY = y;
                moveMs = nowMs;
                return inFlight ? null : next();
            case "up":
                mine(owner);
                return end(x, y, nowMs);
            case "cancel":
                if (!active || this.owner != owner) {
                    return null;
                }
                return end(Integer.MIN_VALUE, Integer.MIN_VALUE, nowMs);
            default:
                throw RequestException.bad("action", "no such action");
        }
    }

    private void mine(long owner) throws RequestException {
        if (!active || this.owner != owner) {
            throw RequestException.bad("action", "no stroke: a down comes first");
        }
    }

    /** Ends the stroke at (x, y); MIN_VALUE: where it is. */
    private Segment end(int x, int y, long nowMs) {
        active = false;
        if (lost) {
            return null;
        }
        pendingEnd = true;
        if (x == Integer.MIN_VALUE) {
            // (where it is: the moves that wait are dropped)
            pendingMove = false;
            endX = lastX;
            endY = lastY;
        } else {
            endX = x;
            endY = y;
        }
        endMs = nowMs;
        return inFlight ? null : next();
    }

    /** The next segment of what waits, or null. */
    private Segment next() {
        if (pendingMove && pendingEnd) {
            // (the up's own point is the newest: the move is merged into it)
            pendingMove = false;
        }
        if (pendingEnd) {
            pendingEnd = false;
            inFlight = true;
            Segment s = new Segment(strokeNo, false, lastX, lastY, endX, endY, clamp(endMs - lastEventMs), false);
            lastX = endX;
            lastY = endY;
            lastEventMs = endMs;
            return s;
        }
        if (pendingMove) {
            pendingMove = false;
            inFlight = true;
            Segment s = new Segment(strokeNo, false, lastX, lastY, moveX, moveY, clamp(moveMs - lastEventMs), true);
            lastX = moveX;
            lastY = moveY;
            lastEventMs = moveMs;
            return s;
        }
        inFlight = false;
        return null;
    }

    private static long clamp(long ms) {
        return Math.max(MIN_SEGMENT_MS, Math.min(MAX_SEGMENT_MS, ms));
    }

    /**
     * The segment of {@code stroke} has ended: played ({@code completed})
     * or cancelled by Android (or not dispatched at all).
     *
     * @return the next segment to dispatch, or null
     */
    public Segment done(long stroke, boolean completed) {
        if (stroke != strokeNo) {
            // (an earlier stroke's late callback)
            return null;
        }
        if (!completed) {
            inFlight = false;
            pendingMove = false;
            pendingEnd = false;
            if (active) {
                lost = true;
            }
            return null;
        }
        return next();
    }

    /**
     * The idle check: a stroke with no event for {@link #IDLE_MS} is ended
     * where it is.
     *
     * @return the segment that ends it, or null
     */
    public Segment idle(long nowMs) {
        if (!active || nowMs - lastSeenMs < IDLE_MS) {
            return null;
        }
        return end(Integer.MIN_VALUE, Integer.MIN_VALUE, nowMs);
    }

    /** Session {@code owner} has closed: its stroke ends where it is. */
    public Segment closed(long owner, long nowMs) {
        if (!active || this.owner != owner) {
            return null;
        }
        return end(Integer.MIN_VALUE, Integer.MIN_VALUE, nowMs);
    }

    /** Whether a stroke is going on (the idle check is needed). */
    public boolean active() {
        return active;
    }
}
