package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.junit.Test;

/** Revision 5 (docs/PROTOCOL.md, section 13): adapt, clock, the age limit, touch strokes. */
public class RevisionFiveTest {
    private static Object parse(String method, Object... kv) throws RequestException {
        return Requests.parse(method, new Params(Json.obj(kv)));
    }

    private static void refused(String field, String method, Object... kv) {
        try {
            parse(method, kv);
            fail(method + " passed");
        } catch (RequestException e) {
            assertEquals(method, ErrorCode.BAD_REQUEST, e.code);
            assertEquals(method, field, e.data.get("field"));
        }
    }

    @Test
    public void revisionAndCapabilities() {
        assertEquals(5, Protocol.REVISION);
        assertTrue(Protocol.CAPABILITIES.containsAll(Arrays.asList(
                "screen.lowlatency", "screen.adapt", "screen.clock", "screen.maxage", "input.touch")));
        assertEquals("screen", Remote.optIn("screen.adapt"));
        assertEquals("screen", Remote.optIn("screen.clock"));
        assertEquals("control", Remote.optIn("input.touch"));
        assertTrue(Remote.handles("screen.adapt"));
        assertTrue(Remote.handles("screen.clock"));
        assertTrue(Remote.handles("input.touch"));
        assertFalse(Messenger.handles("input.touch"));
        assertEquals(200, Remote.MAX_MEDIA_AGE_MS);
        assertEquals(240, Remote.TOUCHES_PER_SECOND);
        assertEquals(4, Remote.ADAPTS_PER_SECOND);
    }

    @Test
    public void adaptChecksItsParameters() throws Exception {
        Remote.Adapt a = (Remote.Adapt) parse("screen.adapt", "bit_rate", 2_000_000L);
        assertEquals(2_000_000, a.bitRate);
        assertEquals(-1, a.maxSize);
        assertEquals(-1, a.maxFps);
        assertArrayEquals(new int[] {2_000_000, 1280, 30}, a.applyTo(4_000_000, 1280, 30));
        a = (Remote.Adapt) parse("screen.adapt", "max_size", 0L, "max_fps", 60L);
        assertArrayEquals(new int[] {4_000_000, 0, 60}, a.applyTo(4_000_000, 1280, 30));
        a = (Remote.Adapt) parse("screen.adapt");
        assertArrayEquals(new int[] {4_000_000, 720, 24}, a.applyTo(4_000_000, 720, 24));
        a = (Remote.Adapt) parse("screen.adapt", "bit_rate", 250_000L, "max_size", 320L, "max_fps", 1L);
        assertArrayEquals(new int[] {250_000, 320, 1}, a.applyTo(1, 2, 3));
        a = (Remote.Adapt) parse("screen.adapt", "bit_rate", 32_000_000L, "max_size", 4096L, "max_fps", 60L);
        assertArrayEquals(new int[] {32_000_000, 4096, 60}, a.applyTo(1, 2, 3));
        refused("bit_rate", "screen.adapt", "bit_rate", 249_999L);
        refused("bit_rate", "screen.adapt", "bit_rate", 32_000_001L);
        refused("bit_rate", "screen.adapt", "bit_rate", "fast");
        refused("max_size", "screen.adapt", "max_size", 319L);
        refused("max_size", "screen.adapt", "max_size", 1L);
        refused("max_size", "screen.adapt", "max_size", 4097L);
        refused("max_size", "screen.adapt", "max_size", -1L);
        refused("max_fps", "screen.adapt", "max_fps", 0L);
        refused("max_fps", "screen.adapt", "max_fps", 61L);
        assertSame(Requests.NONE, parse("screen.clock"));
    }

    @Test
    public void touchChecksItsParameters() throws Exception {
        for (String action : Remote.TOUCH_ACTIONS) {
            Remote.Touch t = (Remote.Touch) parse("input.touch", "action", action, "point", Arrays.asList(3L, 4L));
            assertEquals(action, t.action);
            assertEquals(3, t.point.x);
            assertEquals(4, t.point.y);
        }
        refused("action", "input.touch", "action", "press", "point", Arrays.asList(3L, 4L));
        refused("action", "input.touch", "point", Arrays.asList(3L, 4L));
        refused("point", "input.touch", "action", "down");
        refused("point", "input.touch", "action", "down", "point", Arrays.asList(-1L, 4L));
        refused("point", "input.touch", "action", "down", "point", Arrays.asList(1L, 100_001L));
        Remote.Touch t = (Remote.Touch) parse("input.touch", "action", "move", "point", Arrays.asList(1079L, 2399L));
        try {
            Remote.checkInside(t.point, 1080, 2400, "point");
            Remote.checkInside(t.point, 1080, 2399, "point");
            fail("outside");
        } catch (RequestException e) {
            assertEquals("point", e.data.get("field"));
        }
    }

    // -- the writer's age limit -------------------------------------------------------------

    @Test
    public void ageLimitDropsOldFramesThenDeltasUntilAKey() {
        MediaAge age = new MediaAge(200);
        assertEquals(MediaAge.SEND, age.take(0, true, 200));
        assertEquals(MediaAge.SEND, age.take(100, false, 300));
        assertFalse(age.waitingForKey());
        assertEquals(MediaAge.DROP_AGED, age.take(100, false, 301));
        assertTrue(age.waitingForKey());
        assertEquals(MediaAge.DROP_UNTIL_KEY, age.take(300, false, 310));
        assertEquals(MediaAge.DROP_UNTIL_KEY, age.take(305, false, 311));
        // a key frame that is itself too old is dropped as well
        assertEquals(MediaAge.DROP_AGED, age.take(0, true, 312));
        assertEquals(MediaAge.SEND, age.take(310, true, 312));
        assertFalse(age.waitingForKey());
        assertEquals(MediaAge.SEND, age.take(311, false, 320));
        // JPEG: every picture is a key frame, only the old one goes
        MediaAge jpeg = new MediaAge(200);
        assertEquals(MediaAge.DROP_AGED, jpeg.take(0, true, 1000));
        assertEquals(MediaAge.SEND, jpeg.take(900, true, 1000));
    }

    private static Session.Handler quietHandler(AtomicBoolean handled) {
        return new Session.Handler() {
            @Override
            public Map<String, Object> hello(Session session, Requests.Hello hello) {
                return Json.obj();
            }

            @Override
            public void arrived(Session session, Session.Call call) {
                if ("screen.clock".equals(call.method)) {
                    call.ok(Json.obj("now_us", 7L));
                }
            }

            @Override
            public void handle(Session session, Session.Call call) {
                handled.set(true);
                call.ok(Json.obj());
            }

            @Override
            public void closed(Session session) {
            }
        };
    }

    /** A frame that waited longer than 200 ms is dropped by the writer, and the stream told. */
    @Test
    public void theWriterDropsOldMedia() throws Exception {
        LongSupplier was = Session.clock;
        // (every reading of the clock is 250 ms later: whatever the writer
        // takes has waited too long)
        AtomicLong t = new AtomicLong();
        Session.clock = () -> t.addAndGet(250);
        try (Wire w = new Wire()) {
            Session s = w.start(quietHandler(new AtomicBoolean()));
            CountDownLatch three = new CountDownLatch(3);
            AtomicInteger aged = new AtomicInteger();
            s.onMediaDropped(verdict -> {
                if (verdict == MediaAge.DROP_AGED) {
                    aged.incrementAndGet();
                }
                three.countDown();
            });
            for (int i = 0; i < 3; i++) {
                assertTrue(s.media(Frame.media(1, Remote.TYPE_JPEG, Remote.FLAG_KEY, i, new byte[10], 0, 10)));
            }
            assertTrue("dropped by the writer", three.await(10, TimeUnit.SECONDS));
            assertEquals(3, aged.get());
        } finally {
            Session.clock = was;
        }
    }

    /** A fresh frame goes, the listener hears nothing. */
    @Test
    public void theWriterSendsFreshMedia() throws Exception {
        try (Wire w = new Wire()) {
            Session s = w.start(quietHandler(new AtomicBoolean()));
            AtomicInteger drops = new AtomicInteger();
            s.onMediaDropped(verdict -> drops.incrementAndGet());
            assertTrue(s.media(Frame.media(1, Remote.TYPE_H264, Remote.FLAG_KEY, 5, new byte[] {1, 2}, 0, 2)));
            // (read as bytes: a reader of client frames refuses MEDIA)
            byte[] head = new byte[11];
            int n = 0;
            while (n < head.length) {
                int r = w.in.read(head, n, head.length - n);
                assertTrue("the frame came", r > 0);
                n += r;
            }
            assertEquals(Frame.KIND_MEDIA, head[4]);
            assertEquals(Remote.FLAG_KEY, head[10]);
            assertEquals(0, drops.get());
        }
    }

    /** A call the handler answers on arrival (screen.clock, input.touch) is not handled again. */
    @Test
    public void answeredOnArrivalIsNotQueued() throws Exception {
        try (Wire w = new Wire()) {
            AtomicBoolean handled = new AtomicBoolean();
            w.start(quietHandler(handled));
            w.handshake();
            w.send(Json.obj("id", 3L, "method", "screen.clock", "params", Json.obj()));
            Map<String, Object> r = w.nextJson();
            assertEquals(3L, r.get("id"));
            assertEquals(true, r.get("ok"));
            assertEquals(7L, ((Map<?, ?>) r.get("result")).get("now_us"));
            // (a ping after it is answered after it: the session goes on)
            w.send(Json.obj("id", 4L, "method", "ping", "params", Json.obj()));
            assertEquals(4L, w.nextJson().get("id"));
            assertFalse("handled twice", handled.get());
        }
    }

    // -- input.touch's stroke ---------------------------------------------------------------

    private static void assertSegment(TouchStroke.Segment s, boolean first, int fx, int fy, int tx, int ty, long ms,
            boolean more) {
        assertNotNull("a segment", s);
        assertEquals(s.toString(), first, s.first);
        assertEquals(s.toString(), fx, s.fromX);
        assertEquals(s.toString(), fy, s.fromY);
        assertEquals(s.toString(), tx, s.toX);
        assertEquals(s.toString(), ty, s.toY);
        assertEquals(s.toString(), ms, s.durationMs);
        assertEquals(s.toString(), more, s.willContinue);
    }

    private static void refusedTouch(TouchStroke st, long owner, String action) {
        try {
            st.event(owner, action, 1, 1, 0);
            fail(action + " taken");
        } catch (RequestException e) {
            assertEquals(ErrorCode.BAD_REQUEST, e.code);
            assertEquals("action", e.data.get("field"));
        }
    }

    @Test
    public void aStrokeIsPlayedInSegmentsOneAfterAnother() throws Exception {
        TouchStroke st = new TouchStroke();
        TouchStroke.Segment down = st.event(1, "down", 100, 200, 1000);
        assertSegment(down, true, 100, 200, 100, 200, 1, true);
        assertTrue(st.active());
        // moves while the down is played wait, merged into one to the newest point
        assertNull(st.event(1, "move", 110, 210, 1010));
        assertNull(st.event(1, "move", 120, 220, 1020));
        TouchStroke.Segment move = st.done(down.stroke, true);
        assertSegment(move, false, 100, 200, 120, 220, 20, true);
        assertEquals(down.stroke, move.stroke);
        // nothing waits: the next move goes at once, its duration clamped
        assertNull(st.done(move.stroke, true));
        TouchStroke.Segment slow = st.event(1, "move", 130, 230, 1520);
        assertSegment(slow, false, 120, 220, 130, 230, 100, true);
        assertNull(st.event(1, "up", 140, 240, 1520));
        TouchStroke.Segment up = st.done(slow.stroke, true);
        assertSegment(up, false, 130, 230, 140, 240, 1, false);
        assertFalse(st.active());
        assertNull(st.done(up.stroke, true));
        // the stroke is over: a move is refused
        refusedTouch(st, 1, "move");
        refusedTouch(st, 1, "up");
        assertNull(st.event(1, "cancel", 0, 0, 2000));
    }

    @Test
    public void anUpMergesTheMovesBeforeIt() throws Exception {
        TouchStroke st = new TouchStroke();
        TouchStroke.Segment down = st.event(1, "down", 0, 0, 0);
        assertNull(st.event(1, "move", 5, 5, 10));
        assertNull(st.event(1, "up", 9, 9, 30));
        assertSegment(st.done(down.stroke, true), false, 0, 0, 9, 9, 30, false);
    }

    @Test
    public void cancelEndsWhereItIs() throws Exception {
        TouchStroke st = new TouchStroke();
        TouchStroke.Segment down = st.event(1, "down", 10, 10, 0);
        assertNull(st.done(down.stroke, true));
        TouchStroke.Segment move = st.event(1, "move", 20, 20, 16);
        assertSegment(move, false, 10, 10, 20, 20, 16, true);
        assertNull(st.event(1, "move", 30, 30, 32));
        assertNull(st.event(1, "cancel", 99, 99, 40));
        // (the waiting move is dropped: the stroke ends at its last point)
        assertSegment(st.done(move.stroke, true), false, 20, 20, 20, 20, 24, false);
    }

    @Test
    public void withoutADownMovesAreRefused() throws Exception {
        TouchStroke st = new TouchStroke();
        refusedTouch(st, 1, "move");
        refusedTouch(st, 1, "up");
        assertNull(st.event(1, "cancel", 1, 1, 0));
        assertFalse(st.active());
        // another session's stroke is not this one's
        st.event(1, "down", 1, 1, 0);
        refusedTouch(st, 2, "move");
        refusedTouch(st, 2, "up");
        assertNull(st.event(2, "cancel", 1, 1, 0));
        assertTrue(st.active());
    }

    @Test
    public void aNewDownEndsTheStrokeBefore() throws Exception {
        TouchStroke st = new TouchStroke();
        TouchStroke.Segment first = st.event(1, "down", 1, 1, 0);
        assertNull(st.event(1, "move", 2, 2, 5));
        TouchStroke.Segment second = st.event(2, "down", 50, 50, 10);
        assertSegment(second, true, 50, 50, 50, 50, 1, true);
        assertTrue(second.stroke != first.stroke);
        // the first stroke's late callbacks change nothing
        assertNull(st.done(first.stroke, false));
        assertNull(st.done(first.stroke, true));
        refusedTouch(st, 1, "move");
        assertNull(st.event(2, "move", 60, 60, 20));
        assertSegment(st.done(second.stroke, true), false, 50, 50, 60, 60, 10, true);
    }

    @Test
    public void aStrokeAndroidCancelledIsIgnoredUntilItsEnd() throws Exception {
        TouchStroke st = new TouchStroke();
        TouchStroke.Segment down = st.event(1, "down", 1, 1, 0);
        assertNull(st.event(1, "move", 2, 2, 5));
        assertNull(st.done(down.stroke, false));
        assertNull(st.event(1, "move", 3, 3, 10));
        assertNull(st.event(1, "up", 4, 4, 15));
        assertFalse(st.active());
        refusedTouch(st, 1, "move");
        assertSegment(st.event(1, "down", 5, 5, 20), true, 5, 5, 5, 5, 1, true);
    }

    @Test
    public void anIdleStrokeIsEnded() throws Exception {
        TouchStroke st = new TouchStroke();
        TouchStroke.Segment down = st.event(1, "down", 7, 8, 1000);
        assertNull(st.done(down.stroke, true));
        assertNull(st.idle(3999));
        TouchStroke.Segment end = st.idle(4000);
        assertSegment(end, false, 7, 8, 7, 8, 100, false);
        assertFalse(st.active());
        assertNull(st.idle(9000));
    }

    @Test
    public void aClosedSessionsStrokeIsEnded() throws Exception {
        TouchStroke st = new TouchStroke();
        TouchStroke.Segment down = st.event(1, "down", 7, 8, 0);
        assertNull(st.closed(2, 5));
        assertTrue(st.active());
        assertNull(st.closed(1, 5));
        assertFalse(st.active());
        assertSegment(st.done(down.stroke, true), false, 7, 8, 7, 8, 5, false);
    }
}
