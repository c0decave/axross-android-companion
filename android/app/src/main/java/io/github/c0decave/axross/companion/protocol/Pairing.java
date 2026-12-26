package io.github.c0decave.axross.companion.protocol;

import java.util.function.LongSupplier;

/**
 * Pairing the computer's key (docs/PROTOCOL.md, "Authenticated channel"): the
 * computer offers its public key ({@code pair.begin}), the phone shows a
 * six-digit number made from both keys and both nonces, the user compares
 * it with the computer's screen and says yes or no on the phone, and the
 * computer's own yes ({@code pair.confirm}) lets the phone keep the key.
 * Nothing is kept before both said yes.
 *
 * <p>Plain Java: the screen is a {@link Ui} that the phone's activity
 * implements; the tests give their own clock and answer.
 *
 * <p>One pairing at a time; it lasts {@link #LIFETIME_MS}; after
 * {@link #MAX_FAILED} that ended in no or in silence the phone stops
 * listening for {@link #LOCKOUT_MS} (someone is trying numbers).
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
    private long bornMs;
    /** null: not answered yet. */
    private Boolean userSaid;
    private boolean computerSaid;
    private int failed;
    private long lockedUntilMs;
    private String sas;

    public Pairing(Secure.Pins pins, Ui ui, LongSupplier clock) {
        this.pins = pins;
        this.ui = ui;
        this.clock = clock;
    }

    /**
     * {@code pair.begin}: the computer's key and nonce in; the number shown.
     * Returns the companion's nonce (hex).
     *
     * @throws Secure.Refused {@code busy} while another pairing waits or the phone is locked out,
     *     {@code bad_request} for a key that is not a P-256 point
     */
    public synchronized String begin(Secure.Identity me, String buddyAlg, byte[] buddyKey, byte[] buddyNonce)
            throws Secure.Refused {
        long now = clock.getAsLong();
        expire(now);
        if (now < lockedUntilMs || active) {
            throw new Secure.Refused("busy");
        }
        if (!"p256".equals(buddyAlg) || Secure.p256(buddyKey) == null || buddyNonce == null
                || buddyNonce.length != 32) {
            throw new Secure.Refused("bad_request");
        }
        byte[] mine = Secure.random(32);
        alg = buddyAlg;
        key = buddyKey;
        bornMs = now;
        userSaid = null;
        computerSaid = false;
        active = true;
        sas = Secure.sas(buddyAlg, buddyKey, me.alg(), me.publicKey(), buddyNonce, mine);
        ui.ask(sas, Secure.fingerprint(buddyKey));
        return Secure.hex(mine);
    }

    /** The user on the phone: yes or no. */
    public synchronized void userAnswer(boolean yes) {
        if (!active) {
            return;
        }
        userSaid = yes;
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
    public boolean confirm() throws Secure.Refused, InterruptedException {
        synchronized (this) {
            if (!active) {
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

    /** {@code pair.cancel}: the computer's no. */
    public synchronized void cancel() {
        if (active) {
            end(false);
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
        userSaid = null;
        sas = null;
        if (failure && ++failed >= MAX_FAILED) {
            failed = 0;
            lockedUntilMs = clock.getAsLong() + LOCKOUT_MS;
        }
        ui.clear();
        notifyAll();
    }
}
