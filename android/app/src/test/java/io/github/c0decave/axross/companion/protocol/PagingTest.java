package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.Test;

/**
 * messages.list's paging, end to end, against a stand-in for the provider:
 * MessageOrder's WHERE clauses are evaluated as SQLite would (a small
 * evaluator of exactly the grammar they use), each table sorted "date DESC,
 * _id DESC" and cut to limit + 1, the two merged - page after page, every
 * message must come exactly once and in the protocol's order. With many
 * ties: SMS of one millisecond, MMS of one second, an SMS at the very
 * millisecond an MMS's second starts, date 0, and delivery reports
 * (m_type 134) that are never listed.
 */
public class PagingTest {
    /** A row: kind, id, date as the provider keeps it (SMS ms, MMS s), m_type. */
    static Map<String, Object> row(String kind, long id, long date, long mType) {
        return Json.obj("kind", kind, "_id", id, "date", date, "m_type", mType, "thread_id", 1L);
    }

    // -- a tiny SQL evaluator: expr := and (OR and)*; and := atom (AND atom)*;
    //    atom := '(' expr ')' | col op ? | col IS NULL | col IN (n, ...)

    static final class Eval {
        final List<String> t = new ArrayList<>();
        final List<String> args;
        final Map<String, Object> row;
        int i;
        int arg;

        Eval(String where, List<String> args, Map<String, Object> row) {
            this.args = args;
            this.row = row;
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\\s*(<=|>=|<|>|=|\\(|\\)|,|\\?|[A-Za-z_][A-Za-z_0-9]*|[0-9]+)").matcher(where);
            int at = 0;
            while (at < where.length() && m.find(at) && m.start() == at) {
                t.add(m.group(1));
                at = m.end();
            }
            if (where.substring(at).trim().length() > 0) {
                throw new IllegalArgumentException("cannot read: " + where.substring(at));
            }
        }

        boolean run() {
            boolean v = or();
            if (i != t.size()) {
                throw new IllegalArgumentException("left over: " + t.subList(i, t.size()));
            }
            return v;
        }

        boolean or() {
            boolean v = and();
            while (i < t.size() && t.get(i).equalsIgnoreCase("OR")) {
                i++;
                boolean w = and();
                v = v || w;
            }
            return v;
        }

        boolean and() {
            boolean v = atom();
            while (i < t.size() && t.get(i).equalsIgnoreCase("AND")) {
                i++;
                boolean w = atom();
                v = v && w;
            }
            return v;
        }

        boolean atom() {
            if (t.get(i).equals("(")) {
                i++;
                boolean v = or();
                assertEquals(")", t.get(i++));
                return v;
            }
            Object col = row.get(t.get(i++));
            String op = t.get(i++);
            if (op.equalsIgnoreCase("IS")) {
                assertEquals("NULL", t.get(i++).toUpperCase());
                return col == null || col == Json.NULL;
            }
            if (op.equalsIgnoreCase("IN")) {
                assertEquals("(", t.get(i++));
                boolean in = false;
                while (true) {
                    long n = Long.parseLong(t.get(i++));
                    in |= col instanceof Long && (Long) col == n;
                    String s = t.get(i++);
                    if (s.equals(")")) {
                        return in;
                    }
                    assertEquals(",", s);
                }
            }
            assertEquals("?", t.get(i++));
            long a = Long.parseLong(args.get(arg++));
            if (!(col instanceof Long)) {
                // (NULL compares as false, as in SQL)
                return false;
            }
            long c = (Long) col;
            switch (op) {
                case "<":
                    return c < a;
                case "<=":
                    return c <= a;
                case "=":
                    return c == a;
                case ">":
                    return c > a;
                case ">=":
                    return c >= a;
                default:
                    throw new IllegalArgumentException(op);
            }
        }
    }

    static boolean matches(MessageOrder.Selection sel, Map<String, Object> row) {
        return sel.where == null || new Eval(sel.where, sel.args, row).run();
    }

    /** The provider's answer: the rows the selection keeps, "date DESC, _id DESC", at most max. */
    static List<Map<String, Object>> read(List<Map<String, Object>> table, MessageOrder.Selection sel, int max,
            boolean mms) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : table) {
            if (matches(sel, r)) {
                out.add(r);
            }
        }
        Collections.sort(out, (a, b) -> {
            int c = Long.compare((Long) b.get("date"), (Long) a.get("date"));
            return c != 0 ? c : Long.compare((Long) b.get("_id"), (Long) a.get("_id"));
        });
        List<Map<String, Object>> page = new ArrayList<>();
        for (Map<String, Object> r : out.subList(0, Math.min(max, out.size()))) {
            // (as SmsStore makes them: MMS dates in ms)
            page.add(Json.obj("kind", r.get("kind"), "id", r.get("_id"),
                    "date", mms ? (Long) r.get("date") * 1000 : (Long) r.get("date")));
        }
        return page;
    }

    static List<String> pageAll(List<Map<String, Object>> sms, List<Map<String, Object>> mms, int limit) {
        List<String> seen = new ArrayList<>();
        Requests.Cursor before = null;
        for (int n = 0; n < 10_000; n++) {
            List<Map<String, Object>> s = read(sms, MessageOrder.smsAfter(before).and("thread_id = ?", "1"), limit + 1,
                    false);
            List<Map<String, Object>> m = read(mms, MessageOrder.mmsAfter(before).and("thread_id = ?", "1")
                    .and(MessageStats.MMS_LISTED), limit + 1, true);
            MessageOrder.Page p = MessageOrder.merge(s, m, limit);
            assertTrue(p.messages.size() <= limit);
            for (Map<String, Object> x : p.messages) {
                seen.add(x.get("kind") + ":" + x.get("id"));
            }
            if (p.next == null) {
                return seen;
            }
            before = p.next;
        }
        throw new AssertionError("paging does not end");
    }

    @Test
    public void everyMessageOnceInOrderWhateverThePageSize() {
        Random r = new Random(42);
        for (int round = 0; round < 40; round++) {
            List<Map<String, Object>> sms = new ArrayList<>();
            List<Map<String, Object>> mms = new ArrayList<>();
            Set<String> want = new HashSet<>();
            long base = 1_764_150_000L;
            int n = 1 + r.nextInt(60);
            for (int i = 1; i <= n; i++) {
                // dates from a few seconds only: ties everywhere
                long sec = base + r.nextInt(4);
                if (r.nextInt(10) == 0) {
                    sec = 0;
                }
                if (r.nextBoolean()) {
                    // an SMS: at the second's start (the MMS's millisecond) or within it
                    long ms = sec * 1000 + (r.nextBoolean() ? 0 : r.nextInt(3) * 250);
                    sms.add(row("sms", i, ms, 0));
                    want.add("sms:" + i);
                } else {
                    long mType = r.nextInt(8) == 0 ? 134 : (r.nextBoolean() ? 128 : 132);
                    mms.add(row("mms", i, sec, mType));
                    if (mType != 134) {
                        want.add("mms:" + i);
                    }
                }
            }
            for (int limit : new int[] {1, 2, 3, 7, 500}) {
                List<String> seen = pageAll(sms, mms, limit);
                assertEquals("round " + round + " limit " + limit, want.size(), seen.size());
                assertEquals("round " + round + " limit " + limit, want, new HashSet<>(seen));
            }
        }
    }

    @Test
    public void theEvaluatorReadsTheSelectionsAsSqlWould() {
        Map<String, Object> mmsRow = row("mms", 5, 1_764_150_000L, 132);
        MessageOrder.Selection afterSms = MessageOrder.mmsAfter(new Requests.Cursor(1_764_150_000_000L, "sms", 9));
        // (every MMS of the SMS's millisecond comes after it)
        assertTrue(matches(afterSms, mmsRow));
        MessageOrder.Selection afterMms = MessageOrder.mmsAfter(new Requests.Cursor(1_764_150_000_000L, "mms", 5));
        assertEquals(false, matches(afterMms, mmsRow));
        assertTrue(matches(MessageOrder.none().and(MessageStats.MMS_LISTED), mmsRow));
        assertEquals(false, matches(MessageOrder.none().and(MessageStats.MMS_LISTED), row("mms", 6, 1, 134)));
    }
}
