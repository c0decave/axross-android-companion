package io.github.c0decave.axross.companion.protocol;

import java.util.function.LongSupplier;

/**
 * Pairing the computer's key (docs/PROTOCOL.md, "Authenticated channel"): the
 * computer offers its public key and a commitment to its nonce
 * ({@code pair.begin}); the phone answers with its key and its own nonce;
 * only then does the computer reveal its nonce ({@code pair.reveal}), which
 * the phone checks against the commitment before it shows anything - a
 * six-digit number made from the whole transcript. The user compares it with
 * the computer's screen and says yes or no on the phone, and the computer's
 * own yes ({@code pair.confirm}) lets the phone keep the key. Nothing is kept
 * before both said yes. Committing first is what stops a relay between the
 * two from choosing a nonce that makes the two numbers equal (review net-2
 * R1).
 *
 * <p>Plain Java: the screen is a {@link Ui} that the phone's activity
 * implements; the tests give their own clock and answer.
 *
 * <p>One pairing at a time; it lasts {@link #LIFETIME_MS}; after
 * {@link #MAX_FAILED} in a row that did not end in two yes - a no, silence, a
 * cancel, a reveal that is not the commitment - the phone stops listening for
 * {@link #LOCKOUT_MS} (someone is trying: a relay that begins, looks and
 * cancels without a number ever shown is stopped by the third).
 */
public final class Pairing {
    public static final long LIFETIME_MS = 120_000L;
    public static final int MAX_FAILED = 3;
    public static final long LOCKOUT_MS = 10 * 60_000L;

    /** The phone's screen: the number to compare. */
    public interface Ui {
        /** A pairing waits for the user: show {@code sas} and the buddy key's {@code fingerprint}. */
        void ask(String sas, String fingerprint);

        /** The pairing ended (answered, expired or cancelled): take the question away. */
        void clear();
    }

    private final Secure.Pins pins;
    private final Ui ui;
    private final LongSupplier clock;

    private boolean active;
    private String alg;
    private byte[] key;
    private byte[] commit;
    private byte[] context;
    private byte[] mine;
    private boolean revealed;
    /** The session that began it: only that one reveals, confirms or cancels. */
    private Object owner;
    /** The session whose pairing the phone's user refused: its confirm is answered {@code denied}. */
    private Object deniedFor;
    private long bornMs;
    /** null: not answered yet. */
    private Boolean userSaid;
    private boolean computerSaid;
    private int failed;
    /** When the first of the counted failures happened (they expire after {@link #LOCKOUT_MS}). */
    private long firstFailedMs;
    private long lockedUntilMs;
    private String sas;

    public Pairing(Secure.Pins pins, Ui ui, LongSupplier clock) {
        this.pins = pins;
        this.ui = ui;
        this.clock = clock;
    }

    /**
     * {@code pair.begin}: the computer's key and commitment in; the phone's
     * nonce out (hex). Nothing is shown until {@link #reveal}.
     *
     * @param sessionContext what ties the pairing to this session: the handshake's two nonces, as text
     * @param sessionOwner the session; no other one can reveal, confirm or cancel
     * @throws Secure.Refused {@code busy} while another pairing waits or the phone is locked out,
     *     {@code bad_request} for a key that is not a P-256 point
     */
    public synchronized String begin(Secure.Identity me, String buddyAlg, byte[] buddyKey, byte[] commitment,
            byte[] sessionContext, Object sessionOwner) throws Secure.Refused {
        long now = clock.getAsLong();
        expire(now);
        if (now < lockedUntilMs || active) {
            throw new Secure.Refused("busy");
        }
        if (lockedUntilMs != 0) {
            // (the lockout is over: a fresh count - review net-3 Java gaps)
            lockedUntilMs = 0;
            failed = 0;
        }
        if (!"p256".equals(buddyAlg) || Secure.p256(buddyKey) == null || commitment == null
                || commitment.length != 32 || sessionContext == null) {
            throw new Secure.Refused("bad_request");
        }
        deniedFor = null;
        mine = Secure.random(32);
        alg = buddyAlg;
        key = buddyKey;
        commit = commitment;
        context = sessionContext;
        owner = sessionOwner;
        revealed = false;
        bornMs = now;
        userSaid = null;
        computerSaid = false;
        active = true;
        sas = null;
        return Secure.hex(mine);
    }

    /**
     * {@code pair.reveal}: the computer's nonce. It must be the one committed
     * to; then, and only then, the number is shown.
     *
     * @throws Secure.Refused {@code bad_request} with no pairing or a second reveal, {@code bad_commit}
     *     for a nonce that is not the committed one (the pairing is over)
     */
    public synchronized void reveal(Secure.Identity me, byte[] buddyNonce, Object by) throws Secure.Refused {
        expire(clock.getAsLong());
        if (!active || by != owner || revealed || buddyNonce == null || buddyNonce.length != 32) {
            throw new Secure.Refused("bad_request");
        }
        byte[] want = Secure.commitment(alg, key, buddyNonce, context);
        if (!Secure.same(want, commit)) {
            end(true);
            throw new Secure.Refused("bad_commit");
        }
        revealed = true;
        sas = Secure.sas(alg, key, me.alg(), me.publicKey(), buddyNonce, mine, context);
        ui.ask(sas, Secure.fingerprint(key));
    }

    /**
     * The user on the phone: yes or no. A no ends the pairing at once (it
     * counts as a failed one): the phone is not left "busy" for other
     * pairings until the computer cancels or two minutes pass (review net-3).
     */
    public synchronized void userAnswer(boolean yes) {
        if (!active) {
            return;
        }
        userSaid = yes;
        if (!yes) {
            deniedFor = owner;
            end(true);
            return;
        }
        notifyAll();
    }

    /**
     * {@code pair.confirm}: the computer's yes. Waits for the phone's user
     * (at most what is left of the pairing's lifetime); pins the key on a
     * double yes.
     *
     * @return true when the key was pinned
     * @throws Secure.Refused {@code bad_request} with no pairing, {@code denied} for a no or silence
     */
    public boolean confirm(Object by) throws Secure.Refused, InterruptedException {
        synchronized (this) {
            if (!active && by != null && by == deniedFor) {
                deniedFor = null;
                throw new Secure.Refused("denied");
            }
            if (!active || !revealed || by != owner) {
                throw new Secure.Refused("bad_request");
            }
            computerSaid = true;
            while (active && userSaid == null) {
                long left = bornMs + LIFETIME_MS - clock.getAsLong();
                if (left <= 0) {
                    break;
                }
                wait(Math.min(left, 1000L));
            }
            boolean yes = active && Boolean.TRUE.equals(userSaid) && computerSaid;
            if (yes) {
                pins.pin(alg, key);
                end(false);
                return true;
            }
            if (active) {
                end(true);
            }
        }
        throw new Secure.Refused("denied");
    }

    /**
     * {@code pair.cancel}: the computer's no. It counts as a failed pairing:
     * a relay that begins and cancels unseen, again and again, is stopped.
     */
    public synchronized void cancel(Object by) {
        if (active && by == owner) {
            end(true);
        }
    }

    public synchronized boolean pending() {
        expire(clock.getAsLong());
        return active;
    }

    private void expire(long now) {
        if (active && now - bornMs > LIFETIME_MS) {
            end(true);
        }
    }

    private void end(boolean failure) {
        active = false;
        key = null;
        commit = null;
        context = null;
        mine = null;
        owner = null;
        revealed = false;
        userSaid = null;
        sas = null;
        long now = clock.getAsLong();
        if (!failure) {
            // (a pairing that worked ends the count)
            failed = 0;
        } else {
            if (failed == 0 || now - firstFailedMs > LOCKOUT_MS) {
                // (failures from long ago are not held against this one)
                failed = 0;
                firstFailedMs = now;
            }
            if (++failed >= MAX_FAILED) {
                failed = 0;
                lockedUntilMs = now + LOCKOUT_MS;
            }
        }
        ui.clear();
        notifyAll();
    }
}
