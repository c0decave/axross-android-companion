package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/** axross-android-buddy review 1, L16: the companion's side of it. */
public class ReviewOneTest {
    private static Remote.Gesture parse(String method, Object... kv) throws RequestException {
        return (Remote.Gesture) Requests.parse(method, new Params(Json.obj(kv)));
    }

    private static void outside(Remote.Gesture g, int w, int h, String field) {
        try {
            Remote.checkInside(g, w, h);
            fail("passed");
        } catch (RequestException e) {
            assertEquals(ErrorCode.BAD_REQUEST, e.code);
            assertEquals(field, e.data.get("field"));
        }
    }

    /** Points are checked against the display, not only against 100000. */
    @Test
    public void pointsMustBeOnTheDisplay() throws Exception {
        Remote.Gesture tap = parse("input.tap", "point", Arrays.asList(1079L, 2399L));
        Remote.checkInside(tap, 1080, 2400);
        outside(parse("input.tap", "point", Arrays.asList(1080L, 0L)), 1080, 2400, "point");
        outside(parse("input.tap", "point", Arrays.asList(0L, 2400L)), 1080, 2400, "point");
        Remote.Gesture swipe = parse("input.swipe", "points",
                Arrays.asList(Arrays.asList(10L, 10L), Arrays.asList(5000L, 10L)));
        outside(swipe, 1080, 2400, "points");
        // (a display of unknown size takes nothing)
        outside(tap, 0, 0, "point");
    }

    /** clipboard.set has a budget of its own: 2 a second. */
    @Test
    public void clipboardIsRateLimited() {
        long[] now = {1000};
        Remote.InputLimiter l = new Remote.InputLimiter(() -> now[0], Remote.CLIPBOARD_PER_SECOND);
        assertEquals(0, l.tryAcquire());
        assertEquals(0, l.tryAcquire());
        assertTrue(l.tryAcquire() > 0);
        now[0] += 1000;
        assertEquals(0, l.tryAcquire());
        // the input budget stays 50
        Remote.InputLimiter in = new Remote.InputLimiter(() -> now[0]);
        for (int i = 0; i < Remote.INPUTS_PER_SECOND; i++) {
            assertEquals(0, in.tryAcquire());
        }
        assertTrue(in.tryAcquire() > 0);
    }

    /**
     * The slow-reader clock runs from the first frame waiting, not from when
     * the writer fell idle: after a quiet minute a burst of events is not a
     * slow reader.
     */
    @Test
    public void aQuietMinuteIsNotASlowReader() throws Exception {
        AtomicLong clock = new AtomicLong(1_000_000);
        Session.clock = clock::get;
        try (Wire w = new Wire()) {
            w.start(new SessionTest.Echo());
            w.handshake();
            // (the writer is idle now; a minute and more passes)
            Thread.sleep(200);
            clock.addAndGet(Protocol.SLOW_READER_MS + 1_000);
            int n = 200;
            for (int i = 0; i < n; i++) {
                w.session.event("messages.changed", Json.obj("i", (long) i));
            }
            for (int i = 0; i < n; i++) {
                Map<String, Object> ev = w.nextJson();
                assertEquals(Json.write(ev), "messages.changed", ev.get("event"));
            }
            assertTrue("closed as a slow reader", w.session.isOpen());
        } finally {
            Session.clock = () -> System.nanoTime() / 1_000_000L;
        }
    }
}
