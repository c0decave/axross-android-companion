package io.github.c0decave.axross.companion.protocol;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The authenticated, encrypted channel (docs/PROTOCOL.md, "Authenticated
 * channel"; review net-1 N4 of axross-android-buddy): plain Java so that a
 * JVM test can run it. Everything here has a counterpart in buddy's
 * {@code buddy-companion/src/secure.rs}; {@code protocol/fixtures/secure.json}
 * holds a vector both compute.
 *
 * <ul>
 *   <li>Keys: ECDSA P-256 for both long-term keys (the phone's lives in the
 *       Keystore, {@code SecureIdentity}); raw public keys are the 65-byte
 *       uncompressed point; signatures are DER (what {@code SHA256withECDSA}
 *       makes and checks).
 *   <li>Key exchange: ECDH P-256 with ephemeral keys; the shared secret is
 *       the x coordinate.
 *   <li>Keys: HKDF-SHA256, salt = SHA-256 of the companion's transcript, one
 *       32-byte key per direction ("axross c2s", "axross s2c").
 *   <li>Frames: AES-256-GCM, 12-byte nonce = 4 zero bytes and a u64
 *       big-endian counter per direction, AAD = the kind byte 4.
 * </ul>
 *
 * <p>Nothing here is logged: no key, nonce, signature or number.
 */
public final class Secure {
    private Secure() {
    }

    /** The capability hello lists when the exchange is offered. */
    public static final String CAPABILITY = "auth.key";
    /** Frame kind of a sealed frame. */
    public static final int KIND_SEALED = 0x04;

    private static final String LABEL = "axross-companion-ake-1";
    private static final String SAS_LABEL = "axross-companion-sas-2";
    private static final String COMMIT_LABEL = "axross-companion-commit-1";
    private static final SecureRandom RANDOM = new SecureRandom();

    // -- bytes ------------------------------------------------------------------------------

    public static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        }
        return sb.toString();
    }

    /** Lowercase hex to bytes, or null for anything else. */
    public static byte[] unhex(String s) {
        if (s == null || (s.length() & 1) != 0) {
            return null;
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = digit(s.charAt(2 * i));
            int lo = digit(s.charAt(2 * i + 1));
            if (hi < 0 || lo < 0) {
                return null;
            }
            out[i] = (byte) (hi << 4 | lo);
        }
        return out;
    }

    private static int digit(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        return -1;
    }

    public static byte[] random(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    public static boolean same(byte[] a, byte[] b) {
        return MessageDigest.isEqual(a, b);
    }

    // -- keys -------------------------------------------------------------------------------

    private static ECParameterSpec curve() throws GeneralSecurityException {
        AlgorithmParameters p = AlgorithmParameters.getInstance("EC");
        p.init(new ECGenParameterSpec("secp256r1"));
        return p.getParameterSpec(ECParameterSpec.class);
    }

    /** A P-256 public key from its 65-byte uncompressed point; null when it is not one. */
    public static PublicKey p256(byte[] point) {
        if (point == null || point.length != 65 || point[0] != 4) {
            return null;
        }
        try {
            BigInteger x = new BigInteger(1, java.util.Arrays.copyOfRange(point, 1, 33));
            BigInteger y = new BigInteger(1, java.util.Arrays.copyOfRange(point, 33, 65));
            ECParameterSpec spec = curve();
            // (not every provider checks: a point off the curve must never reach the key agreement)
            BigInteger prime = ((java.security.spec.ECFieldFp) spec.getCurve().getField()).getP();
            if (x.compareTo(prime) >= 0 || y.compareTo(prime) >= 0
                    || !y.multiply(y).mod(prime).equals(
                            x.multiply(x).add(spec.getCurve().getA()).multiply(x).add(spec.getCurve().getB()).mod(prime))) {
                return null;
            }
            return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), spec));
        } catch (GeneralSecurityException | RuntimeException e) {
            return null;
        }
    }

    /** The 65-byte uncompressed point of an EC public key. */
    public static byte[] point(ECPublicKey k) {
        byte[] out = new byte[65];
        out[0] = 4;
        copyPadded(k.getW().getAffineX(), out, 1);
        copyPadded(k.getW().getAffineY(), out, 33);
        return out;
    }

    private static void copyPadded(BigInteger v, byte[] out, int at) {
        byte[] b = v.toByteArray();
        int skip = b.length > 32 ? b.length - 32 : 0;
        int len = b.length - skip;
        System.arraycopy(b, skip, out, at + 32 - len, len);
    }

    /** ECDSA P-256 with SHA-256, a DER signature, against a 65-byte point. */
    public static boolean verifyP256(byte[] point, byte[] message, byte[] signature) {
        PublicKey k = p256(point);
        if (k == null || signature == null) {
            return false;
        }
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(k);
            s.update(message);
            return s.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    /** The first 12 hex characters of the key's SHA-256: what a screen shows to tell keys apart. */
    public static String fingerprint(byte[] key) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(key)).substring(0, 12);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The fingerprint in groups of four ("3f2a 91bc 07de"): what the pairing screen and the relay's notice show. */
    public static String fingerprintGrouped(byte[] key) {
        return group(fingerprint(key));
    }

    /** {@code hex} in groups of four, separated by a space. */
    public static String group(String hex) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < hex.length(); i += 4) {
            if (i > 0) {
                b.append(' ');
            }
            b.append(hex, i, Math.min(hex.length(), i + 4));
        }
        return b.toString();
    }

    // -- the pairing number -----------------------------------------------------------------

    /**
     * What the computer commits to before it reveals its nonce (review net-2
     * R1): SHA-256 over its key, the nonce and the session's context (the two
     * handshake nonces, as text).
     */
    public static byte[] commitment(String buddyAlg, byte[] buddy, byte[] nonce, byte[] context) {
        return sha256(parts(COMMIT_LABEL.getBytes(StandardCharsets.UTF_8), buddyAlg.getBytes(StandardCharsets.UTF_8),
                buddy, nonce, context));
    }

    /**
     * Six digits "123 456" from the whole pairing transcript: both keys, both
     * nonces, the session's context and the computer's commitment.
     */
    public static String sas(String buddyAlg, byte[] buddy, String companionAlg, byte[] companion,
            byte[] buddyNonce, byte[] companionNonce, byte[] context) {
        byte[] m = parts(SAS_LABEL.getBytes(StandardCharsets.UTF_8), buddyAlg.getBytes(StandardCharsets.UTF_8), buddy,
                companionAlg.getBytes(StandardCharsets.UTF_8), companion, buddyNonce, companionNonce, context,
                commitment(buddyAlg, buddy, buddyNonce, context));
        long n = (ByteBuffer.wrap(sha256(m), 0, 4).getInt() & 0xffffffffL) % 1_000_000L;
        return String.format(java.util.Locale.ROOT, "%03d %03d", n / 1000, n % 1000);
    }

    // -- the transcript ---------------------------------------------------------------------

    /**
     * What both sides sign. {@code role}: "buddy" (the companion's ephemeral
     * key is empty then) or "companion". Nonces are the handshake's 64-char
     * hex strings as their UTF-8 bytes. {@code helloHash}: SHA-256 of the
     * hello answer as it was sent (review net-2 R3): a relay that edits the
     * hello changes it.
     */
    public static byte[] transcript(String role, String clientNonce, String companionNonce, byte[] clientEph,
            byte[] companionEph, byte[] challenge, String buddyAlg, byte[] buddy, String companionAlg,
            byte[] companion, byte[] helloHash) {
        return parts(LABEL.getBytes(StandardCharsets.UTF_8), role.getBytes(StandardCharsets.UTF_8),
                clientNonce.getBytes(StandardCharsets.UTF_8), companionNonce.getBytes(StandardCharsets.UTF_8),
                clientEph, companionEph, challenge, buddyAlg.getBytes(StandardCharsets.UTF_8), buddy,
                companionAlg.getBytes(StandardCharsets.UTF_8), companion, helloHash);
    }

    private static byte[] parts(byte[]... ps) {
        int n = 0;
        for (byte[] p : ps) {
            n += 4 + p.length;
        }
        ByteBuffer b = ByteBuffer.allocate(n);
        for (byte[] p : ps) {
            b.putInt(p.length);
            b.put(p);
        }
        return b.array();
    }

    static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // -- the exchange -----------------------------------------------------------------------

    /** An ephemeral ECDH P-256 key. */
    public static final class Ephemeral {
        private final KeyPair pair;
        public final byte[] publicPoint;

        public Ephemeral() throws GeneralSecurityException {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
            pair = g.generateKeyPair();
            publicPoint = point((ECPublicKey) pair.getPublic());
        }

        /** The shared secret (the x coordinate), or null when the peer's point is not on the curve. */
        public byte[] agree(byte[] peerPoint) {
            PublicKey k = p256(peerPoint);
            if (k == null) {
                return null;
            }
            try {
                KeyAgreement ka = KeyAgreement.getInstance("ECDH");
                ka.init(pair.getPrivate());
                ka.doPhase(k, true);
                return ka.generateSecret();
            } catch (GeneralSecurityException e) {
                return null;
            }
        }
    }

    /** The two directions' keys: {client to companion, companion to client}. */
    public static byte[][] derive(byte[] shared, byte[] companionMessage) throws GeneralSecurityException {
        byte[] prk = hmac(sha256(companionMessage), shared);
        return new byte[][] {expand(prk, "axross c2s"), expand(prk, "axross s2c")};
    }

    private static byte[] expand(byte[] prk, String info) throws GeneralSecurityException {
        byte[] i = info.getBytes(StandardCharsets.UTF_8);
        byte[] in = new byte[i.length + 1];
        System.arraycopy(i, 0, in, 0, i.length);
        in[i.length] = 1;
        return hmac(prk, in);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data);
    }

    // -- sealed frames ----------------------------------------------------------------------

    /** One direction of the sealed channel: a key and a counter. */
    public static final class Half {
        private final SecretKeySpec key;
        private long counter;

        public Half(byte[] key) {
            this.key = new SecretKeySpec(key, "AES");
        }

        private byte[] nonce() {
            if (counter < 0) {
                throw new IllegalStateException("the counter is used up");
            }
            byte[] n = new byte[12];
            ByteBuffer.wrap(n).putInt(0).putLong(counter);
            counter++;
            return n;
        }

        /** A whole frame ({@code length | kind | payload}) as the sealed frame that goes on the wire. */
        public synchronized byte[] sealFrame(byte[] frame) throws GeneralSecurityException {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce()));
            c.updateAAD(new byte[] {KIND_SEALED});
            byte[] sealed = c.doFinal(frame, 4, frame.length - 4);
            byte[] out = new byte[5 + sealed.length];
            ByteBuffer.wrap(out).putInt(sealed.length + 1).put((byte) KIND_SEALED).put(sealed);
            return out;
        }

        /** The inner frame ({@code kind | payload}) of a sealed payload; null when it does not authenticate. */
        public synchronized byte[] open(byte[] sealed) {
            try {
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, nonce()));
                c.updateAAD(new byte[] {KIND_SEALED});
                return c.doFinal(sealed);
            } catch (GeneralSecurityException e) {
                return null;
            }
        }
    }

    // -- the phone's side -------------------------------------------------------------------

    /** The phone's long-term key: in the Keystore on a phone, in memory in a test. */
    public interface Identity {
        /** "p256" (or "ed25519" where the phone's Keystore has it). */
        String alg();

        /** The raw public key (65 bytes for p256). */
        byte[] publicKey();

        /** A signature (DER for p256) over the message. */
        byte[] sign(byte[] message) throws GeneralSecurityException;
    }

    /** What the phone keeps of its pairing: the buddy key it pinned. */
    public interface Pins {
        /** The pinned buddy key's alg and point, or null. */
        String[] buddy();

        void pin(String alg, byte[] key);

        void forget();
    }

    /** What an answer to {@code secure.begin} comes to. */
    public static final class Begun {
        public final String companionEph;
        public final String signature;
        public final byte[] clientToCompanion;
        public final byte[] companionToClient;

        Begun(String companionEph, String signature, byte[] c2s, byte[] s2c) {
            this.companionEph = companionEph;
            this.signature = signature;
            this.clientToCompanion = c2s;
            this.companionToClient = s2c;
        }
    }

    /** {@code secure.begin} refused: the code of the error to answer with. */
    public static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;
        public final String code;

        public Refused(String code) {
            super(code);
            this.code = code;
        }
    }

    /**
     * The phone's half of {@code secure.begin}: checks that the client is the
     * buddy this phone pinned and signed this session's transcript, then
     * answers with an ephemeral key and the phone's own signature over the
     * whole transcript, and the two keys.
     *
     * @throws Refused {@code unknown_buddy} (nothing pinned, or another key) or {@code auth_failed}
     */
    public static Begun begin(Identity me, Pins pins, String clientNonce, String companionNonce, String buddyAlg,
            byte[] buddyKey, byte[] clientEph, byte[] challenge, byte[] buddySignature, byte[] helloHash)
            throws Refused, GeneralSecurityException {
        String[] pinned = pins.buddy();
        // (only the key pinned at pairing: a token, which crosses a plaintext
        // adb in the clear, is not enough)
        if (pinned == null || !pinned[0].equals(buddyAlg) || !same(unhex(pinned[1]), buddyKey)) {
            throw new Refused("unknown_buddy");
        }
        if (!"p256".equals(buddyAlg) || clientEph == null || clientEph.length != 65 || challenge == null
                || challenge.length != 32) {
            throw new Refused("auth_failed");
        }
        byte[] mine = me.publicKey();
        byte[] bmsg = transcript("buddy", clientNonce, companionNonce, clientEph, new byte[0], challenge, buddyAlg,
                buddyKey, me.alg(), mine, helloHash);
        if (!verifyP256(buddyKey, bmsg, buddySignature)) {
            throw new Refused("auth_failed");
        }
        Ephemeral eph = new Ephemeral();
        byte[] shared = eph.agree(clientEph);
        if (shared == null) {
            throw new Refused("auth_failed");
        }
        byte[] cmsg = transcript("companion", clientNonce, companionNonce, clientEph, eph.publicPoint, challenge,
                buddyAlg, buddyKey, me.alg(), mine, helloHash);
        byte[][] keys = derive(shared, cmsg);
        return new Begun(hex(eph.publicPoint), hex(me.sign(cmsg)), keys[0], keys[1]);
    }
}
