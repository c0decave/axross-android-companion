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

    @Test
    public void theSharedVectorIsBuddys() throws Exception {
        byte[] buddy = point(0x10);
        byte[] comp = point(0x50);
        byte[] ceph = point(0x90);
        byte[] keph = point(0xd0);
        byte[] challenge = seq(0x30, 32);
        String cn = rep("0a", 32);
        String sn = rep("0b", 32);
        byte[] ones = new byte[32];
        byte[] twos = new byte[32];
        java.util.Arrays.fill(ones, (byte) 1);
        java.util.Arrays.fill(twos, (byte) 2);
        assertEquals("470 288", Secure.sas("p256", buddy, "p256", comp, ones, twos));
        byte[] bmsg = Secure.transcript("buddy", cn, sn, ceph, new byte[0], challenge, "p256", buddy, "p256", comp);
        byte[] cmsg = Secure.transcript("companion", cn, sn, ceph, keph, challenge, "p256", buddy, "p256", comp);
        assertEquals("300350e8410d68030b01d005bd90fb13fbe3a2a4ebf1164ff5637a2500239b86",
                Secure.hex(Secure.sha256(bmsg)));
        assertEquals("2e36ff733c1e1acc4e2d8eeb72a7d748532cc91fa2f03c30170b270529534918",
                Secure.hex(Secure.sha256(cmsg)));
        byte[] shared = new byte[32];
        for (int i = 0; i < 32; i++) {
            shared[i] = (byte) (0xa0 + i);
        }
        byte[][] keys = Secure.derive(shared, cmsg);
        assertEquals("cf7bbecaf902b5268a80f62a57d5d33a46276c548477775a47e63e1b2b661e92", Secure.hex(keys[0]));
        assertEquals("e50d97487189850e8fda09a731381c0c724ca130c9b016a8419b069dc7d9de7a", Secure.hex(keys[1]));
        Secure.Half h = new Secure.Half(keys[0]);
        byte[] frame = {0, 0, 0, 3, 1, '{', '}'};
        assertEquals("0000001404b7f9bfd59ec2caa4f373785da8ecd056846c71", Secure.hex(h.sealFrame(frame)));
        assertEquals("0000001404f7c2dfb2eadb308d54161b64734ca615e4e557", Secure.hex(h.sealFrame(frame)));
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
                return sign(phone, m);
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
        byte[] bmsg = Secure.transcript("buddy", cn, sn, eph.publicPoint, new byte[0], challenge, "p256", buddyPub,
                "p256", phonePub);
        byte[] sig = sign(buddy, bmsg);
        Secure.Begun b = Secure.begin(me, pins, cn, sn, "p256", buddyPub, eph.publicPoint, challenge, sig);
        // buddy checks the phone's signature over the whole transcript and derives the same keys
        byte[] companionEph = Secure.unhex(b.companionEph);
        byte[] cmsg = Secure.transcript("companion", cn, sn, eph.publicPoint, companionEph, challenge, "p256",
                buddyPub, "p256", phonePub);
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
                "p256", phonePub);
        try {
            Secure.begin(me, pins, cn, sn, "p256", otherPub, eph.publicPoint, challenge, sign(other, omsg));
            fail("another key was taken");
        } catch (Secure.Refused e) {
            assertEquals("unknown_buddy", e.code);
        }
        // the pinned buddy, but a signature over another session's nonces
        try {
            Secure.begin(me, pins, cn, rep("0c", 32), "p256", buddyPub, eph.publicPoint, challenge, sig);
            fail("a replayed signature was taken");
        } catch (Secure.Refused e) {
            assertEquals("auth_failed", e.code);
        }
        // nothing pinned: nobody
        pinned[0] = null;
        try {
            Secure.begin(me, pins, cn, sn, "p256", buddyPub, eph.publicPoint, challenge, sig);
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
