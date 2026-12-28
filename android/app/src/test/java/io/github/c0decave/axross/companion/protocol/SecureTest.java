package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import org.junit.Test;

/**
 * The authenticated channel against buddy's secure.rs: the shared vector
 * (protocol/fixtures/secure.json) computed here must equal what buddy
 * computes, and a whole {@code secure.begin} runs against a key made in
 * memory. (Not run where this was written: no JDK there.)
 */
public class SecureTest {
    private static byte[] seq(int start, int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) {
            b[i] = (byte) (start + i);
        }
        return b;
    }

    private static byte[] point(int start) {
        byte[] b = new byte[65];
        b[0] = 4;
        System.arraycopy(seq(start, 64), 0, b, 1, 64);
        return b;
    }

    private static String rep(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(s);
        }
        return sb.toString();
    }

    /** docs/PROTOCOL.md section 13, "The fingerprint": the vectors buddy's tests read too. */
    @SuppressWarnings("unchecked")
    @Test
    public void theFingerprintIsTheDocumentedStringOfTheFixture() throws Exception {
        java.util.Map<String, Object> doc = Wire.fixture("fixtures/fingerprint.json");
        java.util.List<Object> vectors = (java.util.List<Object>) doc.get("vectors");
        assertTrue(vectors.size() >= 3);
        for (Object o : vectors) {
            java.util.Map<String, Object> v = (java.util.Map<String, Object>) o;
            byte[] key = Secure.unhex((String) v.get("key"));
            assertEquals(65, key.length);
            assertEquals(v.get("sha256"), Secure.hex(Secure.sha256(key)));
            assertEquals((String) v.get("name"), v.get("display"), Secure.fingerprintGrouped(key));
            assertEquals(((String) v.get("display")).replace(" ", ""), Secure.fingerprint(key));
        }
    }

    /** protocol/fixtures/secure.json: the shared vector, read from the file buddy's test reads. */
    @SuppressWarnings("unchecked")
    @Test
    public void theSharedVectorIsBuddys() throws Exception {
        java.util.Map<String, Object> doc = Wire.fixture("fixtures/secure.json");
        byte[] buddy = point(0x10);
        byte[] comp = point(0x50);
        byte[] ceph = point(0x90);
        byte[] keph = point(0xd0);
        byte[] challenge = seq(0x30, 32);
        byte[] hello = seq(0x70, 32);
        String cn = rep("0a", 32);
        String sn = rep("0b", 32);
        byte[] context = (cn + sn).getBytes(StandardCharsets.UTF_8);
        byte[] ones = new byte[32];
        byte[] twos = new byte[32];
        java.util.Arrays.fill(ones, (byte) 1);
        java.util.Arrays.fill(twos, (byte) 2);
        assertEquals(doc.get("pair_commitment"), Secure.hex(Secure.commitment("p256", buddy, ones, context)));
        assertEquals(doc.get("sas"), Secure.sas("p256", buddy, "p256", comp, ones, twos, context));
        byte[] bmsg = Secure.transcript("buddy", cn, sn, ceph, new byte[0], challenge, "p256", buddy, "p256", comp,
                hello);
        byte[] cmsg = Secure.transcript("companion", cn, sn, ceph, keph, challenge, "p256", buddy, "p256", comp,
                hello);
        assertEquals(doc.get("buddy_message_sha256"), Secure.hex(Secure.sha256(bmsg)));
        assertEquals(doc.get("companion_message_sha256"), Secure.hex(Secure.sha256(cmsg)));
        byte[] shared = new byte[32];
        for (int i = 0; i < 32; i++) {
            shared[i] = (byte) (0xa0 + i);
        }
        byte[][] keys = Secure.derive(shared, cmsg);
        assertEquals(doc.get("client_to_companion_key"), Secure.hex(keys[0]));
        assertEquals(doc.get("companion_to_client_key"), Secure.hex(keys[1]));
        byte[] frame = {0, 0, 0, 3, 1, '{', '}'};
        Secure.Half c2s = new Secure.Half(keys[0]);
        java.util.List<Object> want = (java.util.List<Object>) doc.get("sealed_frames_client_to_companion");
        assertEquals(want.get(0), Secure.hex(c2s.sealFrame(frame)));
        assertEquals(want.get(1), Secure.hex(c2s.sealFrame(frame)));
        Secure.Half s2c = new Secure.Half(keys[1]);
        want = (java.util.List<Object>) doc.get("sealed_frames_companion_to_client");
        assertEquals(want.get(0), Secure.hex(s2c.sealFrame(frame)));
        assertEquals(want.get(1), Secure.hex(s2c.sealFrame(frame)));
    }

    @Test
    public void theCommitmentAndTheNumberCoverTheWholeTranscript() {
        byte[] buddy = point(0x10);
        byte[] comp = point(0x50);
        byte[] n1 = seq(1, 32);
        byte[] n2 = seq(2, 32);
        byte[] ctx = seq(3, 16);
        String s = Secure.sas("p256", buddy, "p256", comp, n1, n2, ctx);
        assertEquals(s, Secure.sas("p256", buddy, "p256", comp, n1, n2, ctx));
        assertFalse(s.equals(Secure.sas("p256", buddy, "p256", comp, n1, n2, seq(4, 16))));
        assertFalse(s.equals(Secure.sas("p256", buddy, "p256", comp, n2, n1, ctx)));
        assertFalse(s.equals(Secure.sas("p256", buddy, "p256", point(0x51), n1, n2, ctx)));
        assertFalse(java.util.Arrays.equals(Secure.commitment("p256", buddy, n1, ctx),
                Secure.commitment("p256", buddy, n2, ctx)));
    }

    @Test
    public void aSealedFrameOpensOnceAndOnlyInOrder() throws Exception {
        byte[] key = seq(1, 32);
        Secure.Half tx = new Secure.Half(key);
        Secure.Half rx = new Secure.Half(key);
        byte[] f1 = tx.sealFrame(new byte[] {0, 0, 0, 3, 1, 'a', 'b'});
        byte[] f2 = tx.sealFrame(new byte[] {0, 0, 0, 3, 1, 'c', 'd'});
        // (the payload without the length and the kind byte)
        byte[] p1 = java.util.Arrays.copyOfRange(f1, 5, f1.length);
        byte[] p2 = java.util.Arrays.copyOfRange(f2, 5, f2.length);
        assertNull("out of order", new Secure.Half(key).open(p2));
        assertArrayEquals(new byte[] {1, 'a', 'b'}, rx.open(p1));
        assertNull("replayed", rx.open(p1));
        Secure.Half rx2 = new Secure.Half(key);
        assertNotNull(rx2.open(p1));
        p2[0] ^= 1;
        assertNull("changed", rx2.open(p2));
    }

    /** A whole secure.begin: buddy's side made here, the phone's by {@link Secure#begin}. */
    @Test
    public void theExchangeBothWaysAndWhatItRefuses() throws Exception {
        final KeyPair phone = p256();
        final KeyPair buddy = p256();
        final byte[] phonePub = Secure.point((ECPublicKey) phone.getPublic());
        final byte[] buddyPub = Secure.point((ECPublicKey) buddy.getPublic());
        Secure.Identity me = new Secure.Identity() {
            @Override
            public String alg() {
                return "p256";
            }

            @Override
            public byte[] publicKey() {
                return phonePub;
            }

            @Override
            public byte[] sign(byte[] m) throws java.security.GeneralSecurityException {
                return SecureTest.sign(phone, m);
            }
        };
        final String[][] pinned = {{"p256", Secure.hex(buddyPub)}};
        Secure.Pins pins = new Secure.Pins() {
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
        String cn = rep("0a", 32);
        String sn = rep("0b", 32);
        Secure.Ephemeral eph = new Secure.Ephemeral();
        byte[] challenge = Secure.random(32);
        byte[] hello = seq(0x70, 32);
        byte[] bmsg = Secure.transcript("buddy", cn, sn, eph.publicPoint, new byte[0], challenge, "p256", buddyPub,
                "p256", phonePub, hello);
        byte[] sig = sign(buddy, bmsg);
        Secure.Begun b = Secure.begin(me, pins, cn, sn, "p256", buddyPub, eph.publicPoint, challenge, sig, hello);
        // buddy checks the phone's signature over the whole transcript and derives the same keys
        byte[] companionEph = Secure.unhex(b.companionEph);
        byte[] cmsg = Secure.transcript("companion", cn, sn, eph.publicPoint, companionEph, challenge, "p256",
                buddyPub, "p256", phonePub, hello);
        assertTrue(Secure.verifyP256(phonePub, cmsg, Secure.unhex(b.signature)));
        byte[][] keys = Secure.derive(eph.agree(companionEph), cmsg);
        assertArrayEquals(keys[0], b.clientToCompanion);
        assertArrayEquals(keys[1], b.companionToClient);
        // another transcript's signature is not this one's
        assertFalse(Secure.verifyP256(phonePub, bmsg, Secure.unhex(b.signature)));
        // a client that is not the pinned buddy
        KeyPair other = p256();
        byte[] otherPub = Secure.point((ECPublicKey) other.getPublic());
        byte[] omsg = Secure.transcript("buddy", cn, sn, eph.publicPoint, new byte[0], challenge, "p256", otherPub,
                "p256", phonePub, hello);
        try {
            Secure.begin(me, pins, cn, sn, "p256", otherPub, eph.publicPoint, challenge, sign(other, omsg), hello);
            fail("another key was taken");
        } catch (Secure.Refused e) {
            assertEquals("unknown_buddy", e.code);
        }
        // the pinned buddy, but a signature over another session's nonces
        try {
            Secure.begin(me, pins, cn, rep("0c", 32), "p256", buddyPub, eph.publicPoint, challenge, sig, hello);
            fail("a replayed signature was taken");
        } catch (Secure.Refused e) {
            assertEquals("auth_failed", e.code);
        }
        // the pinned buddy, but a hello that was edited on the way
        try {
            Secure.begin(me, pins, cn, sn, "p256", buddyPub, eph.publicPoint, challenge, sig, seq(0x71, 32));
            fail("an edited hello was taken");
        } catch (Secure.Refused e) {
            assertEquals("auth_failed", e.code);
        }
        // nothing pinned: nobody
        pinned[0] = null;
        try {
            Secure.begin(me, pins, cn, sn, "p256", buddyPub, eph.publicPoint, challenge, sig, hello);
            fail("taken with nothing pinned");
        } catch (Secure.Refused e) {
            assertEquals("unknown_buddy", e.code);
        }
    }

    @Test
    public void aPointOffTheCurveIsNoKey() {
        assertNull(Secure.p256(new byte[65]));
        byte[] off = new byte[65];
        off[0] = 4;
        java.util.Arrays.fill(off, 1, 65, (byte) 1);
        assertNull(Secure.p256(off));
        assertFalse(Secure.verifyP256(off, new byte[1], new byte[8]));
    }

    private static KeyPair p256() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        return g.generateKeyPair();
    }

    private static byte[] sign(KeyPair k, byte[] m) throws java.security.GeneralSecurityException {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(k.getPrivate());
        s.update(m);
        return s.sign();
    }

    @SuppressWarnings("unused")
    private static final byte[] UNUSED = "".getBytes(StandardCharsets.UTF_8);
}
