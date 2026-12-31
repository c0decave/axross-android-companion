package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** Revision 4 (docs/PROTOCOL.md, section 12): messenger apps. */
public class MessengerTest {
    private static Object parse(String method, Object... kv) throws RequestException {
        return Requests.parse(method, new Params(Json.obj(kv)));
    }

    private static void refused(String field, String method, Object... kv) {
        try {
            parse(method, kv);
            fail(method + " taken");
        } catch (RequestException e) {
            assertEquals(ErrorCode.BAD_REQUEST, e.code);
        }
    }

    private static final String KEY = "0123456789abcdef0123456789abcdef";

    @Test
    public void methodsAreParsedBeforeRevisionThreesInput() throws Exception {
        // (input.focus is revision 4's although it starts with "input.")
        assertSame(Requests.NONE, parse("input.focus"));
        assertSame(Requests.NONE, parse("window.foreground"));
        assertEquals(-1, ((Messenger.ClipGet) parse("clipboard.get")).maxImage);
        assertSame(Requests.NONE, parse("notifications.list"));
        assertEquals(KEY, ((Messenger.Key) parse("notification.open", "key", KEY)).key);
        Messenger.Reply r = (Messenger.Reply) parse("notification.reply", "key", KEY, "text", "Bin gleich da 👍");
        assertEquals("Bin gleich da 👍", r.text);
        refused("key", "notification.open", "key", "nothex!nothex!nothex!nothex!0000");
        refused("key", "notification.open", "key", "abc");
        refused("text", "notification.reply", "key", KEY, "text", "");
        refused("text", "notification.reply", "key", KEY, "text", "a\u0000b");
    }

    @Test
    public void eachMethodHasItsSwitch() {
        assertEquals("control", Messenger.optIn("input.focus"));
        assertEquals("screen", Messenger.optIn("window.foreground"));
        assertEquals("clipboard_read", Messenger.optIn("clipboard.get"));
        assertEquals("notifications", Messenger.optIn("notification.reply"));
        assertTrue(Protocol.OPTINS.containsAll(Arrays.asList("clipboard_read", "share", "notifications")));
        assertTrue(Protocol.REVISION >= 4);
        assertTrue(Protocol.CAPABILITIES.containsAll(Arrays.asList(
                "input.focus", "clipboard.get", "window.foreground", "share", "notifications")));
        assertTrue(Protocol.SUBSCRIBABLE.contains("notification.posted"));
    }

    /** input.text's field: 32 hex, kept; anything else refused. */
    @Test
    public void inputTextCarriesItsField() throws Exception {
        Remote.TextInput t = (Remote.TextInput) parse("input.text", "text", "Grüße 你好 שלום\nzweite Zeile", "mode",
                "append", "field", KEY);
        assertEquals(KEY, t.field);
        assertEquals("Grüße 你好 שלום\nzweite Zeile", t.text);
        assertTrue(t.append);
        assertNull(((Remote.TextInput) parse("input.text", "text", "x")).field);
        refused("field", "input.text", "text", "x", "field", "short");
        refused("field", "input.text", "text", "x", "field", "ZZ23456789abcdef0123456789abcdef");
    }

    /** Names: stable, 32 hex, apart for different parts (and not just their concatenation). */
    @Test
    public void namesAreHashes() {
        String a = Messenger.name("12", "com.whatsapp", "com.whatsapp:id/entry", "EditText", "1");
        assertEquals(32, a.length());
        assertTrue(Messenger.hex(a));
        assertEquals(a, Messenger.name("12", "com.whatsapp", "com.whatsapp:id/entry", "EditText", "1"));
        assertNotEquals(a, Messenger.name("13", "com.whatsapp", "com.whatsapp:id/entry", "EditText", "1"));
        assertNotEquals(Messenger.name("ab", "c"), Messenger.name("a", "bc"));
        assertFalse(Messenger.name("notification", "0|com.whatsapp|1|491701234567@s.whatsapp.net|10123")
                .contains("4917"));
    }

    @Test
    public void cutNeverSplitsASurrogatePair() {
        String s = "ab😀";
        assertEquals("ab", Messenger.cut(s, 3));
        assertEquals("ab😀", Messenger.cut(s, 4));
        assertEquals("", Messenger.cut(null, 4));
    }

    @Test
    public void theMirrorTakesOnlyTheListAndCutsTheText() {
        List<String> allowed = Messenger.allowList("com.whatsapp, org.thoughtcrime.securesms,,bad name,com.whatsapp");
        assertEquals(Arrays.asList("com.whatsapp", "org.thoughtcrime.securesms"), allowed);
        assertTrue(Messenger.mirrored("com.whatsapp", allowed));
        assertFalse(Messenger.mirrored("com.example.bank", allowed));
        assertFalse(Messenger.mirrored(null, allowed));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            big.append('x');
        }
        Map<String, Object> e = Messenger.posted(KEY, "com.whatsapp", "Anna", big, 1234L, true);
        assertEquals(Messenger.MAX_TEXT, ((String) e.get("text")).length());
        assertEquals("Anna", e.get("title"));
        assertEquals(Boolean.TRUE, e.get("can_reply"));
        assertEquals(6, e.size());
    }

    /** Review 4: Enter in the bound field; acting on a notification needs control too. */
    @Test
    public void reviewFourMethods() throws Exception {
        assertEquals(KEY, ((Messenger.Enter) parse("input.enter", "field", KEY)).field);
        refused("field", "input.enter", "field", "short");
        assertEquals("control", Messenger.optIn("input.enter"));
        assertSame(Requests.NONE, parse("clipboard.clear"));
        assertEquals("clipboard", Messenger.optIn("clipboard.clear"));
        assertTrue(((Messenger.Awake) parse("screen.keep_awake", "on", true)).on);
        assertFalse(((Messenger.Awake) parse("screen.keep_awake", "on", false)).on);
        assertEquals("keep_awake", Messenger.optIn("screen.keep_awake"));
        assertEquals("control", Messenger.alsoNeeds("notification.reply"));
        assertEquals("control", Messenger.alsoNeeds("notification.open"));
        assertNull(Messenger.alsoNeeds("notifications.list"));
        assertTrue(Protocol.OPTINS.contains("keep_awake"));
        assertTrue(Protocol.CAPABILITIES.containsAll(Arrays.asList("input.enter", "clipboard.clear", "keep_awake")));
    }

    /**
     * Buddy review 5: input.check (an editing key's check) parses as Enter
     * does and needs control; a title compares normalised - a subtitle is
     * no part of it, marks and spacing don't count.
     */
    @Test
    public void reviewFiveMethods() throws Exception {
        assertTrue(Messenger.handles("input.check"));
        assertEquals(KEY, ((Messenger.Enter) parse("input.check", "field", KEY)).field);
        refused("field", "input.check", "field", "short");
        assertEquals("control", Messenger.optIn("input.check"));
        assertTrue(Protocol.CAPABILITIES.contains("input.check"));
        assertEquals("Anna Schmidt", Messenger.normal("  Anna\u200B  Schmidt\u202C "));
        assertEquals("Anna", Messenger.normal("\u2068Anna\u2069"));
        assertEquals(Messenger.normal("Jose\u0301"), Messenger.normal("Jos\u00e9"));
        assertEquals("", Messenger.normal(null));
    }

    /** Buddy review 6: input.key's parameters; texts that are no title. */
    @Test
    public void reviewSixMethods() throws Exception {
        Messenger.EditKey k = (Messenger.EditKey) parse("input.key", "field", KEY, "key", "backspace", "count", 5L);
        assertEquals(KEY, k.field);
        assertEquals("backspace", k.key);
        assertEquals(5, k.count);
        assertEquals(1, ((Messenger.EditKey) parse("input.key", "field", KEY, "key", "left")).count);
        refused("key", "input.key", "field", KEY, "key", "tab");
        refused("count", "input.key", "field", KEY, "key", "delete", "count", 65L);
        assertEquals("control", Messenger.optIn("input.key"));
        assertTrue(Protocol.CAPABILITIES.contains("input.key"));
        for (String no : new String[] {"Tap to return to call", "12:03", "Today", "Gestern", "12.03.2026",
                "Montag, 1. Dezember 2026", "Pinned Message", "WhatsApp", "Chats", "Search"}) {
            assertTrue(no, Messenger.notATitle(no));
        }
        for (String yes : new String[] {"Anna Schmidt", "Mama", "Michael", "May", "Doris", "Familie"}) {
            assertFalse(yes, Messenger.notATitle(yes));
        }
    }

    /** Review CM-L1: the mirror forgets once no authenticated session listens. */
    @Test
    public void theMirrorIsKeptOnlyWhileSomeoneListens() {
        java.util.List<boolean[]> none = new java.util.ArrayList<>();
        assertFalse(Messenger.anyListening(none));
        none.add(new boolean[] {true, false});
        assertFalse(Messenger.anyListening(none));
        // (subscribed but not authenticated: not listening)
        none.add(new boolean[] {false, true});
        assertFalse(Messenger.anyListening(none));
        none.add(new boolean[] {true, true});
        assertTrue(Messenger.anyListening(none));
    }

    /** Review MR-L5: Molly, Element X and Threema Work can be mirrored. */
    @Test
    public void moreMessengersAreOffered() {
        assertTrue(Messenger.KNOWN.containsAll(Arrays.asList("im.molly.app", "io.element.android.x",
                "ch.threema.app.work")));
        assertTrue(Protocol.OPTINS.contains("chat_copy"));
        assertTrue(Protocol.CAPABILITIES.containsAll(Arrays.asList("messages.stats", "chats")));
    }
}
