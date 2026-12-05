package io.github.c0decave.axross.companion.protocol;

import java.util.function.LongPredicate;

/**
 * backup.restore.*'s states, plain Java (JVM-tested); Restore (Android)
 * does what they ask for: the question's notification shown or cancelled,
 * the "make your messaging app the default again" notification.
 *
 * <p>One restore at a time. It belongs to the session that began it:
 * {@code chunk} and {@code end} come on that session only, and when that
 * session closes the restore ends with it (buddy 0.2.0 reviews F2/M3) -
 * an approved one then asks the user to give the default SMS app back, a
 * waiting one loses its question, so a later tap on the phone can neither
 * approve it nor take the SMS role for a computer that is gone.
 *
 * <p>{@code end} is accepted in every state but ended, on the restore's
 * own session: {@code waiting_for_user} (the computer cancelled while the
 * phone asks, or gave up waiting), {@code approved}, and the answers
 * {@code denied}, {@code not_default_sms_app}, {@code expired}.
 */
public final class RestoreStates {
    public static final String WAITING = "waiting_for_user";
    public static final String APPROVED = "approved";
    public static final String DENIED = "denied";
    public static final String NOT_DEFAULT = "not_default_sms_app";
    public static final String EXPIRED = "expired";
    public static final String ENDED = "ended";

    /** The one restore there may be. */
    public static final class State {
        public final long id;
        public final long sessionNumber;
        public final int count;
        public final String source;
        public final String previousDefault;
        private String state = WAITING;
        private long inserted;
        private long skipped;
        private long rejected;

        State(long id, long sessionNumber, int count, String source, String previousDefault) {
            this.id = id;
            this.sessionNumber = sessionNumber;
            this.count = count;
            this.source = source;
            this.previousDefault = previousDefault;
        }
    }

    /** A restore that ended (by {@code end} or its session's close), and what is left to do. */
    public static final class Ended {
        public final long id;
        public final long inserted;
        public final long skipped;
        public final long rejected;
        public final String previousDefault;
        /** It was waiting for the user: the question's notification goes. */
        public final boolean cancelQuestion;
        /**
         * It was approved (the companion may have been made the default SMS
         * app for it): the user is asked to make their own app the default
         * again - when the companion still is.
         */
        public final boolean giveDefaultBack;

        Ended(State s, boolean cancelQuestion, boolean giveDefaultBack) {
            this.id = s.id;
            this.inserted = s.inserted;
            this.skipped = s.skipped;
            this.rejected = s.rejected;
            this.previousDefault = s.previousDefault;
            this.cancelQuestion = cancelQuestion;
            this.giveDefaultBack = giveDefaultBack;
        }
    }

    private long nextId = 1;
    private State current;

    /** denied, not_default_sms_app, expired, ended: nothing more happens to it. */
    private static boolean finished(String state) {
        return ENDED.equals(state) || DENIED.equals(state) || EXPIRED.equals(state) || NOT_DEFAULT.equals(state);
    }

    /** The restore's state now (null: there is none of this id). */
    public synchronized String state(long id) {
        return current != null && current.id == id ? current.state : null;
    }

    /**
     * The restore of this id while it waits for the user's answer and its
     * session is still there (what RestoreActivity shows and answers), else
     * null.
     */
    public synchronized State waiting(long id, LongPredicate alive) {
        State s = current;
        if (s == null || s.id != id || !WAITING.equals(s.state) || !alive.test(s.sessionNumber)) {
            return null;
        }
        return s;
    }

    /**
     * A restore whose session is gone without its close having ended it:
     * ended now. Null when there is none.
     */
    public synchronized Ended reap(LongPredicate alive) {
        State s = current;
        if (s == null || ENDED.equals(s.state) || alive.test(s.sessionNumber)) {
            return null;
        }
        return endNow(s);
    }

    /**
     * backup.restore.begin: a new restore, waiting for the user. Busy while
     * another one runs on a session that is still there; one of a session
     * that is gone counts as ended.
     *
     * @param defaultNow the default SMS app's package now
     * @param ownPackage the companion's own package
     */
    public synchronized State begin(long sessionNumber, int count, String source, String defaultNow,
            String ownPackage, LongPredicate alive) throws RequestException {
        State old = current;
        if (old != null && !finished(old.state) && alive.test(old.sessionNumber)) {
            throw new RequestException(ErrorCode.BUSY, "a restore is in progress");
        }
        State s = new State(nextId++, sessionNumber, count, source, previousDefault(old, defaultNow, ownPackage));
        current = s;
        return s;
    }

    /**
     * The user's own default SMS app, as a new restore reports it (buddy
     * 0.2.0 confirmation review I1): while the companion is still the
     * default - made so for an earlier restore that ended (by end, its
     * session's close or a reap) before the user gave the role back - the
     * default now is the companion itself, so the earlier restore's
     * {@code previousDefault} (read while the user's app still was the
     * default) is taken instead. Otherwise the default now.
     */
    static String previousDefault(State old, String defaultNow, String ownPackage) {
        boolean companionIsDefault = ownPackage != null && ownPackage.equals(defaultNow);
        if (companionIsDefault && old != null && old.previousDefault != null
                && !old.previousDefault.equals(ownPackage)) {
            return old.previousDefault;
        }
        return defaultNow;
    }

    /**
     * The user's answer, or the timeout ({@code expired}): taken only while
     * the restore waits and its session is there.
     *
     * @return the restore it was taken for (to tell its session), or null
     */
    public synchronized State decide(long id, String state, LongPredicate alive) {
        State s = waiting(id, alive);
        if (s == null) {
            return null;
        }
        s.state = state;
        return s;
    }

    /** chunk: the session's approved restore, or why not. */
    public synchronized State approved(long sessionNumber, long id) throws RequestException {
        State s = current;
        if (s == null || s.id != id || s.sessionNumber != sessionNumber || ENDED.equals(s.state)) {
            throw new RequestException(ErrorCode.NOT_FOUND, "no such restore");
        }
        if (DENIED.equals(s.state)) {
            throw new RequestException(ErrorCode.USER_DENIED, "the phone's user said no");
        }
        if (!APPROVED.equals(s.state)) {
            throw new RequestException(ErrorCode.BAD_REQUEST, "the restore is not approved",
                    Json.obj("field", "restore_id"));
        }
        return s;
    }

    /** A chunk's counts, added to its restore's. */
    public synchronized void counted(State s, long inserted, long skipped, long rejected) {
        s.inserted += inserted;
        s.skipped += skipped;
        s.rejected += rejected;
    }

    /**
     * backup.restore.end: on the restore's own session, in any state but
     * ended (waiting, approved, or an answer that was not yes).
     */
    public synchronized Ended end(long sessionNumber, long id) throws RequestException {
        State s = current;
        if (s == null || s.id != id || s.sessionNumber != sessionNumber || ENDED.equals(s.state)) {
            throw new RequestException(ErrorCode.NOT_FOUND, "no such restore");
        }
        return endNow(s);
    }

    /** A session closed: its restore, if any and not ended yet, ends. Null when there was none. */
    public synchronized Ended closed(long sessionNumber) {
        State s = current;
        if (s == null || s.sessionNumber != sessionNumber || ENDED.equals(s.state)) {
            return null;
        }
        return endNow(s);
    }

    private Ended endNow(State s) {
        boolean waiting = WAITING.equals(s.state);
        boolean approved = APPROVED.equals(s.state);
        s.state = ENDED;
        return new Ended(s, waiting, approved);
    }
}
