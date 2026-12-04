package io.github.c0decave.axross.companion.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Revision 5: {@code messages.stats} - why a message the phone has may not
 * be listed (docs/PROTOCOL.md, section 7). Counts only: never a text, a
 * number or a name. Plain Java, fed row by row by SmsStore.
 *
 * <p>What it relies on (AOSP TelephonyProvider):
 * <ul>
 * <li>the {@code threads} table, which {@code mms-sms/conversations?simple=true}
 *     reads unfiltered, counts in {@code message_count} every SMS whose
 *     {@code type != 3} and every MMS whose {@code m_type} is 128, 130 or
 *     132 and {@code msg_box != 3} (MmsSmsDatabaseHelper's
 *     UPDATE_THREAD_COUNT_ON_NEW) - of the whole store;</li>
 * <li>an app that is not the default SMS app reads {@code sms_restricted}
 *     (type 1 and 2 only) and {@code pdu_restricted} (msg_box 1 and 2,
 *     never m_type 130) - since Android 6 (ProviderUtil.isAccessRestricted);</li>
 * <li>since Android 14 every query of sms, pdu and canonical_addresses is
 *     also filtered by the SIMs (sub_id) associated with the calling user
 *     (ProviderUtil.getSelectionBySubIds); the threads table is not.</li>
 * </ul>
 * So {@code sum(message_count) - what the same rule counts of the rows read}
 * is what the provider keeps from the companion.
 */
public final class MessageStats {
    /** SMS type: draft (never counted by message_count). */
    public static final int SMS_DRAFT = 3;
    /** MMS msg_box: drafts. */
    public static final int MMS_BOX_DRAFTS = 3;
    /** MMS m_type: send-req (sent), notification-ind (not downloaded), retrieve-conf (received). */
    public static final int M_SEND_REQ = 128;
    public static final int M_NOTIFICATION_IND = 130;
    public static final int M_RETRIEVE_CONF = 132;

    /** A thread as the threads table has it. */
    private static final class T {
        final long messageCount;
        long readable;

        T(long messageCount) {
            this.messageCount = messageCount;
        }
    }

    private final Map<Long, T> threads = new HashMap<>();
    private long threadsArchived;
    private long threadsNoRecipients;
    private long messageCountSum;

    private long smsTotal;
    private final Map<String, Long> smsByType = new TreeMap<>();
    private final Map<String, Long> smsSubIds = new TreeMap<>();
    private long smsDateZero;
    private long smsNoThread;

    private long mmsTotal;
    private long mmsListed;
    private final Map<String, Long> mmsByBox = new TreeMap<>();
    private final Map<String, Long> mmsByType = new TreeMap<>();
    private final Map<String, Long> mmsSubIds = new TreeMap<>();
    private long mmsDateZero;
    private long mmsNoThread;

    /** Messages whose thread is not in the threads table: thread id -> count. */
    private final Map<Long, Long> orphans = new HashMap<>();
    private long orphanMessages;

    /** Whether message_count counts this SMS (MmsSmsDatabaseHelper). */
    public static boolean smsCounted(int type) {
        return type != SMS_DRAFT;
    }

    /** Whether message_count counts this MMS. */
    public static boolean mmsCounted(int box, int mType) {
        return box != MMS_BOX_DRAFTS
                && (mType == M_SEND_REQ || mType == M_NOTIFICATION_IND || mType == M_RETRIEVE_CONF);
    }

    /**
     * Whether messages.list shows this MMS: a message (sent, received or
     * not downloaded yet), never a delivery or read report (m_type 134,
     * 136), which Android keeps in the same table. A row without m_type
     * (a vendor's) is shown.
     */
    public static boolean mmsListed(Integer mType) {
        return mType == null || mType == M_SEND_REQ || mType == M_NOTIFICATION_IND || mType == M_RETRIEVE_CONF;
    }

    /** The selection messages.list adds for MMS ({@link #mmsListed}). */
    public static final String MMS_LISTED = "m_type IS NULL OR m_type IN (128, 130, 132)";

    /** Call for every thread first; {@code recipientsKnown}: its recipients were resolved. */
    public void thread(long id, long messageCount, boolean archived, boolean recipientsKnown) {
        long n = Math.max(0, messageCount);
        if (threads.put(id, new T(n)) == null) {
            messageCountSum += n;
            if (archived) {
                threadsArchived++;
            }
            if (!recipientsKnown) {
                threadsNoRecipients++;
            }
        }
    }

    private static void inc(Map<String, Long> m, String k) {
        Long v = m.get(k);
        m.put(k, v == null ? 1L : v + 1);
    }

    private void place(Long threadId, boolean counted) {
        if (threadId == null || threadId <= 0) {
            orphanMessages++;
            return;
        }
        T t = threads.get(threadId);
        if (t == null) {
            orphanMessages++;
            Long n = orphans.get(threadId);
            orphans.put(threadId, n == null ? 1L : n + 1);
            return;
        }
        if (counted) {
            t.readable++;
        }
    }

    /** An SMS the companion can read ({@code threadId} null when the row has none). */
    public void sms(Long threadId, int type, long date, Long subId) {
        smsTotal++;
        inc(smsByType, Integer.toString(type));
        inc(smsSubIds, subId == null ? "unknown" : Long.toString(subId));
        if (date <= 0) {
            smsDateZero++;
        }
        if (threadId == null || threadId <= 0) {
            smsNoThread++;
        }
        place(threadId, smsCounted(type));
    }

    /** An MMS the companion can read ({@code date} in seconds, as the provider keeps it). */
    public void mms(Long threadId, int box, Integer mType, long date, Long subId) {
        mmsTotal++;
        if (mmsListed(mType)) {
            mmsListed++;
        }
        inc(mmsByBox, Integer.toString(box));
        inc(mmsByType, mType == null ? "unknown" : Integer.toString(mType));
        inc(mmsSubIds, subId == null ? "unknown" : Long.toString(subId));
        if (date <= 0) {
            mmsDateZero++;
        }
        if (threadId == null || threadId <= 0) {
            mmsNoThread++;
        }
        place(threadId, mType != null && mmsCounted(box, mType));
    }

    /** The thread ids of messages whose thread is not in the threads table, most messages first. */
    public List<Long> orphanThreads() {
        List<Long> out = new ArrayList<>(orphans.keySet());
        Collections.sort(out, (a, b) -> {
            int c = Long.compare(orphans.get(b), orphans.get(a));
            return c != 0 ? c : Long.compare(b, a);
        });
        return out;
    }

    /** What the provider counts in the threads but did not give: never below 0. */
    public long hidden() {
        long readable = 0;
        for (T t : threads.values()) {
            readable += Math.min(t.readable, t.messageCount);
        }
        return Math.max(0, messageCountSum - readable);
    }

    /**
     * The answer's counts. {@code context} (the Android side's facts: the
     * version, the default SMS app, the profile) is merged in as given.
     */
    public Map<String, Object> result(Map<String, Object> context) {
        long empty = 0;
        long countZero = 0;
        long partly = 0;
        long none = 0;
        for (T t : threads.values()) {
            if (t.messageCount == 0) {
                countZero++;
            }
            if (t.readable == 0 && t.messageCount == 0) {
                empty++;
            } else if (t.readable == 0) {
                none++;
            } else if (t.readable < t.messageCount) {
                partly++;
            }
        }
        Map<String, Object> out = Json.obj(
                "threads", Json.obj(
                        "total", (long) threads.size(),
                        "message_count_sum", messageCountSum,
                        "count_zero", countZero,
                        "empty", empty,
                        "none_readable", none,
                        "partly_readable", partly,
                        "archived", threadsArchived,
                        "no_recipients", threadsNoRecipients),
                "sms", Json.obj(
                        "total", smsTotal,
                        "by_type", new TreeMap<String, Object>(smsByType),
                        "sub_ids", new TreeMap<String, Object>(smsSubIds),
                        "date_zero", smsDateZero,
                        "no_thread", smsNoThread),
                "mms", Json.obj(
                        "total", mmsTotal,
                        "listed", mmsListed,
                        "by_box", new TreeMap<String, Object>(mmsByBox),
                        "by_type", new TreeMap<String, Object>(mmsByType),
                        "sub_ids", new TreeMap<String, Object>(mmsSubIds),
                        "date_zero", mmsDateZero,
                        "no_thread", mmsNoThread),
                "orphans", Json.obj(
                        "threads", (long) orphans.size(),
                        "messages", orphanMessages),
                "hidden", hidden());
        if (context != null) {
            out.putAll(context);
        }
        return out;
    }

    /**
     * The orphan threads' page of threads.list: the threads table's rows
     * come first ({@code count} of them), then the orphans in
     * {@code orphanThreads()} order. Returns the orphans' indices
     * [from, to) for a page at {@code offset} of {@code limit}.
     */
    public static int[] orphanRange(int count, int orphans, int offset, int limit) {
        int from = Math.max(0, offset - count);
        int to = Math.max(0, Math.min(orphans, offset + limit - count));
        if (from > to) {
            from = to;
        }
        return new int[] {from, to};
    }
}
