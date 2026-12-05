package io.github.c0decave.axross.companion;

import android.content.Context;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.RequestException;
import io.github.c0decave.axross.companion.protocol.Requests;
import io.github.c0decave.axross.companion.protocol.RestoreStates;
import io.github.c0decave.axross.companion.protocol.Session;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongPredicate;

/**
 * backup.restore.*: one restore at a time on the phone. It starts only
 * after the phone's user said yes on the phone ({@link RestoreActivity})
 * and while the companion is the default SMS app (Android lets only that
 * app write messages). Version 1 restores SMS; MMS items are counted as
 * rejected.
 *
 * <p>The states are {@link RestoreStates}' (JVM-tested); this class does
 * what Android does with them. A restore belongs to its session: when that
 * session closes, the restore ends ({@link #closed}).
 */
final class Restore {
    static final long ANSWER_MS = 5 * 60_000L;

    static final String WAITING = RestoreStates.WAITING;
    static final String APPROVED = RestoreStates.APPROVED;
    static final String DENIED = RestoreStates.DENIED;
    static final String NOT_DEFAULT = RestoreStates.NOT_DEFAULT;
    static final String EXPIRED = RestoreStates.EXPIRED;
    static final String ENDED = RestoreStates.ENDED;

    private final Context context;
    private final Backend backend;
    private final RestoreStates states = new RestoreStates();
    /** Whether a session (by its number) is still open. */
    private final LongPredicate alive;

    Restore(Context context, Backend backend) {
        this.context = context;
        this.backend = backend;
        this.alive = backend::sessionOpen;
    }

    /** What RestoreActivity shows, or null when no restore waits (or its session is gone). */
    RestoreStates.State waiting(long id) {
        return states.waiting(id, alive);
    }

    synchronized void begin(Session.Call call, Requests.RestoreBegin req) throws RequestException {
        Perms.require(context, "READ_SMS");
        if (!Perms.notificationsShown(context)) {
            // (the question is asked through a notification)
            throw RequestException.permission("POST_NOTIFICATIONS");
        }
        // (one whose session went without its close ending it: ended now)
        after(states.reap(alive), R.string.note_default_after_restore_stopped);
        // (the companion still the default from an earlier restore: that
        // one's previous default is the user's app - confirmation review I1)
        final RestoreStates.State s = states.begin(call.session().number, req.smsCount, req.source,
                Perms.defaultSmsPackage(context), context.getPackageName(), alive);
        call.ok(Json.obj("restore_id", s.id, "state", WAITING));
        L.i("restore " + s.id + ": asking the user");
        Notes.restoreQuestion(context, s.id, s.count);
        Runnable expire = () -> decide(s.id, EXPIRED);
        backend.timers().schedule(expire, ANSWER_MS, TimeUnit.MILLISECONDS);
    }

    /**
     * The user's answer (from RestoreActivity), or the timeout. Taken only
     * while the restore waits and its session is open.
     *
     * @return whether it was taken
     */
    boolean decide(long id, String state) {
        RestoreStates.State s = states.decide(id, state, alive);
        if (s == null) {
            return false;
        }
        Notes.cancelRestoreQuestion(context);
        L.i("restore " + id + ": " + state);
        backend.toSession(s.sessionNumber, "backup.restore.state", Json.obj("restore_id", id, "state", state));
        return true;
    }

    synchronized void chunk(Session.Call call, Requests.RestoreChunk req) throws RequestException {
        RestoreStates.State s = states.approved(call.session().number, req.restoreId);
        Perms.requireDefaultSmsApp(context, "restore messages");
        // (every item checked before any is written; one that breaks the
        // limits is rejected alone, never the whole chunk)
        List<Requests.RestoreSms> items = new ArrayList<>();
        int rejected = 0;
        for (Object item : req.items) {
            Requests.RestoreSms sms = Requests.restoreSms(item);
            if (sms == null) {
                rejected++;
            } else {
                items.add(sms);
            }
        }
        int inserted = 0;
        int skipped = 0;
        for (Requests.RestoreSms sms : items) {
            if (backend.store().insertIfNew(sms)) {
                inserted++;
            } else {
                skipped++;
            }
        }
        states.counted(s, inserted, skipped, rejected);
        call.ok(Json.obj("inserted", (long) inserted, "skipped", (long) skipped, "rejected", (long) rejected));
    }

    /**
     * backup.restore.end: on the restore's own session, in any state but
     * ended - waiting (the computer cancelled while the phone asks: the
     * question goes), approved, or an answer that was not yes.
     */
    synchronized void end(Session.Call call, long id) throws RequestException {
        RestoreStates.Ended e = states.end(call.session().number, id);
        after(e, R.string.note_default_after_restore);
        call.ok(Json.obj("inserted", e.inserted, "skipped", e.skipped, "rejected", e.rejected,
                "previous_default_sms_package", e.previousDefault));
    }

    /**
     * A session closed (Backend.closed): its restore ends with it, as if
     * it had sent end - approved, the user is asked to make their own
     * messaging app the default again; waiting, the question goes, so a
     * later tap on the phone cannot approve it (buddy 0.2.0 reviews F2/M3).
     */
    synchronized void closed(Session session) {
        after(states.closed(session.number), R.string.note_default_after_restore_stopped);
    }

    /** What is left to do once a restore ended. */
    private void after(RestoreStates.Ended e, int defaultText) {
        if (e == null) {
            return;
        }
        L.i("restore " + e.id + ": ended (" + e.inserted + " inserted, " + e.skipped + " skipped, " + e.rejected
                + " rejected)");
        if (e.cancelQuestion) {
            Notes.cancelRestoreQuestion(context);
        }
        if (e.giveDefaultBack && Perms.isDefaultSmsApp(context)) {
            Notes.giveDefaultBack(context, defaultText);
        }
    }
}
