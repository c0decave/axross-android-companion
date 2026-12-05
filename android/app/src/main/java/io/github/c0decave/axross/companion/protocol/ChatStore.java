package io.github.c0decave.axross.companion.protocol;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Revision 5: the kept copy of chat messages (the switch {@code chat_copy},
 * off by default; docs/PROTOCOL.md, section 12). Google Messages keeps RCS
 * chats in its own database, which no other app can read; what an app can
 * see of them is their notifications. With the switch on, the companion
 * keeps the messages of the SMS apps' notifications (from then on: never
 * the past), so the computer can show RCS chats too.
 *
 * <p>Plain Java (JVM-tested): the entries, their limits, de-duplication
 * and paging, and the stored form. ChatCopy (Android) encrypts that form
 * with a key in the Android keystore and writes it to the app's no-backup
 * folder; nothing of it is logged.
 */
public final class ChatStore {
    /** The apps whose notifications are kept: the SMS apps that carry RCS. */
    public static final List<String> APPS = java.util.Collections.unmodifiableList(java.util.Arrays.asList(
            "com.google.android.apps.messaging", "com.samsung.android.messaging"));
    /** At most this many messages, each at most this old. */
    public static final int MAX_MESSAGES = 5_000;
    public static final long KEEP_MS = 30L * 24 * 60 * 60 * 1000;
    public static final int KEEP_DAYS = 30;
    /** A message's text, a title and a sender name are cut to these (UTF-16 units). */
    public static final int MAX_TEXT = 4_000;
    public static final int MAX_NAME = 200;
    /** chats.list's page. */
    public static final int MAX_PAGE = 1_000;

    /** A kept message. {@code sender} null: the phone's own user. */
    public static final class Entry {
        public final long id;
        public final String app;
        public final String conversation;
        public final String title;
        public final String sender;
        public final String text;
        public final long when;
        public final boolean group;

        Entry(long id, String app, String conversation, String title, String sender, String text, long when,
                boolean group) {
            this.id = id;
            this.app = app;
            this.conversation = conversation;
            this.title = title;
            this.sender = sender;
            this.text = text;
            this.when = when;
            this.group = group;
        }

        String digest() {
            return ChatStore.digest(conversation + "\n" + when + "\n" + (sender == null ? "\u0000self" : sender)
                    + "\n" + text);
        }

        Map<String, Object> toJson() {
            return Json.obj("id", id, "app", app, "conversation", conversation, "title", title, "sender", sender,
                    "text", text, "when", when, "group", group);
        }
    }

    /** Oldest first (insertion order). */
    private final List<Entry> entries = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();
    private long nextId = 1;
    /** A prune removed entries since {@link #takePruned}: the stored form is behind. */
    private boolean pruned;
    /** The key conversations are named by for the computer (32 random bytes, hex). */
    private String nameKey;

    public ChatStore() {
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        nameKey = hex(k);
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized void clear() {
        entries.clear();
        seen.clear();
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
        }
        return sb.toString();
    }

    static String digest(String s) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The opaque name of a conversation (its app and the app's own id of
     * it, or its title): an HMAC under this store's key, 32 hex - stable
     * while the store lives, meaningless without it.
     */
    public synchronized String conversation(String app, String id) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            byte[] key = new byte[32];
            for (int i = 0; i < 32; i++) {
                key[i] = (byte) Integer.parseInt(nameKey.substring(2 * i, 2 * i + 2), 16);
            }
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            byte[] h = mac.doFinal((app + "\n" + (id == null ? "" : id)).getBytes(StandardCharsets.UTF_8));
            return hex(h).substring(0, 32);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Keeps a message unless it is kept already (the same conversation,
     * time, sender and text: a notification shows its recent messages
     * again with each new one). Empty texts and texts of apps not in
     * {@link #APPS} are not kept. Old and surplus messages go.
     *
     * @return whether it was new
     */
    public synchronized boolean add(String app, String conversation, CharSequence title, CharSequence sender,
            CharSequence text, long when, boolean group, long now) {
        if (app == null || !APPS.contains(app) || conversation == null || text == null || text.length() == 0) {
            return false;
        }
        if (when <= 0 || when > now + 24L * 60 * 60 * 1000 || when < now - KEEP_MS) {
            return false;
        }
        Entry e = new Entry(nextId, app, conversation, Messenger.cut(title, MAX_NAME),
                sender == null ? null : Messenger.cut(sender, MAX_NAME), Messenger.cut(text, MAX_TEXT), when, group);
        if (!seen.add(e.digest())) {
            return false;
        }
        nextId++;
        entries.add(e);
        prune(now);
        return true;
    }

    /**
     * Drops what is older than {@link #KEEP_MS}, then the oldest beyond
     * {@link #MAX_MESSAGES}.
     *
     * @return how many went (more than 0: {@link #takePruned} says so until
     *     the caller saved)
     */
    public synchronized int prune(long now) {
        int removed = 0;
        Iterator<Entry> it = entries.iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            if (e.when < now - KEEP_MS) {
                it.remove();
                seen.remove(e.digest());
                removed++;
            }
        }
        while (entries.size() > MAX_MESSAGES) {
            seen.remove(entries.remove(0).digest());
            removed++;
        }
        if (removed > 0) {
            pruned = true;
        }
        return removed;
    }

    /**
     * Whether a prune removed entries since the last call (then the stored
     * form still has them: the caller saves). Cleared by the call.
     */
    public synchronized boolean takePruned() {
        boolean p = pruned;
        pruned = false;
        return p;
    }

    /** How many are kept now (what is too old pruned first: buddy 0.2.0 privacy review I2). */
    public synchronized int kept(long now) {
        prune(now);
        return entries.size();
    }

    /**
     * chats.list: newest kept first (by id), those with an id below
     * {@code before} (0: from the newest), at most {@code limit}; next is
     * the last one's id while older ones remain. What is older than
     * {@link #KEEP_MS} at {@code now} is pruned first, so it is never
     * served even when no new message came since (buddy 0.2.0 privacy
     * review I2; {@link #takePruned} tells the caller to save).
     */
    public synchronized Map<String, Object> page(int limit, long before, long now) {
        prune(now);
        List<Object> out = new ArrayList<>();
        Long next = null;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            if (before > 0 && e.id >= before) {
                continue;
            }
            if (out.size() == limit) {
                next = ((Long) ((Map<?, ?>) out.get(out.size() - 1)).get("id"));
                break;
            }
            out.add(e.toJson());
        }
        return Json.obj("messages", out, "next", next, "kept", (long) entries.size(),
                "keep_days", (long) KEEP_DAYS, "max", (long) MAX_MESSAGES);
    }

    // -- the stored form ----------------------------------------------------------------------

    /** The store as JSON (to be encrypted by the caller). */
    public synchronized String toJson() {
        List<Object> list = new ArrayList<>();
        for (Entry e : entries) {
            list.add(e.toJson());
        }
        return Json.write(Json.obj("version", 1L, "name_key", nameKey, "next_id", nextId, "messages", list));
    }

    /** A store read back; anything malformed is skipped (an empty store at worst). */
    public static ChatStore fromJson(String json, long now) {
        ChatStore s = new ChatStore();
        Map<String, Object> m;
        try {
            m = Json.parseObject(json);
        } catch (Json.ParseException | RuntimeException e) {
            return s;
        }
        Object k = m.get("name_key");
        if (k instanceof String && ((String) k).length() == 64 && ((String) k).matches("[0-9a-f]{64}")) {
            s.nameKey = (String) k;
        }
        Object list = m.get("messages");
        if (list instanceof List) {
            for (Object o : (List<?>) list) {
                if (!(o instanceof Map)) {
                    continue;
                }
                Map<?, ?> e = (Map<?, ?>) o;
                Object id = e.get("id");
                Object when = e.get("when");
                Object app = e.get("app");
                Object conv = e.get("conversation");
                Object text = e.get("text");
                if (!(id instanceof Long) || !(when instanceof Long) || !(app instanceof String)
                        || !(conv instanceof String) || !(text instanceof String)) {
                    continue;
                }
                Object title = e.get("title");
                Object sender = e.get("sender");
                Entry x = new Entry((Long) id, (String) app, (String) conv,
                        title instanceof String ? (String) title : "",
                        sender instanceof String ? (String) sender : null, (String) text, (Long) when,
                        Boolean.TRUE.equals(e.get("group")));
                if (APPS.contains(x.app) && s.seen.add(x.digest())) {
                    s.entries.add(x);
                    s.nextId = Math.max(s.nextId, x.id + 1);
                }
            }
        }
        Object n = m.get("next_id");
        if (n instanceof Long) {
            s.nextId = Math.max(s.nextId, (Long) n);
        }
        // (ids grow in insertion order: kept so after a read)
        s.entries.sort((a, b) -> Long.compare(a.id, b.id));
        s.prune(now);
        return s;
    }
}
