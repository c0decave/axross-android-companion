package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** Revision 5, companion 0.3.1: mms.thumbnail's sizes, thread.open's URI. */
public class ThumbsTest {
    /** The longest side at most what was asked; the aspect kept; never larger. */
    @Test
    public void fit() {
        assertArrayEquals(new int[] {320, 240}, Thumbs.fit(4000, 3000, 320));
        assertArrayEquals(new int[] {180, 320}, Thumbs.fit(1080, 1920, 320));
        assertArrayEquals(new int[] {200, 100}, Thumbs.fit(200, 100, 320));
        assertArrayEquals(new int[] {320, 1}, Thumbs.fit(10000, 10, 320));
        assertArrayEquals(new int[] {0, 0}, Thumbs.fit(0, 100, 320));
        assertArrayEquals(new int[] {0, 0}, Thumbs.fit(100, -1, 320));
    }

    /** Sampled to at least the size asked (then scaled exactly), never past the cap. */
    @Test
    public void sampleSize() {
        assertEquals(8, Thumbs.sampleSize(4000, 3000, 320));
        assertEquals(1, Thumbs.sampleSize(300, 200, 320));
        assertEquals(2, Thumbs.sampleSize(1280, 720, 640));
        assertTrue(4000 / Thumbs.sampleSize(4000, 3000, 320) >= 320);
        assertTrue(40000 / Thumbs.sampleSize(40000, 30000, 1024) <= Thumbs.MAX_DECODED_SIDE);
        assertEquals(1, Thumbs.sampleSize(0, 0, 320));
    }

    @Test
    public void pictures() {
        assertTrue(Thumbs.picture("image/jpeg"));
        assertTrue(Thumbs.picture("IMAGE/PNG"));
        assertFalse(Thumbs.picture("video/mp4"));
        assertFalse(Thumbs.picture("text/plain"));
        assertFalse(Thumbs.picture(null));
    }

    @Test
    public void conversationUri() {
        assertEquals("content://mms-sms/conversations/5", Thumbs.conversationUri(5));
    }

    /** The parameters: part_id needed, max_side 64..1024 (320 when left out). */
    @Test
    public void parameters() throws RequestException {
        Requests.Thumbnail t = (Requests.Thumbnail) Requests.parse("mms.thumbnail",
                new Params(Json.obj("part_id", 301L)));
        assertEquals(301L, t.partId);
        assertEquals(Thumbs.DEFAULT_SIDE, t.maxSide);
        t = (Requests.Thumbnail) Requests.parse("mms.thumbnail",
                new Params(Json.obj("part_id", 301L, "max_side", 1024L)));
        assertEquals(1024, t.maxSide);
        List<Map<String, Object>> bads = Arrays.asList(
                Json.obj(), Json.obj("part_id", 0L), Json.obj("part_id", 301L, "max_side", 32L),
                Json.obj("part_id", 301L, "max_side", 4096L));
        for (Map<String, Object> bad : bads) {
            try {
                Requests.parse("mms.thumbnail", new Params(bad));
                throw new AssertionError("taken: " + bad);
            } catch (RequestException e) {
                assertEquals(ErrorCode.BAD_REQUEST, e.code);
            }
        }
        assertEquals(5L, Requests.parse("thread.open", new Params(Json.obj("thread_id", 5L))));
        assertTrue(Protocol.CAPABILITIES.contains("mms.thumbnail"));
        assertTrue(Protocol.CAPABILITIES.contains("thread.open"));
    }
}
