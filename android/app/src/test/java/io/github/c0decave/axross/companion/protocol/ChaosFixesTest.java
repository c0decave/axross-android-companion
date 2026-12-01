package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;

/** The buddy's chaos review: what the companion must do on a flaky link. */
public class ChaosFixesTest {
    private static Map<String, Object> req(long id, String method, Map<String, Object> params) {
        return Json.obj("id", id, "method", method, "params", params);
    }

    private static String code(Map<String, Object> r) {
        Object e = r.get("error");
        return e == null ? null : (String) ((Map<?, ?>) e).get("code");
    }

    /**
     * BUG-15: input that arrives (a stalled link let go) past its
     * "not_after_ms" is refused as expired and never handed to the handler;
     * in time, it is done.
     */
    @Test
    public void lateInputIsRefusedNotDone() throws Exception {
        AtomicLong clock = new AtomicLong(5_000_000);
        Session.clock = clock::get;
        try (Wire w = new Wire()) {
            SessionTest.Echo echo = new SessionTest.Echo();
            w.start(echo);
            w.handshake();
            clock.addAndGet(2_000);
            w.send(req(3, "input.tap", Json.obj("point", Arrays.asList(10L, 10L), "not_after_ms", 1_500L)));
            Map<String, Object> r = w.nextJson();
            assertEquals("expired", code(r));
            assertNull("the handler saw it", echo.lastCall);
            w.send(req(4, "input.tap", Json.obj("point", Arrays.asList(10L, 10L), "not_after_ms", 2_500L)));
            r = w.nextJson();
            assertEquals(Boolean.TRUE, r.get("ok"));
            assertEquals("input.tap", echo.lastCall.method);
            // without it: done as before
            w.send(req(5, "input.tap", Json.obj("point", Arrays.asList(10L, 10L))));
            assertEquals(Boolean.TRUE, w.nextJson().get("ok"));
            // a bad value is a bad request
            w.send(req(6, "input.tap", Json.obj("point", Arrays.asList(10L, 10L), "not_after_ms", "soon")));
            assertEquals("bad_request", code(w.nextJson()));
        } finally {
            Session.clock = () -> System.nanoTime() / 1_000_000L;
        }
    }

    @Test
    public void theCapabilityIsSaid() {
        assertTrue(Protocol.CAPABILITIES.contains("input.expiry"));
    }

    /**
     * BUG-08: hello names the session; it counts as open (its requests may
     * still arrive) exactly while its reader runs.
     */
    @Test
    public void aSessionIsOpenWhileItsReaderRuns() throws Exception {
        String name;
        Wire w = new Wire();
        try {
            w.start(new SessionTest.Echo());
            Map<String, Object> hello = w.handshake();
            name = (String) hello.get("session");
            assertEquals(w.session.name(), name);
            assertTrue(name.startsWith(Session.INSTANCE + ":"));
            assertTrue(Session.reading().contains(name));
        } finally {
            w.close();
        }
        long until = System.currentTimeMillis() + 5_000;
        while (Session.reading().contains(name) && System.currentTimeMillis() < until) {
            Thread.sleep(20);
        }
        assertTrue("still reading after its connection ended", !Session.reading().contains(name));
    }

    /** Review 3, N3-M1: ping's answer carries what the handler adds (the switches). */
    @Test
    @SuppressWarnings("unchecked")
    public void pingCarriesTheHandlersState() throws Exception {
        try (Wire w = new Wire()) {
            w.start(new SessionTest.Echo() {
                @Override
                public Map<String, Object> pingState(Session session) {
                    return Json.obj("optins", Json.obj("control", false));
                }
            });
            w.handshake();
            w.send(req(3, "ping", Json.obj()));
            Map<String, Object> r = w.nextJson();
            Map<String, Object> result = (Map<String, Object>) r.get("result");
            assertTrue(result.containsKey("time"));
            assertEquals(Boolean.FALSE, ((Map<?, ?>) result.get("optins")).get("control"));
        }
    }
}
