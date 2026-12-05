package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.Test;

/** Revision 5: the kept chat copy (switch chat_copy) - limits, de-duplication, paging, the stored form. */
public class ChatStoreTest {
    static final String GM = "com.google.android.apps.messaging";
    static final long NOW = 1_800_000_000_000L;

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> messages(Map<String, Object> page) {
        return (List<Map<String, Object>>) (List<?>) page.get("messages");
    }

    @Test
    public void aNotificationsRepeatedMessagesAreKeptOnce() {
        ChatStore s = new ChatStore();
        String c = s.conversation(GM, "shortcut-1");
        assertTrue(s.add(GM, c, "Ada", "Ada", "hi", NOW - 2000, false, NOW));
        // (the next notification shows the first message again, and a new one)
        assertFalse(s.add(GM, c, "Ada", "Ada", "hi", NOW - 2000, false, NOW));
        assertTrue(s.add(GM, c, "Ada", null, "hello back", NOW - 1000, false, NOW));
        assertEquals(2, s.size());
        Map<String, Object> p = s.page(10, 0, NOW);
        List<Map<String, Object>> m = messages(p);
        assertEquals("hello back", m.get(0).get("text"));
        // (no sender: the phone's own user)
        assertEquals(Json.NULL, m.get(0).get("sender"));
        assertEquals(Json.NULL, p.get("next"));
        assertEquals(2L, p.get("kept"));
    }

    @Test
    public void onlyTheSmsAppsAndRealMessagesAreKept() {
        ChatStore s = new ChatStore();
        assertFalse(s.add("com.whatsapp", "c", "t", "a", "x", NOW, false, NOW));
        assertFalse(s.add(GM, "c", "t", "a", "", NOW, false, NOW));
        assertFalse(s.add(GM, "c", "t", "a", null, NOW, false, NOW));
        assertFalse(s.add(GM, "c", "t", "a", "x", 0, false, NOW));
        // (older than the keeping time, or far in the future)
        assertFalse(s.add(GM, "c", "t", "a", "x", NOW - ChatStore.KEEP_MS - 1, false, NOW));
        assertFalse(s.add(GM, "c", "t", "a", "x", NOW + 2L * 24 * 3600 * 1000, false, NOW));
        assertEquals(0, s.size());
    }

    @Test
    public void limitsHold() {
        ChatStore s = new ChatStore();
        for (int i = 0; i < ChatStore.MAX_MESSAGES + 10; i++) {
            assertTrue(s.add(GM, "c", "t", "a", "m" + i, NOW - 100_000 + i, false, NOW));
        }
        assertEquals(ChatStore.MAX_MESSAGES, s.size());
        // (the oldest went)
        Map<String, Object> last = messages(s.page(1, 12, NOW)).get(0);
        assertEquals("m10", last.get("text"));
        s.prune(NOW + ChatStore.KEEP_MS);
        assertEquals(0, s.size());
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            big.append('x');
        }
        assertTrue(s.add(GM, "c", "t", "a", big, NOW, false, NOW));
        assertEquals(ChatStore.MAX_TEXT, ((String) messages(s.page(1, 0, NOW)).get(0).get("text")).length());
    }

    @Test
    public void pagesNewestFirstByBefore() {
        ChatStore s = new ChatStore();
        for (int i = 1; i <= 5; i++) {
            s.add(GM, "c", "t", "a", "m" + i, NOW - 10 + i, false, NOW);
        }
        Map<String, Object> p = s.page(2, 0, NOW);
        assertEquals("m5", messages(p).get(0).get("text"));
        assertEquals("m4", messages(p).get(1).get("text"));
        long next = (Long) p.get("next");
        p = s.page(2, next, NOW);
        assertEquals("m3", messages(p).get(0).get("text"));
        p = s.page(2, (Long) p.get("next"), NOW);
        assertEquals(1, messages(p).size());
        assertEquals(Json.NULL, p.get("next"));
    }

    @Test
    public void conversationNamesAreOpaqueAndStable() {
        ChatStore s = new ChatStore();
        String a = s.conversation(GM, "+15555215554");
        assertEquals(32, a.length());
        assertFalse(a.contains("555"));
        assertEquals(a, s.conversation(GM, "+15555215554"));
        assertNotEquals(a, new ChatStore().conversation(GM, "+15555215554"));
        // (kept across a write and a read: the key is in the stored form)
        ChatStore back = ChatStore.fromJson(s.toJson(), NOW);
        assertEquals(a, back.conversation(GM, "+15555215554"));
    }

    @Test
    public void theStoredFormReadsBackAndDamageIsSkipped() {
        ChatStore s = new ChatStore();
        s.add(GM, "c", "Ada", "Ada", "eins", NOW - 3, true, NOW);
        s.add(GM, "c", "Ada", null, "zwei 👍", NOW - 2, true, NOW);
        ChatStore back = ChatStore.fromJson(s.toJson(), NOW);
        assertEquals(2, back.size());
        Map<String, Object> m = messages(back.page(5, 0, NOW)).get(0);
        assertEquals("zwei 👍", m.get("text"));
        assertEquals(true, m.get("group"));
        // (a new message after the read gets a new id, never an old one)
        back.add(GM, "c", "Ada", "Ada", "drei", NOW - 1, true, NOW);
        assertEquals(3L, messages(back.page(5, 0, NOW)).get(0).get("id"));
        assertEquals(0, ChatStore.fromJson("not json", NOW).size());
        assertEquals(0, ChatStore.fromJson("{\"messages\": [1, {\"id\": \"x\"}]}", NOW).size());
        assertNull(ChatStore.fromJson("{}", NOW).page(1, 0, NOW).get("missing"));
    }

    /**
     * Buddy 0.2.0 privacy review I2: what grew older than the keeping time
     * is never served, even when no new message came since; the caller is
     * told to save.
     */
    @Test
    public void aPageNeverServesWhatIsTooOld() {
        ChatStore s = new ChatStore();
        assertTrue(s.add(GM, "c", "t", "a", "old", NOW - ChatStore.KEEP_MS + 1000, false, NOW));
        assertTrue(s.add(GM, "c", "t", "a", "new", NOW - 1000, false, NOW));
        assertFalse(s.takePruned());
        // (a day later, no new message: the old one is past the keeping time)
        long later = NOW + 24L * 3600 * 1000;
        Map<String, Object> p = s.page(10, 0, later);
        List<Map<String, Object>> m = messages(p);
        assertEquals(1, m.size());
        assertEquals("new", m.get(0).get("text"));
        assertEquals(1L, p.get("kept"));
        assertTrue(s.takePruned());
        assertFalse(s.takePruned());
        // (the stored form no longer has it either)
        assertFalse(s.toJson().contains("old"));
        // (kept() prunes too)
        assertEquals(0, s.kept(later + ChatStore.KEEP_MS));
        assertTrue(s.takePruned());
        // (a read of a stored form with old entries says so)
        ChatStore t = new ChatStore();
        t.add(GM, "c", "t", "a", "x", NOW - 1000, false, NOW);
        ChatStore back = ChatStore.fromJson(t.toJson(), NOW + ChatStore.KEEP_MS);
        assertEquals(0, back.size());
        assertTrue(back.takePruned());
    }
}
