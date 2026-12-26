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

    @Test
    public void nothingIsPinnedUntilBothSaidYes() throws Exception {
        Secure.Identity me = me();
        byte[] key = buddyKey();
        String mine = pairing.begin(me, "p256", key, Secure.random(32));
        assertEquals(64, mine.length());
        assertNotNull(shown);
        assertNull(pinned[0]);
        // the user says yes first, then the computer confirms
        pairing.userAnswer(true);
        assertTrue(pairing.confirm());
        assertEquals(Secure.hex(key), pinned[0][1]);
        assertNull("the question is taken away", shown);
    }

    @Test
    public void aNoOnThePhoneKeepsNothing() throws Exception {
        pairing.begin(me(), "p256", buddyKey(), Secure.random(32));
        pairing.userAnswer(false);
        try {
            pairing.confirm();
            fail("paired on a no");
        } catch (Secure.Refused e) {
            assertEquals("denied", e.code);
        }
        assertNull(pinned[0]);
    }

    @Test
    public void silenceExpiresAndThreeFailuresLockTheDoor() throws Exception {
        for (int i = 0; i < Pairing.MAX_FAILED; i++) {
            pairing.begin(me(), "p256", buddyKey(), Secure.random(32));
            now.addAndGet(Pairing.LIFETIME_MS + 1);
            assertFalse(pairing.pending());
        }
        try {
            pairing.begin(me(), "p256", buddyKey(), Secure.random(32));
            fail("opened during the lockout");
        } catch (Secure.Refused e) {
            assertEquals("busy", e.code);
        }
        now.addAndGet(Pairing.LOCKOUT_MS + 1);
        pairing.begin(me(), "p256", buddyKey(), Secure.random(32));
        assertTrue(pairing.pending());
    }

    @Test
    public void oneAtATimeAndOnlyAKeyThatIsAPoint() throws Exception {
        pairing.begin(me(), "p256", buddyKey(), Secure.random(32));
        try {
            pairing.begin(me(), "p256", buddyKey(), Secure.random(32));
            fail("two at once");
        } catch (Secure.Refused e) {
            assertEquals("busy", e.code);
        }
        pairing.cancel();
        try {
            pairing.begin(me(), "p256", new byte[65], Secure.random(32));
            fail("a key that is no point");
        } catch (Secure.Refused e) {
            assertEquals("bad_request", e.code);
        }
    }
}
