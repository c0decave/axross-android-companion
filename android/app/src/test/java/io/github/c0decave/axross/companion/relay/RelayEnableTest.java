package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Params;
import io.github.c0decave.axross.companion.protocol.RequestException;
import java.util.Map;
import org.junit.Test;

public class RelayEnableTest {
    private static Params p(Object... kv) {
        return new Params(Json.obj(kv));
    }

    @Test
    public void silenceAndWindowAreClampedNotRefused() throws Exception {
        RelayConfig c = RelayConfig.fromRequest(p("ver", 1L, "silence_ms", 1L, "window", 1L));
        assertEquals(RelayLimits.SILENCE_MIN_MS, c.silenceMs);
        assertEquals(RelayLimits.WINDOW_MIN, c.window);
        c = RelayConfig.fromRequest(p("ver", 1L, "silence_ms", 9_999_999L, "window", 999_999_999L));
        assertEquals(RelayLimits.SILENCE_MAX_MS, c.silenceMs);
        assertEquals(RelayLimits.WINDOW_MAX, c.window);
        c = RelayConfig.fromRequest(p("ver", 1L));
        assertEquals(RelayLimits.SILENCE_DEFAULT_MS, c.silenceMs);
        assertEquals(RelayLimits.WINDOW_DEFAULT, c.window);
    }

    @Test
    public void anotherVersionOrNoVersionIsBadRequest() {
        for (Params bad : new Params[] {p("ver", 2L), p("ver", 0L), p(), p("ver", "1"), p("ver", 1L, "window", "big")}) {
            try {
                RelayConfig.fromRequest(bad);
                fail();
            } catch (RequestException e) {
                assertEquals("bad_request", e.code);
            }
        }
    }

    @Test
    public void theResultStatesWhatWasAgreed() throws Exception {
        Map<String, Object> r = RelayConfig.fromRequest(p("ver", 1L, "silence_ms", 20_000L, "window", 65536L)).toResult();
        assertEquals(Boolean.TRUE, r.get("ok"));
        assertEquals(4L, r.get("max_streams"));
        assertEquals(16384L, r.get("frame_max"));
        assertEquals(20_000L, r.get("silence_ms"));
        assertEquals(65536L, r.get("window"));
        assertTrue(Json.write(r).contains("\"frame_max\":16384"));
    }
}
