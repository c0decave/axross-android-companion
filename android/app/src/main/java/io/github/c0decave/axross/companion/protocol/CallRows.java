package io.github.c0decave.axross.companion.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The call log's rows as the protocol's Call objects (`calls.list`,
 * revision 5, capability "calls.list"; docs/PROTOCOL.md). Pure Java: the
 * provider's values go in, JSON maps come out - the JVM tests cover it.
 *
 * <p>Privacy: the phone account's own id (often a SIM's ICCID) never
 * leaves the phone; a call is labelled with its account's place in the
 * log ("a1", "a2", ...) and, where READ_PHONE_STATE lets the companion
 * tell, the SIM slot. A withheld number is sent as an empty string.
 */
public final class CallRows {
    /** The most calls one page holds. */
    public static final int MAX_LIMIT = 500;

    private CallRows() {
    }

    /** CallLog.Calls.TYPE as the protocol names it. */
    public static String typeName(int type) {
        switch (type) {
            case 1: return "incoming";
            case 2: return "outgoing";
            case 3: return "missed";
            case 4: return "voicemail";
            case 5: return "rejected";
            case 6: return "blocked";
            case 7: return "answered_externally";
            default: return "other";
        }
    }

    /** CallLog.Calls.NUMBER_PRESENTATION as the protocol names it. */
    public static String presentation(int p) {
        switch (p) {
            case 1: return "allowed";
            case 2: return "restricted";
            case 4: return "payphone";
            default: return "unknown";
        }
    }

    /**
     * One call. {@code accounts}: the log's account ids in the order it
     * first names them (the label is the place in it); {@code slots}: the
     * SIM slot of the ids that name an active subscription (empty without
     * READ_PHONE_STATE).
     */
    public static Map<String, Object> call(long id, String number, String name, int type, long date,
            long duration, String account, int features, int presentation, List<String> accounts,
            Map<String, Integer> slots) {
        String shown = presentation == 1 && number != null ? number : "";
        Object label = Json.NULL;
        Object slot = Json.NULL;
        if (account != null && !account.isEmpty()) {
            int k = accounts.indexOf(account);
            if (k < 0) {
                accounts.add(account);
                k = accounts.size() - 1;
            }
            label = "a" + (k + 1);
            Integer s = slots.get(account);
            if (s != null && s >= 0) {
                slot = (long) s;
            }
        }
        return Json.obj("id", id, "number", shown, "name", name == null || name.isEmpty() ? Json.NULL : name,
                "type", typeName(type), "date", Math.max(0, date), "duration", Math.max(0, duration),
                "presentation", presentation(presentation), "sim_slot", slot, "account", label,
                "video", (features & 1) != 0);
    }

    /** A page's answer: its calls, the log's size, where the next page starts. */
    public static Map<String, Object> page(List<Object> calls, int offset, int limit, int total) {
        boolean more = total > offset + limit;
        return Json.obj("calls", new ArrayList<Object>(calls), "total", (long) total,
                "next_offset", more ? (Object) (long) (offset + limit) : Json.NULL);
    }
}
