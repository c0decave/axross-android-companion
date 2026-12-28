package io.github.c0decave.axross.companion.relay;

import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Params;
import io.github.c0decave.axross.companion.protocol.RequestException;
import java.util.Map;

/** What {@code relay.enable} agrees (docs/PROTOCOL.md, section 14). */
public final class RelayConfig {
    public final long silenceMs;
    public final int window;
    public final int maxStreams = RelayLimits.MAX_STREAMS;
    public final int frameMax = RelayLimits.FRAME_MAX;

    public RelayConfig(long silenceMs, int window) {
        this.silenceMs = Math.max(RelayLimits.SILENCE_MIN_MS, Math.min(RelayLimits.SILENCE_MAX_MS, silenceMs));
        this.window = Math.max(RelayLimits.WINDOW_MIN, Math.min(RelayLimits.WINDOW_MAX, window));
    }

    public static RelayConfig defaults() {
        return new RelayConfig(RelayLimits.SILENCE_DEFAULT_MS, RelayLimits.WINDOW_DEFAULT);
    }

    /** Silence before a PING: the answer's time is three fifths of it. */
    public long pongTimeoutMs() {
        return silenceMs * 3 / 5;
    }

    /** A stream whose data waits this long for credit (or whose socket takes this long to write) is reset. */
    public long stallMs() {
        return Math.max(30_000L, silenceMs * 3);
    }

    /**
     * The request's params: {@code ver} must be 1; {@code silence_ms} and {@code window} are clamped,
     * never refused.
     */
    public static RelayConfig fromRequest(Params params) throws RequestException {
        long ver = params.reqLong("ver", 0, 1_000_000);
        if (ver != RelayLimits.VERSION) {
            throw RequestException.bad("ver", "the relay speaks version " + RelayLimits.VERSION);
        }
        long silence = params.optLong("silence_ms", RelayLimits.SILENCE_DEFAULT_MS, 0, Integer.MAX_VALUE);
        long window = params.optLong("window", RelayLimits.WINDOW_DEFAULT, 0, Integer.MAX_VALUE);
        return new RelayConfig(silence, (int) window);
    }

    /** The result of {@code relay.enable}. */
    public Map<String, Object> toResult() {
        return Json.obj("ok", Boolean.TRUE, "ver", (long) RelayLimits.VERSION, "max_streams", (long) maxStreams,
                "frame_max", (long) frameMax, "silence_ms", silenceMs, "window", (long) window);
    }
}
