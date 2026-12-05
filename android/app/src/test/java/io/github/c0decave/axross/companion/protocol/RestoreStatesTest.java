package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashSet;
import java.util.Set;
import java.util.function.LongPredicate;
import org.junit.Test;

/**
 * backup.restore.*'s states (buddy 0.2.0 reviews: correctness F2,
 * robustness M3) - a restore ends with its session, a waiting one can no
 * longer be approved, end is taken while it waits.
 */
public class RestoreStatesTest {
    static final String OWN = "io.github.c0decave.axross.companion";
    static final String GM = "com.google.android.apps.messaging";

    /** The open sessions, by number. */
    private final Set<Long> open = new HashSet<>();
    private final LongPredicate alive = open::contains;

    private RestoreStates.State begin(RestoreStates r, long session) throws RequestException {
        open.add(session);
        return r.begin(session, 3, "backup.jsonl", "com.google.android.apps.messaging", OWN, alive);
    }

    private static void assertCode(String code, ThrowingRunnable r) {
        try {
            r.run();
            fail("expected " + code);
        } catch (RequestException e) {
            assertEquals(code, e.code);
        }
    }

    private interface ThrowingRunnable {
        void run() throws RequestException;
    }

    @Test
    public void aClosedSessionEndsItsApprovedRestoreAndAsksForTheDefaultBack() throws Exception {
        RestoreStates r = new RestoreStates();
        RestoreStates.State s = begin(r, 1);
        assertNotNull(r.decide(s.id, RestoreStates.APPROVED, alive));
        r.counted(s, 500, 2, 1);
        open.remove(1L);
        RestoreStates.Ended e = r.closed(1);
        assertNotNull(e);
        assertTrue(e.giveDefaultBack);
        assertFalse(e.cancelQuestion);
        assertEquals(500, e.inserted);
        assertEquals("com.google.android.apps.messaging", e.previousDefault);
        assertEquals(RestoreStates.ENDED, r.state(s.id));
        // (once only)
        assertNull(r.closed(1));
        // (no more chunks for it)
        assertCode(ErrorCode.NOT_FOUND, () -> r.approved(1, s.id));
    }

    @Test
    public void aClosedSessionWithdrawsItsWaitingQuestion() throws Exception {
        RestoreStates r = new RestoreStates();
        RestoreStates.State s = begin(r, 1);
        open.remove(1L);
        RestoreStates.Ended e = r.closed(1);
        assertNotNull(e);
        assertTrue(e.cancelQuestion);
        assertFalse(e.giveDefaultBack);
        assertNull(r.waiting(s.id, alive));
    }

    @Test
    public void anAnswerAfterTheCloseDoesNothing() throws Exception {
        RestoreStates r = new RestoreStates();
        RestoreStates.State s = begin(r, 1);
        open.remove(1L);
        r.closed(1);
        assertNull(r.decide(s.id, RestoreStates.APPROVED, alive));
        assertNull(r.decide(s.id, RestoreStates.EXPIRED, alive));
        assertEquals(RestoreStates.ENDED, r.state(s.id));
        // (nor while the session is gone but its close has not run yet: the
        // screen shows nothing, a tap takes nothing)
        RestoreStates.State t = begin(r, 2);
        open.remove(2L);
        assertNull(r.waiting(t.id, alive));
        assertNull(r.decide(t.id, RestoreStates.APPROVED, alive));
        assertEquals(RestoreStates.WAITING, r.state(t.id));
    }

    @Test
    public void aClosedSessionsRestoreIsNotBusy() throws Exception {
        RestoreStates r = new RestoreStates();
        RestoreStates.State s = begin(r, 1);
        r.decide(s.id, RestoreStates.APPROVED, alive);
        // (busy while its session is there)
        open.add(2L);
        assertCode(ErrorCode.BUSY, () -> r.begin(2, 1, null, null, OWN, alive));
        open.remove(1L);
        r.closed(1);
        RestoreStates.State t = r.begin(2, 1, null, null, OWN, alive);
        assertEquals(RestoreStates.WAITING, r.state(t.id));
        assertTrue(t.id > s.id);
    }

    @Test
    public void aGoneSessionsRestoreIsNotBusyEvenBeforeItsClose() throws Exception {
        RestoreStates r = new RestoreStates();
        RestoreStates.State s = begin(r, 1);
        r.decide(s.id, RestoreStates.APPROVED, alive);
        open.remove(1L);
        open.add(2L);
        // (reap ends it the way the close would)
        RestoreStates.Ended e = r.reap(alive);
        assertNotNull(e);
        assertTrue(e.giveDefaultBack);
        assertNull(r.reap(alive));
        assertNotNull(r.begin(2, 1, null, null, OWN, alive));
        // (and begin alone does not call it busy either)
        RestoreStates q = new RestoreStates();
        open.add(3L);
        RestoreStates.State u = q.begin(3, 1, null, null, OWN, alive);
        q.decide(u.id, RestoreStates.APPROVED, alive);
        open.remove(3L);
        assertNotNull(q.begin(2, 1, null, null, OWN, alive));
    }

    @Test
    public void endWhileWaitingWithdrawsTheQuestion() throws Exception {
        RestoreStates r = new RestoreStates();
        RestoreStates.State s = begin(r, 1);
        RestoreStates.Ended e = r.end(1, s.id);
        assertTrue(e.cancelQuestion);
        assertFalse(e.giveDefaultBack);
        assertEquals(0, e.inserted);
        // (a tap on the phone afterwards takes nothing)
        assertNull(r.decide(s.id, RestoreStates.APPROVED, alive));
        // (ended once)
        assertCode(ErrorCode.NOT_FOUND, () -> r.end(1, s.id));
    }

    @Test
    public void endIsTheRestoresOwnSessionsInEveryStateButEnded() throws Exception {
        for (String answer : new String[] {RestoreStates.APPROVED, RestoreStates.DENIED,
                RestoreStates.NOT_DEFAULT, RestoreStates.EXPIRED}) {
            RestoreStates r = new RestoreStates();
            RestoreStates.State s = begin(r, 1);
            assertNotNull(r.decide(s.id, answer, alive));
            // (another session: not its restore)
            open.add(2L);
            assertCode(ErrorCode.NOT_FOUND, () -> r.end(2, s.id));
            assertCode(ErrorCode.NOT_FOUND, () -> r.end(1, s.id + 1));
            RestoreStates.Ended e = r.end(1, s.id);
            assertEquals(answer, RestoreStates.APPROVED.equals(answer), e.giveDefaultBack);
            assertFalse(answer, e.cancelQuestion);
            // (a close afterwards changes nothing)
            assertNull(r.closed(1));
        }
    }

    @Test
    public void anotherSessionsCloseLeavesTheRestore() throws Exception {
        RestoreStates r = new RestoreStates();
        RestoreStates.State s = begin(r, 1);
        r.decide(s.id, RestoreStates.APPROVED, alive);
        assertNull(r.closed(2));
        assertEquals(RestoreStates.APPROVED, r.state(s.id));
        assertEquals(s, r.approved(1, s.id));
    }

    @Test
    public void chunksOnlyWhenApproved() throws Exception {
        RestoreStates r = new RestoreStates();
        RestoreStates.State s = begin(r, 1);
        assertCode(ErrorCode.BAD_REQUEST, () -> r.approved(1, s.id));
        r.decide(s.id, RestoreStates.DENIED, alive);
        assertCode(ErrorCode.USER_DENIED, () -> r.approved(1, s.id));
    }

    /**
     * Confirmation review I1: a restore begun while the companion is still
     * the default (an earlier, approved restore ended - reaped, closed or
     * by end - before the user gave the role back) reports the earlier
     * one's previous default, the user's app, not the companion itself.
     */
    @Test
    public void theNextRestoreKeepsTheUsersAppAsThePreviousDefault() throws Exception {
        RestoreStates r = new RestoreStates();
        RestoreStates.State s = begin(r, 1);
        assertEquals(GM, s.previousDefault);
        r.decide(s.id, RestoreStates.APPROVED, alive);
        // (session 1 gone without its close: reaped by the next begin)
        open.remove(1L);
        open.add(2L);
        assertNotNull(r.reap(alive));
        RestoreStates.State t = r.begin(2, 1, null, OWN, OWN, alive);
        assertEquals(GM, r.end(2, t.id).previousDefault);
        // (and again after that one: still the user's app)
        open.add(3L);
        RestoreStates.State u = r.begin(3, 1, null, OWN, OWN, alive);
        assertEquals(GM, u.previousDefault);
        // (the user gave the role back, or made another app the default: what is default now)
        r.closed(3);
        open.add(4L);
        assertEquals("com.example.sms", r.begin(4, 1, null, "com.example.sms", OWN, alive).previousDefault);
        // (no earlier restore to ask: the default now, even the companion itself)
        assertEquals(OWN, new RestoreStates().begin(4, 1, null, OWN, OWN, alive).previousDefault);
        assertNull(new RestoreStates().begin(4, 1, null, null, OWN, alive).previousDefault);
    }
}
