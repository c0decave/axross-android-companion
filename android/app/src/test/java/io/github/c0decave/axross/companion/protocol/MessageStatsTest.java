package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Map;
import org.junit.Test;

/** Revision 5: messages.stats' counts (AOSP's message_count rule, the restricted views). */
public class MessageStatsTest {
    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(Map<String, Object> m, String k) {
        return (Map<String, Object>) m.get(k);
    }

    @Test
    public void theRuleOfMessageCount() {
        assertTrue(MessageStats.smsCounted(1));
        assertTrue(MessageStats.smsCounted(5));
        assertFalse(MessageStats.smsCounted(3));
        assertTrue(MessageStats.mmsCounted(1, 132));
        assertTrue(MessageStats.mmsCounted(2, 128));
        assertTrue(MessageStats.mmsCounted(1, 130));
        assertFalse(MessageStats.mmsCounted(3, 128));
        assertFalse(MessageStats.mmsCounted(1, 134));
        assertFalse(MessageStats.mmsCounted(1, 136));
        assertTrue(MessageStats.mmsListed(null));
        assertTrue(MessageStats.mmsListed(130));
        assertFalse(MessageStats.mmsListed(134));
        assertFalse(MessageStats.mmsListed(136));
    }

    /**
     * A restricted reader: the provider counts drafts-free messages in
     * message_count, the companion sees only inbox and sent - the rest is
     * "hidden". A thread with count 0 and nothing readable is "empty" (RCS
     * on Google Messages); orphans are counted, never placed.
     */
    @Test
    public void whatIsHiddenAndWhy() {
        MessageStats s = new MessageStats();
        // thread 1: 3 counted, 2 readable (a failed SMS hidden)
        s.thread(1, 3, false, true);
        // thread 2: an RCS chat - in the threads table, nothing in the store
        s.thread(2, 0, false, true);
        // thread 3: only an MMS not downloaded yet (pdu_restricted hides it)
        s.thread(3, 1, true, false);
        s.sms(1L, 1, 1000, 1L);
        s.sms(1L, 2, 2000, 1L);
        // an orphan SMS (thread 9 is not in the table) and one without a thread
        s.sms(9L, 1, 3000, -1L);
        s.sms(null, 1, 0, null);
        // an MMS delivery report in thread 1: listed no more, not counted
        s.mms(1L, 1, 134, 5, 1L);
        Map<String, Object> r = s.result(Json.obj("restricted", true));
        Map<String, Object> t = obj(r, "threads");
        assertEquals(3L, t.get("total"));
        assertEquals(4L, t.get("message_count_sum"));
        assertEquals(1L, t.get("count_zero"));
        assertEquals(1L, t.get("empty"));
        assertEquals(1L, t.get("none_readable"));
        assertEquals(1L, t.get("partly_readable"));
        assertEquals(1L, t.get("archived"));
        assertEquals(1L, t.get("no_recipients"));
        assertEquals(2L, r.get("hidden"));
        Map<String, Object> sms = obj(r, "sms");
        assertEquals(4L, sms.get("total"));
        assertEquals(3L, obj(sms, "by_type").get("1"));
        assertEquals(1L, obj(sms, "sub_ids").get("unknown"));
        assertEquals(1L, sms.get("date_zero"));
        assertEquals(1L, sms.get("no_thread"));
        Map<String, Object> mms = obj(r, "mms");
        assertEquals(1L, mms.get("total"));
        assertEquals(0L, mms.get("listed"));
        assertEquals(1L, obj(mms, "by_type").get("134"));
        Map<String, Object> o = obj(r, "orphans");
        assertEquals(1L, o.get("threads"));
        assertEquals(2L, o.get("messages"));
        assertEquals(Arrays.asList(9L), s.orphanThreads());
        assertEquals(true, r.get("restricted"));
        // (counts only: the answer as JSON has no text of any message)
        String json = Json.write(r);
        assertFalse(json, json.contains("body"));
    }

    @Test
    public void hiddenIsNeverNegative() {
        MessageStats s = new MessageStats();
        // (a stale message_count below what can be read)
        s.thread(1, 1, false, true);
        s.sms(1L, 1, 1, 1L);
        s.sms(1L, 1, 2, 1L);
        assertEquals(0L, s.hidden());
    }

    /** threads.list: the table's threads first, then the orphans, paged by offset. */
    @Test
    public void orphanThreadsComeAfterTheTable() {
        assertArrayEquals(new int[] {0, 0}, MessageStats.orphanRange(10, 3, 0, 5));
        assertArrayEquals(new int[] {0, 2}, MessageStats.orphanRange(10, 3, 5, 7));
        assertArrayEquals(new int[] {0, 3}, MessageStats.orphanRange(10, 3, 10, 5));
        assertArrayEquals(new int[] {2, 3}, MessageStats.orphanRange(10, 3, 12, 5));
        assertArrayEquals(new int[] {3, 3}, MessageStats.orphanRange(10, 3, 20, 5));
        assertArrayEquals(new int[] {0, 1}, MessageStats.orphanRange(0, 1, 0, 200));
    }
}
