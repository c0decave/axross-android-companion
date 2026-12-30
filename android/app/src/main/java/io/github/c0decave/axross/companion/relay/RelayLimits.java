package io.github.c0decave.axross.companion.relay;

/** The relay's limits (docs/PROTOCOL.md, section 14). Every queue in the relay is bounded by these. */
public final class RelayLimits {
    /** Protocol version of {@code relay.enable}. */
    public static final int VERSION = 1;
    /** Data in one DATA frame (a PING is never later than one such frame). */
    public static final int FRAME_MAX = 16 * 1024;
    /** Streams open at once (counted the same way on both sides). */
    public static final int MAX_STREAMS = 4;
    /** Credit window per stream and direction: smallest, default, largest. */
    public static final int WINDOW_MIN = 16 * 1024;
    public static final int WINDOW_DEFAULT = 256 * 1024;
    public static final int WINDOW_MAX = 1024 * 1024;
    /** Silence after which a side sends a PING (the clamp of relay.enable's silence_ms). */
    public static final long SILENCE_MIN_MS = 10_000;
    public static final long SILENCE_DEFAULT_MS = 10_000;
    public static final long SILENCE_MAX_MS = 120_000;
    /** A PING at least this often, whatever arrives (the proof that the peer hears us). */
    public static final long FORCE_PING_MS = 10_000;
    /** Unanswered PINGs that end the session. */
    public static final int PING_MISSES = 2;
    /** Connect to adbd, probe included. */
    public static final int CONNECT_TIMEOUT_MS = 5_000;
    /** A stream half-closed this long without data is reset (timeout). */
    public static final long HALF_CLOSED_MS = 10_000;
    /** OPEN rate: this many pipes established in this window (a refused or failed OPEN does not count here). */
    public static final int OPEN_RATE_COUNT = 10;
    public static final long OPEN_RATE_WINDOW_MS = 10_000;
    /** Every attempt, refused or failed ones too, in the same window: a bound on probing, lenient so adb's own retries never meet it. */
    public static final int ATTEMPT_RATE_COUNT = 40;
    /** The least a DATA frame costs against the credit, however few bytes it holds (a frame is memory, too). */
    public static final int FRAME_COST_MIN = 256;
    /** What a DATA frame of {@code len} bytes costs: max(len, FRAME_COST_MIN). */
    public static long cost(int len) {
        return Math.max(len, FRAME_COST_MIN);
    }
    /** The least a loopback socket's buffer is held to (a segment of the loopback is up to 64 KiB). */
    public static final int SOCKET_BUFFER_MIN = 64 * 1024;
    /** Lowest port the relay connects to (adbd's, never a system port). */
    public static final int PORT_MIN = 1024;
    /** Longest text of an RST, in UTF-8 bytes. */
    public static final int RST_TEXT_MAX = 120;
    /** The ids of streams: 1 .. SID_MAX, each used once per session. */
    public static final int SID_MAX = 0xffff;
    /** Pending PONGs (older ones are dropped: only the newest token matters to a peer). */
    static final int PONGS_MAX = 8;
    /**
     * Ended streams whose late frames are still tolerated, for how long, and how many late frames
     * that are not DATA (DATA is bounded by its cost alone). More ended streams than LINGER_MAX in
     * LINGER_MS is a peer opening faster than any honest one: protocol_error.
     */
    static final int LINGER_MAX = 256;
    static final long LINGER_MS = 10_000;
    static final int LINGER_FRAMES = 64;

    private RelayLimits() {
    }

    /**
     * The memory bound of one side, in cost units (a DATA frame of 256 bytes or less costs 256, so
     * the frame objects are inside it): every stream's receive queue plus its send queue.
     */
    public static long maxBufferedBytes(int window) {
        return (long) MAX_STREAMS * window * 2;
    }
}
