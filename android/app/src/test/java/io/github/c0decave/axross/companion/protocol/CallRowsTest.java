package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** calls.list (revision 5): the call log's rows, pages and parameters. */
public class CallRowsTest {
    @Test
    public void typesAsTheProtocolNamesThem() {
        assertEquals("incoming", CallRows.typeName(1));
        assertEquals("outgoing", CallRows.typeName(2));
        assertEquals("missed", CallRows.typeName(3));
        assertEquals("voicemail", CallRows.typeName(4));
        assertEquals("rejected", CallRows.typeName(5));
        assertEquals("blocked", CallRows.typeName(6));
        assertEquals("answered_externally", CallRows.typeName(7));
        assertEquals("other", CallRows.typeName(42));
        assertEquals("restricted", CallRows.presentation(2));
        assertEquals("unknown", CallRows.presentation(0));
    }

    @Test
    public void aCallKeepsItsFieldsAndNeverTheAccountId() {
        List<String> accounts = new ArrayList<>();
        Map<String, Integer> slots = new HashMap<>();
        slots.put("2", 1);
        Map<String, Object> a = CallRows.call(7, "+15555215554", "Ada", 1, 1_700_000_000_000L, 65,
                "8901260000000000001", 0, 1, accounts, slots);
        assertEquals(7L, a.get("id"));
        assertEquals("+15555215554", a.get("number"));
        assertEquals("Ada", a.get("name"));
        assertEquals("incoming", a.get("type"));
        assertEquals(1_700_000_000_000L, a.get("date"));
        assertEquals(65L, a.get("duration"));
        assertEquals("a1", a.get("account"));
        assertEquals(Json.NULL, a.get("sim_slot"));
        assertEquals(false, a.get("video"));
        assertFalse(a.toString().contains("89012600"));
        // a second account, and one that names a subscription: its slot
        Map<String, Object> b = CallRows.call(8, "+15550000000", null, 3, 1, 0, "2", 1, 1, accounts, slots);
        assertEquals("a2", b.get("account"));
        assertEquals(1L, b.get("sim_slot"));
        assertEquals(true, b.get("video"));
        assertEquals(Json.NULL, b.get("name"));
        // the first account again: its label again
        Map<String, Object> c = CallRows.call(9, "1", "", 2, 1, 0, "8901260000000000001", 0, 1, accounts, slots);
        assertEquals("a1", c.get("account"));
        assertEquals(Json.NULL, c.get("name"));
    }

    @Test
    public void aWithheldNumberIsNotSent() {
        Map<String, Object> a = CallRows.call(1, "-2", null, 3, 1, 0, null, 0, 2, new ArrayList<String>(),
                new HashMap<String, Integer>());
        assertEquals("", a.get("number"));
        assertEquals("restricted", a.get("presentation"));
        assertEquals(Json.NULL, a.get("account"));
        // (a negative date or duration from a broken row: 0)
        Map<String, Object> b = CallRows.call(1, null, null, 1, -5, -1, "", 0, 1, new ArrayList<String>(),
                new HashMap<String, Integer>());
        assertEquals("", b.get("number"));
        assertEquals(0L, b.get("date"));
        assertEquals(0L, b.get("duration"));
    }

    @Test
    public void pagesSayWhereTheNextStarts() {
        List<Object> some = new ArrayList<Object>(Arrays.asList("x", "y"));
        Map<String, Object> p = CallRows.page(some, 0, 2, 5);
        assertEquals(2L, p.get("next_offset"));
        assertEquals(5L, p.get("total"));
        Map<String, Object> last = CallRows.page(some, 3, 2, 5);
        assertEquals(Json.NULL, last.get("next_offset"));
    }

    @Test
    public void parametersAreChecked() throws Exception {
        Requests.Page p = (Requests.Page) Requests.parse("calls.list", new Params(Json.obj()));
        assertEquals(0, p.offset);
        assertEquals(CallRows.MAX_LIMIT, p.limit);
        for (Object bad : new Object[] {0L, 501L, -1L}) {
            try {
                Requests.parse("calls.list", new Params(Json.obj("limit", bad)));
                fail("limit " + bad);
            } catch (RequestException e) {
                assertEquals(ErrorCode.BAD_REQUEST, e.code);
            }
        }
        assertTrue(Protocol.CAPABILITIES.contains("calls.list"));
        assertTrue(Protocol.PERMISSIONS.contains("READ_CALL_LOG"));
    }

    /** calls.list is part of revision 5, with telephony.info and messages.stats. */
    @Test
    public void partOfRevisionFive() {
        assertEquals(5, Protocol.REVISION);
        assertTrue(Protocol.CAPABILITIES.containsAll(Arrays.asList(
                "calls.list", "telephony.info", "messages.stats", "chats")));
    }
}
