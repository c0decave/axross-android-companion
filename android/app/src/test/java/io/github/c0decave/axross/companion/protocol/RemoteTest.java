package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import org.junit.Test;

/** Revision 3 (docs/PROTOCOL.md, section 11): the screen stream's and input's rules. */
public class RemoteTest {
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
    public void screenStartDefaultsAndBounds() throws Exception {
        Remote.ScreenStart s = (Remote.ScreenStart) parse("screen.start");
        assertEquals(Remote.CODEC_H264, s.codec);
        assertEquals(1280, s.maxSize);
        assertEquals(4_000_000, s.bitRate);
        assertEquals(30, s.maxFps);
        s = (Remote.ScreenStart) parse("screen.start", "codec", "jpeg", "max_size", 0L, "max_fps", 5L, "quality", 50L);
        assertEquals(Remote.CODEC_JPEG, s.codec);
        assertEquals(0, s.maxSize);
        refused("codec", "screen.start", "codec", "vp9");
        refused("max_size", "screen.start", "max_size", 100L);
        refused("max_size", "screen.start", "max_size", 5000L);
        refused("max_fps", "screen.start", "max_fps", 0L);
        refused("bit_rate", "screen.start", "bit_rate", 1000L);
        assertEquals(Requests.NONE, parse("screen.prepare"));
        assertEquals(Requests.NONE, parse("screen.stop"));
        assertEquals(Requests.NONE, parse("screen.keyframe"));
    }

    @Test
    public void gestures() throws Exception {
        Remote.Gesture tap = (Remote.Gesture) parse("input.tap", "point", Arrays.asList(10L, 20L));
        assertEquals(1, tap.points.size());
        assertEquals(10, tap.points.get(0).x);
        assertEquals(20, tap.points.get(0).y);
        Remote.Gesture lp = (Remote.Gesture) parse("input.long_press", "point", Arrays.asList(1L, 2L), "duration_ms", 900L);
        assertEquals(900, lp.durationMs);
        Remote.Gesture sw = (Remote.Gesture) parse("input.swipe", "points",
                Arrays.asList(Arrays.asList(0L, 0L), Arrays.asList(100L, 200L), Arrays.asList(300L, 400L)), "duration_ms", 250L);
        assertEquals(3, sw.points.size());
        assertEquals(400, sw.points.get(2).y);
        refused("point", "input.tap", "point", Arrays.asList(-1L, 5L));
        refused("point", "input.tap", "point", Arrays.asList(1L));
        refused("point", "input.tap", "point", Arrays.asList(1L, true));
        refused("point", "input.tap", "point", Arrays.asList(1L, 100_001L));
        refused("points", "input.swipe", "points", Collections.singletonList(Arrays.asList(1L, 1L)));
        refused("points", "input.swipe", "points", Arrays.asList("a", "b"));
        refused("duration_ms", "input.long_press", "point", Arrays.asList(1L, 2L), "duration_ms", 100L);
        Object[] many = new Object[65];
        Arrays.fill(many, Arrays.asList(1L, 1L));
        refused("points", "input.swipe", "points", Arrays.asList(many));
    }

    @Test
    public void globalAndText() throws Exception {
        assertEquals("home", ((Remote.Global) parse("input.global", "action", "home")).action);
        refused("action", "input.global", "action", "reboot");
        Remote.TextInput t = (Remote.TextInput) parse("input.text", "text", "héllo 😀");
        assertEquals("héllo 😀", t.text);
        assertFalse(t.append);
        assertTrue(((Remote.TextInput) parse("input.text", "text", "x", "mode", "append")).append);
        refused("text", "input.text", "text", "a\u0000b");
        refused("text", "input.text", "text", "a\ud800b");
        refused("text", "input.text", "text", "");
        refused("mode", "input.text", "text", "x", "mode", "replace_all");
    }

    @Test
    public void clipboardSet() throws Exception {
        assertEquals("hi", ((Remote.TextInput) parse("clipboard.set", "text", "hi")).text);
        refused("text", "clipboard.set", "text", "");
        refused("text", "clipboard.set", "text", "a\u0000");
        assertEquals("clipboard", Remote.optIn("clipboard.set"));
        assertTrue(Remote.handles("clipboard.set"));
        assertFalse(Remote.handles("clipboard.get"));
    }

    @Test
    public void unknownRemoteMethods() {
        try {
            parse("screen.record");
            fail("passed");
        } catch (RequestException e) {
            assertEquals(ErrorCode.UNKNOWN_METHOD, e.code);
        }
        assertEquals("screen", Remote.optIn("screen.start"));
        assertEquals("control", Remote.optIn("input.tap"));
    }

    @Test
    public void mediaFrameLayout() {
        byte[] data = {9, 8, 7};
        byte[] f = Frame.media(5, Remote.TYPE_H264, Remote.FLAG_KEY, 0x0102030405L, data, 0, 3);
        byte[] want = {
            0, 0, 0, 18, 3, // length (kind + 14 + 3), kind MEDIA
            0, 0, 0, 5, 2, 1, // stream, type, flags
            0, 0, 0, 1, 2, 3, 4, 5, // pts_us
            9, 8, 7,
        };
        assertArrayEquals(want, f);
        try {
            Frame.media(0, 1, 0, 0, data, 0, 3);
            fail("stream 0");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void aClientCannotSendMedia() throws Exception {
        byte[] f = Frame.media(1, Remote.TYPE_JPEG, Remote.FLAG_KEY, 0, new byte[1], 0, 1);
        try {
            Frame.read(new java.io.ByteArrayInputStream(f), Frame.MAX_LENGTH);
            fail("a MEDIA frame was read from a client");
        } catch (ProtocolException expected) {
            // ok: an unknown kind for a reader is a broken stream
        }
    }

    @Test
    public void inputLimiter() {
        long[] now = {1000};
        Remote.InputLimiter l = new Remote.InputLimiter(() -> now[0]);
        for (int i = 0; i < Remote.INPUTS_PER_SECOND; i++) {
            assertEquals(0, l.tryAcquire());
        }
        long wait = l.tryAcquire();
        assertTrue(wait > 0 && wait <= 1000);
        now[0] += 1000;
        assertEquals(0, l.tryAcquire());
    }

    @Test
    public void streamSizes() {
        assertArrayEquals(new int[] {576, 1280}, Remote.streamSize(1080, 2400, 1280));
        assertArrayEquals(new int[] {1080, 2400}, Remote.streamSize(1080, 2400, 0));
        assertArrayEquals(new int[] {2400, 1080}, Remote.streamSize(2400, 1080, 4096));
        int[] odd = Remote.streamSize(1001, 333, 0);
        assertEquals(0, odd[0] % 2);
        assertEquals(0, odd[1] % 2);
    }

    /** A client that does not read: media frames are dropped, never piled up, never block. */
    @Test
    public void mediaIsDroppedNotQueuedForASlowClient() throws Exception {
        try (Wire w = new Wire()) {
            Session s = w.start(new Session.Handler() {
                @Override
                public Map<String, Object> hello(Session session, Requests.Hello hello) {
                    return Json.obj();
                }

                @Override
                public void handle(Session session, Session.Call call) {
                }

                @Override
                public void closed(Session session) {
                }
            });
            byte[] big = new byte[1024 * 1024];
            int queued = 0;
            int dropped = 0;
            long start = System.currentTimeMillis();
            for (int i = 0; i < 40; i++) {
                if (s.media(Frame.media(1, Remote.TYPE_JPEG, Remote.FLAG_KEY, i, big, 0, big.length))) {
                    queued++;
                } else {
                    dropped++;
                }
            }
            assertTrue("never blocks", System.currentTimeMillis() - start < 2000);
            assertTrue("some dropped (" + queued + " queued)", dropped > 0);
            // what is queued and in the socket's buffers stays bounded
            assertTrue("bounded (" + queued + " queued)", queued <= Remote.MAX_QUEUED_MEDIA + 16);
            assertTrue(s.isOpen());
        }
    }
}
