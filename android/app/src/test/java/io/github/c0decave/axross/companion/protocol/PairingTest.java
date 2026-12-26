package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/** The pairing's rules: both must say yes, one at a time, a lockout after three failures. */
public class PairingTest {
    private final AtomicLong now = new AtomicLong(1_000);
    private final String[][] pinned = new String[1][];
    private String shown;

    private final Secure.Pins pins = new Secure.Pins() {
        @Override
        public String[] buddy() {
            return pinned[0];
        }

        @Override
        public void pin(String alg, byte[] key) {
            pinned[0] = new String[] {alg, Secure.hex(key)};
        }

        @Override
        public void forget() {
            pinned[0] = null;
        }
    };

    private final Pairing.Ui ui = new Pairing.Ui() {
        @Override
        public void ask(String sas, String fingerprint) {
            shown = sas;
        }

        @Override
        public void clear() {
            shown = null;
        }
    };

    private final Pairing pairing = new Pairing(pins, ui, now::get);

    private Secure.Identity me() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair k = g.generateKeyPair();
        final byte[] pub = Secure.point((ECPublicKey) k.getPublic());
        return new Secure.Identity() {
            @Override
            public String alg() {
                return "p256";
            }

            @Override
            public byte[] publicKey() {
                return pub;
            }

            @Override
            public byte[] sign(byte[] m) {
                return new byte[0];
            }
        };
    }

    private byte[] buddyKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return Secure.point((ECPublicKey) g.generateKeyPair().getPublic());
    }

    private static final byte[] CONTEXT = "0a0a0b0b".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private final Object session = new Object();
    private byte[] nonce;

    /** The computer's begin: key, commitment to a fresh nonce. */
    private String begin(Secure.Identity me, byte[] key) throws Exception {
        nonce = Secure.random(32);
        return pairing.begin(me, "p256", key, Secure.commitment("p256", key, nonce, CONTEXT), CONTEXT, session);
    }

    @Test
    public void nothingIsPinnedUntilBothSaidYes() throws Exception {
        Secure.Identity me = me();
        byte[] key = buddyKey();
        String mine = begin(me, key);
        assertEquals(64, mine.length());
        assertNull("no number before the reveal", shown);
        pairing.reveal(me, nonce, session);
        assertNotNull(shown);
        assertEquals(Secure.sas("p256", key, "p256", me.publicKey(), nonce, Secure.unhex(mine), CONTEXT), shown);
        assertNull(pinned[0]);
        // the user says yes first, then the computer confirms
        pairing.userAnswer(true);
        assertTrue(pairing.confirm(session));
        assertEquals(Secure.hex(key), pinned[0][1]);
        assertNull("the question is taken away", shown);
    }

    @Test
    public void aRevealThatIsNotTheCommitmentShowsNothingAndCounts() throws Exception {
        Secure.Identity me = me();
        begin(me, buddyKey());
        byte[] other = nonce.clone();
        other[0] ^= 1;
        try {
            pairing.reveal(me, other, session);
            fail("a nonce that was not committed to was taken");
        } catch (Secure.Refused e) {
            assertEquals("bad_commit", e.code);
        }
        assertNull(shown);
        assertFalse(pairing.pending());
    }

    @Test
    public void onlyTheBeginningSessionCanRevealConfirmOrCancel() throws Exception {
        Secure.Identity me = me();
        begin(me, buddyKey());
        try {
            pairing.reveal(me, nonce, new Object());
            fail("another session revealed");
        } catch (Secure.Refused e) {
            assertEquals("bad_request", e.code);
        }
        pairing.cancel(new Object());
        assertTrue("another session's cancel is no cancel", pairing.pending());
        pairing.reveal(me, nonce, session);
        try {
            pairing.confirm(new Object());
            fail("another session confirmed");
        } catch (Secure.Refused e) {
            assertEquals("bad_request", e.code);
        }
    }

    @Test
    public void aNoOnThePhoneKeepsNothing() throws Exception {
        Secure.Identity me = me();
        begin(me, buddyKey());
        pairing.reveal(me, nonce, session);
        pairing.userAnswer(false);
        try {
            pairing.confirm(session);
            fail("paired on a no");
        } catch (Secure.Refused e) {
            assertEquals("denied", e.code);
        }
        assertNull(pinned[0]);
    }

    @Test
    public void aNoFreesThePhoneAtOnce() throws Exception {
        Secure.Identity me = me();
        begin(me, buddyKey());
        pairing.reveal(me, nonce, session);
        pairing.userAnswer(false);
        assertFalse("a no ends the pairing: the phone is not busy", pairing.pending());
        assertNull(shown);
        // the next pairing can begin straight away (one strike so far)
        begin(me, buddyKey());
        assertTrue(pairing.pending());
    }

    @Test
    public void aSuccessfulPairingResetsTheStrikes() throws Exception {
        Secure.Identity me = me();
        // two failures ...
        for (int i = 0; i < Pairing.MAX_FAILED - 1; i++) {
            begin(me, buddyKey());
            pairing.cancel(session);
        }
        // ... then a pairing that works ...
        byte[] key = buddyKey();
        begin(me, key);
        pairing.reveal(me, nonce, session);
        pairing.userAnswer(true);
        assertTrue(pairing.confirm(session));
        // ... and two more failures do not lock the door (the count started again)
        for (int i = 0; i < Pairing.MAX_FAILED - 1; i++) {
            begin(me, buddyKey());
            pairing.cancel(session);
        }
        begin(me, buddyKey());
        assertTrue(pairing.pending());
    }

    @Test
    public void failuresFromLongAgoAreNotHeldAgainstANewOne() throws Exception {
        Secure.Identity me = me();
        for (int i = 0; i < Pairing.MAX_FAILED - 1; i++) {
            begin(me, buddyKey());
            pairing.cancel(session);
        }
        now.addAndGet(Pairing.LOCKOUT_MS + 1);
        // the third failure, long after the first two: no lockout
        begin(me, buddyKey());
        pairing.cancel(session);
        begin(me, buddyKey());
        assertTrue(pairing.pending());
    }

    @Test
    public void silenceExpiresAndThreeFailuresLockTheDoor() throws Exception {
        for (int i = 0; i < Pairing.MAX_FAILED; i++) {
            begin(me(), buddyKey());
            now.addAndGet(Pairing.LIFETIME_MS + 1);
            assertFalse(pairing.pending());
        }
        try {
            begin(me(), buddyKey());
            fail("opened during the lockout");
        } catch (Secure.Refused e) {
            assertEquals("busy", e.code);
        }
        now.addAndGet(Pairing.LOCKOUT_MS + 1);
        begin(me(), buddyKey());
        assertTrue(pairing.pending());
    }

    @Test
    public void beginAndCancelUnseenThreeTimesLocksTheDoor() throws Exception {
        // a relay that tries commitments without ever showing a number
        for (int i = 0; i < Pairing.MAX_FAILED; i++) {
            begin(me(), buddyKey());
            pairing.cancel(session);
        }
        try {
            begin(me(), buddyKey());
            fail("opened during the lockout");
        } catch (Secure.Refused e) {
            assertEquals("busy", e.code);
        }
    }

    @Test
    public void oneAtATimeAndOnlyAKeyThatIsAPoint() throws Exception {
        begin(me(), buddyKey());
        try {
            begin(me(), buddyKey());
            fail("two at once");
        } catch (Secure.Refused e) {
            assertEquals("busy", e.code);
        }
        pairing.cancel(session);
        try {
            begin(me(), new byte[65]);
            fail("a key that is no point");
        } catch (Secure.Refused e) {
            assertEquals("bad_request", e.code);
        }
    }
}
