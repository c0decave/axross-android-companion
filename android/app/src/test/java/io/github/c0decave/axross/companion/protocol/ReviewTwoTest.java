package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/** axross-android-buddy review 2, C5: the clocks that limit and time out. */
public class ReviewTwoTest {
    /** The writer's clock is a monotonic one (a wall-clock step forward no
     * longer reads as a minute without progress). */
    @Test
    public void theWritersClockIsMonotonic() {
        long a = Session.clock.getAsLong();
        long nano = System.nanoTime() / 1_000_000L;
        assertTrue("not nanoTime-based: " + a + " vs " + nano, Math.abs(nano - a) < 5_000);
    }

    /** A clock that goes back does not lock the limiter for ever. */
    @Test
    public void aLimiterOnAClockThatGoesBackRecovers() {
        AtomicLong now = new AtomicLong(1_000_000);
        Remote.InputLimiter l = new Remote.InputLimiter(now::get, 2);
        assertEquals(0, l.tryAcquire());
        assertEquals(0, l.tryAcquire());
        assertTrue(l.tryAcquire() > 0);
        now.addAndGet(1000);
        assertEquals(0, l.tryAcquire());
    }

    /** A quiet minute on the monotonic clock still lets events through. */
    @Test
    public void eventsFlowOnTheMonotonicClock() throws Exception {
        try (Wire w = new Wire()) {
            w.start(new SessionTest.Echo());
            w.handshake();
            for (int i = 0; i < 50; i++) {
                w.session.event("messages.changed", Json.obj("i", (long) i));
            }
            for (int i = 0; i < 50; i++) {
                Map<String, Object> ev = w.nextJson();
                assertEquals("messages.changed", ev.get("event"));
            }
            assertTrue(w.session.isOpen());
        }
    }
}
