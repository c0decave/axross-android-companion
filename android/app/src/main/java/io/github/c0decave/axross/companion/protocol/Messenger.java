package io.github.c0decave.axross.companion.protocol;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Revision 4 (docs/PROTOCOL.md, section 12): what the computer needs to use
 * messenger apps on the phone - the focused field it types into (checked
 * before every input), reading the clipboard, the app in front (to explain
 * a black, protected picture), and the notification mirror. Plain Java like
 * the rest of this package; each method behind a switch of its own.
 */
public final class Messenger {
    private Messenger() {
    }

    /** The longest quick reply (UTF-16 units). */
    public static final int MAX_REPLY = 4_000;
    /** A mirrored notification's title and text are cut to these. */
    public static final int MAX_TITLE = 200;
    public static final int MAX_TEXT = 2_000;
    /** At most this many notifications are kept (in memory only). */
    public static final int MAX_KEPT = 200;
    /** The most bytes of a clipboard image sent. */
    public static final int MAX_CLIP_IMAGE = 8 * 1024 * 1024;

    /** notification.open and notification.reply's key. */
    public static final class Key {
        public final String key;

        Key(String key) {
            this.key = key;
        }
    }

    /** input.enter's and input.check's field (the token input.focus gave). */
    public static final class Enter {
        public final String field;

        Enter(String field) {
            this.field = field;
        }
    }

    /** input.key's field, key and count (buddy review 6). */
    public static final class EditKey {
        public final String field;
        public final String key;
        public final int count;

        EditKey(String field, String key, int count) {
            this.field = field;
            this.key = key;
            this.count = count;
        }
    }

    /** The editing keys input.key makes. */
    public static final String[] EDIT_KEYS = {
        "backspace", "delete", "left", "right", "up", "down", "home", "end"
    };

    /** screen.keep_awake's wish. */
    public static final class Awake {
        public final boolean on;

        Awake(boolean on) {
            this.on = on;
        }
    }

    /** notification.reply's parameters. */
    public static final class Reply {
        public final String key;
        public final String text;

        Reply(String key, String text) {
            this.key = key;
            this.text = text;
        }
    }

    /** clipboard.get: the largest picture wanted (-1: not said, the old limit). */
    public static final class ClipGet {
        public final int maxImage;

        ClipGet(int maxImage) {
            this.maxImage = maxImage;
        }
    }

    /** clipboard.set_image: the client's blobs and the picture's type. */
    public static final class ClipSet {
        public final long[] blobs;
        public final long[] sizes;
        public final String mime;

        ClipSet(long[] blobs, long[] sizes, String mime) {
            this.blobs = blobs;
            this.sizes = sizes;
            this.mime = mime;
        }
    }

    @SuppressWarnings("unchecked")
    private static ClipSet clipSet(Params p) throws RequestException {
        java.util.List<Object> parts = p.reqList("parts", 1, ClipImage.MAX_PARTS);
        long[] blobs = new long[parts.size()];
        long[] sizes = new long[parts.size()];
        long total = 0;
        for (int i = 0; i < blobs.length; i++) {
            Object o = parts.get(i);
            if (!(o instanceof java.util.Map)) {
                throw RequestException.bad("parts", "a part must be an object");
            }
            Params part = new Params((java.util.Map<String, Object>) o);
            blobs[i] = part.reqId("blob");
            sizes[i] = part.reqLong("size", 1, Protocol.MAX_BLOB_IN);
            total += sizes[i];
            for (int j = 0; j < i; j++) {
                if (blobs[j] == blobs[i]) {
                    throw RequestException.bad("parts", "a blob twice");
                }
            }
        }
        if (total > ClipImage.MAX_BYTES) {
            throw new RequestException(ErrorCode.TOO_LARGE, "the picture is larger than 20 MiB",
                    Json.obj("max", (long) ClipImage.MAX_BYTES));
        }
        String mime = p.reqString("mime", 1, 20);
        if (ClipImage.extension(mime) == null) {
            throw RequestException.bad("mime", "not a picture type this takes");
        }
        return new ClipSet(blobs, sizes, mime);
    }

    /** Whether the method is one of revision 4's. */
    public static boolean handles(String method) {
        switch (method) {
            case "input.focus":
            case "input.enter":
            case "input.check":
            case "input.key":
            case "window.foreground":
            case "clipboard.get":
            case "clipboard.clear":
            case "clipboard.set_image":
            case "screen.keep_awake":
            case "notifications.list":
            case "notification.open":
            case "notification.reply":
                return true;
            default:
                return false;
        }
    }

    /** The switch a method needs. */
    public static String optIn(String method) {
        switch (method) {
            case "input.focus":
            case "input.enter":
            case "input.check":
            case "input.key":
                return "control";
            case "window.foreground":
                return "screen";
            case "clipboard.get":
                return "clipboard_read";
            case "clipboard.clear":
            case "clipboard.set_image":
                return "clipboard";
            case "screen.keep_awake":
                return "keep_awake";
            default:
                return "notifications";
        }
    }

    /**
     * A second switch a method needs: opening a notification or answering
     * it acts as the phone's user - remote control, not just seeing
     * (buddy review 4, N4-M2). Null: none.
     */
    public static String alsoNeeds(String method) {
        switch (method) {
            case "notification.open":
            case "notification.reply":
                return "control";
            default:
                return null;
        }
    }

    static Object parse(String method, Params p) throws RequestException {
        switch (method) {
            case "input.focus":
            case "window.foreground":
                return Requests.NONE;
            case "clipboard.get":
                // (-1: the request of before capability clipboard.image)
                return new ClipGet((int) p.optLong("max_image", -1, 0, ClipImage.MAX_BYTES));
            case "clipboard.set_image":
                return clipSet(p);
            case "clipboard.clear":
            case "notifications.list":
                return Requests.NONE;
            case "input.key": {
                String f = p.reqString("field", 32, 32);
                if (!hex(f)) {
                    throw RequestException.bad("field", "field must be 32 hex digits");
                }
                return new EditKey(f, p.reqEnum("key", EDIT_KEYS), p.optInt("count", 1, 1, 64));
            }
            case "input.enter":
            case "input.check": {
                String f = p.reqString("field", 32, 32);
                if (!hex(f)) {
                    throw RequestException.bad("field", "field must be 32 hex digits");
                }
                return new Enter(f);
            }
            case "screen.keep_awake":
                return new Awake(p.optBool("on", true));
            case "notification.open":
                return new Key(key(p));
            case "notification.reply": {
                String key = key(p);
                String text = p.reqString("text", 1, MAX_REPLY);
                if (text.indexOf('\0') >= 0) {
                    throw RequestException.bad("text", "text contains NUL");
                }
                return new Reply(key, text);
            }
            default:
                throw new RequestException(ErrorCode.UNKNOWN_METHOD, "no such method");
        }
    }

    private static String key(Params p) throws RequestException {
        String k = p.reqString("key", 32, 32);
        if (!hex(k)) {
            throw RequestException.bad("key", "key must be 32 hex digits");
        }
        return k;
    }

    static boolean hex(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return !s.isEmpty();
    }

    /** Texts that sit where a chat title does but are none (normalised, any case). */
    private static final java.util.regex.Pattern NOT_A_TITLE = java.util.regex.Pattern.compile(
            "(?iu)"
            // a running call's bar and timer
            + ".*(return to call|tap to return|ongoing call|zum anruf zurück|anruf läuft).*"
            + "|\\d{1,2}:\\d{2}(:\\d{2})?"
            // date chips
            + "|today|yesterday|heute|gestern"
            + "|\\d{1,4}[./-]\\d{1,2}([./-]\\d{1,4})?"
            // (whole weekday names only, and month names only with a day:
            // "Michael" or "May" stay titles)
            + "|(monday|tuesday|wednesday|thursday|friday|saturday|sunday"
            + "|montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag)(,? .*\\d.*)?"
            + "|(january|february|march|april|may|june|july|august|september|october|november|december"
            + "|januar|februar|märz|mai|juni|juli|oktober|dezember) \\d{1,2}(,? \\d{4})?"
            + "|\\d{1,2}\\.? (january|february|march|april|may|june|july|august|september|october"
            + "|november|december|januar|februar|märz|mai|juni|juli|oktober|dezember)( \\d{4})?"
            // a pinned message's label
            + "|pinned message|angepinnte nachricht|angeheftete nachricht"
            // navigation and toolbar buttons' labels (buddy review 7, N7-L3)
            + "|navigate up|back|zurück|nach oben|more options|weitere optionen|menu|menü"
            + "|video call|voice call|call|videoanruf|sprachanruf|anrufen|anruf"
            // an app's or a list's own header
            + "|whatsapp|signal|telegram|threema|element|messages|nachrichten|chats|search|suche|calls|anrufe"
            + "|status|updates|communities|archived|archiviert");

    /**
     * Whether a text found where a chat title sits is known not to be one
     * (buddy review 6, N6-L3): a call bar or timer, a date chip, a pinned
     * message's label, an app's or a list's header.
     */
    public static boolean notATitle(String normalised) {
        return normalised != null && NOT_A_TITLE.matcher(normalised).matches();
    }

    /**
     * A title as shown, compared fairly: NFC, without zero-width and
     * direction marks, white space collapsed and trimmed.
     */
    public static String normal(CharSequence cs) {
        if (cs == null) {
            return "";
        }
        String s = java.text.Normalizer.normalize(cs.toString(), java.text.Normalizer.Form.NFC);
        StringBuilder b = new StringBuilder(s.length());
        boolean space = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '\u200B' && c <= '\u200F') || (c >= '\u202A' && c <= '\u202E')
                    || (c >= '\u2066' && c <= '\u2069') || c == '\uFEFF') {
                continue;
            }
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                space = b.length() > 0;
                continue;
            }
            if (space) {
                b.append(' ');
                space = false;
            }
            b.append(c);
        }
        return b.toString();
    }

    /**
     * 32 hex digits from SHA-256 of the parts: a field's or a
     * notification's name for the computer, never what is in it (a
     * notification's own key can carry a phone number).
     */
    public static String name(String... parts) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            for (String s : parts) {
                byte[] b = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
                d.update((byte) (b.length >>> 24));
                d.update((byte) (b.length >>> 16));
                d.update((byte) (b.length >>> 8));
                d.update((byte) b.length);
                d.update(b);
            }
            byte[] h = d.digest();
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                sb.append(String.format("%02x", h[i] & 0xff));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Text cut to {@code max} UTF-16 units, never in a surrogate pair. */
    public static String cut(CharSequence s, int max) {
        if (s == null) {
            return "";
        }
        String t = s.toString();
        if (t.length() <= max) {
            return t;
        }
        int end = max;
        if (Character.isHighSurrogate(t.charAt(end - 1))) {
            end--;
        }
        return t.substring(0, end);
    }

    /**
     * Whether anyone listens to the mirror: an authenticated session
     * subscribed ({@code {authenticated, subscribed}} per session). None
     * left: the mirror forgets what it kept (review CM-L1).
     */
    public static boolean anyListening(List<boolean[]> sessions) {
        for (boolean[] s : sessions) {
            if (s.length == 2 && s[0] && s[1]) {
                return true;
            }
        }
        return false;
    }

    /** Whether a notification of {@code pkg} is mirrored: on the user's list only. */
    public static boolean mirrored(String pkg, Collection<String> allowed) {
        return pkg != null && allowed != null && allowed.contains(pkg);
    }

    /**
     * A mirrored notification as the event notification.posted carries it:
     * the app, its title and text as Android gives them to a listener (cut),
     * when, and whether a quick reply is offered. Nothing else of it.
     */
    public static Map<String, Object> posted(String key, String pkg, CharSequence title, CharSequence text,
            long when, boolean canReply) {
        return Json.obj("key", key, "package", pkg, "title", cut(title, MAX_TITLE), "text", cut(text, MAX_TEXT),
                "when", when, "can_reply", canReply);
    }

    /** The packages of the messengers the app offers to mirror (the user ticks them). */
    public static final List<String> KNOWN = java.util.Collections.unmodifiableList(java.util.Arrays.asList(
            "com.whatsapp", "com.whatsapp.w4b", "org.thoughtcrime.securesms", "org.telegram.messenger",
            "org.telegram.messenger.web", "ch.threema.app", "ch.threema.app.libre", "im.vector.app",
            "com.google.android.apps.messaging", "com.samsung.android.messaging",
            // (review MR-L5: Molly, Element X, Threema Work)
            "im.molly.app", "io.element.android.x", "ch.threema.app.work"));

    /** The allow list as stored (comma-separated), only known-shaped names. */
    public static List<String> allowList(String stored) {
        List<String> out = new ArrayList<>();
        if (stored == null) {
            return out;
        }
        for (String s : stored.split(",")) {
            String t = s.trim();
            if (!t.isEmpty() && t.length() <= 200 && t.matches("[A-Za-z0-9_.]+") && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }
}
