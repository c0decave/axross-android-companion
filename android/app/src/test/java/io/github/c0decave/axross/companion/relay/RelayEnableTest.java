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

    @SuppressWarnings("unchecked")
    @Test
    public void everyCaseOfTheFixtureAnswersAsTheFixtureSays() throws Exception {
        Map<String, Object> enable = (Map<String, Object>) RelayFrameTest.fixture().get("enable");
        java.util.List<Object> cases = (java.util.List<Object>) enable.get("cases");
        assertTrue("cases: " + cases.size(), cases.size() >= 20);
        java.util.Set<String> codes = new java.util.TreeSet<>();
        for (Object o : cases) {
            Map<String, Object> c = (Map<String, Object>) o;
            String name = (String) c.get("name");
            RelayEnable.State st = new RelayEnable.State();
            Map<String, Object> state = (Map<String, Object>) c.get("state");
            if (state.containsKey("authenticated")) {
                st.authenticated = (Boolean) state.get("authenticated");
            }
            if (state.containsKey("sealed")) {
                st.sealed = (Boolean) state.get("sealed");
            }
            if (state.containsKey("relay_enabled")) {
                st.relayEnabled = (Boolean) state.get("relay_enabled");
            }
            if (state.containsKey("switch")) {
                st.switchOn = (Boolean) state.get("switch");
            }
            if (state.containsKey("pin_current")) {
                st.pinCurrent = (Boolean) state.get("pin_current");
            }
            if (state.containsKey("notifications")) {
                st.notificationsOn = (Boolean) state.get("notifications");
            }
            if (state.containsKey("adbd_secure")) {
                st.adbdSecure = (Boolean) state.get("adbd_secure");
            }
            if (state.containsKey("other_relay_sessions")) {
                st.otherRelaySessions = ((Long) state.get("other_relay_sessions")).intValue();
            }
            Params params = new Params((Map<String, Object>) c.get("request"));
            String expect = (String) c.get("expect");
            try {
                RelayEnable.check(params, st);
                assertEquals(name, "ok", expect);
            } catch (RequestException e) {
                assertEquals(name, expect, e.code);
                if (c.containsKey("field")) {
                    assertEquals(name, c.get("field"), e.data.get("field"));
                }
                if (c.containsKey("data")) {
                    Map<String, Object> want = (Map<String, Object>) c.get("data");
                    for (Map.Entry<String, Object> kv : want.entrySet()) {
                        assertEquals(name, kv.getValue(), e.data.get(kv.getKey()));
                    }
                }
                codes.add(e.code);
            }
        }
        // (every error the document names is in the fixture)
        assertEquals(java.util.Arrays.asList("bad_request", "busy", "denied", "handshake_required", "opt_in_required", "unavailable"),
                new java.util.ArrayList<>(codes));
    }

    @Test
    public void onlyAnEngBuildIsRefused() {
        assertTrue(RelayEnable.adbdLooksSecure("user"));
        assertTrue(RelayEnable.adbdLooksSecure("userdebug"));
        assertTrue(!RelayEnable.adbdLooksSecure("eng"));
    }

    @Test
    public void theRelaySwitchIsAnOptInThatShowOptInKnows() {
        // (buddy maps opt_in_required / optin "relay" to the phone's switch: hello's optins list it, show_optin shows it)
        assertTrue(io.github.c0decave.axross.companion.protocol.Protocol.OPTINS.contains("relay"));
        assertEquals("relay", io.github.c0decave.axross.companion.protocol.ShowOptIn.parse("relay"));
        assertEquals(null, io.github.c0decave.axross.companion.protocol.ShowOptIn.parse("Relay"));
    }
}
