package io.github.c0decave.axross.companion;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import io.github.c0decave.axross.companion.protocol.Pairing;
import io.github.c0decave.axross.companion.relay.ConsentRules;
import io.github.c0decave.axross.companion.protocol.Secure;
import io.github.c0decave.axross.companion.protocol.Session;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;

/**
 * The authenticated channel's Android side (docs/PROTOCOL.md, "Authenticated
 * channel"; review net-1 N4 of axross-android-buddy): this phone's key in the
 * Keystore, the computer's key it pinned (a public key, in a private
 * preferences file), and the pairing's question on the phone's screen.
 *
 * <p>UNCOMPILED AND UNTESTED ON A PHONE: written beside the JVM-tested
 * {@link Secure} and {@link Pairing}; the Android calls here (Keystore,
 * notification, activity) have to be built and tried.
 */
final class SecureGlue {
    private static final String ALIAS = "axross-companion-identity";
    private static final String PREFS = "buddy-pin";
    private static final String KEY_ALG = "alg";
    private static final String KEY_PUB = "pub";

    private static volatile Pairing pairing;
    private static volatile String shownSas;
    private static volatile String shownFingerprint;

    private SecureGlue() {
    }

    /** Called when the service starts: offers the exchange if the Keystore gives a key. */
    static void install(final Context context) {
        final Context app = context.getApplicationContext();
        Secure.Identity id;
        try {
            id = identity();
        } catch (GeneralSecurityException | RuntimeException e) {
            L.w("no key for the authenticated channel", e);
            return;
        }
        final Secure.Pins pins = new Secure.Pins() {
            @Override
            public String[] buddy() {
                SharedPreferences p = prefs(app);
                String alg = p.getString(KEY_ALG, null);
                String pub = p.getString(KEY_PUB, null);
                return alg == null || pub == null ? null : new String[] {alg, pub};
            }

            @Override
            public void pin(String alg, byte[] key) {
                prefs(app).edit().putString(KEY_ALG, alg).putString(KEY_PUB, Secure.hex(key)).apply();
                L.i("the computer's key was pinned");
            }

            @Override
            public void forget() {
                prefs(app).edit().clear().apply();
                L.i("the computer's key was forgotten");
                afterForget(app);
            }
        };
        Pairing.Ui ui = new Pairing.Ui() {
            @Override
            public void ask(String sas, String fingerprint) {
                shownSas = sas;
                shownFingerprint = Secure.group(fingerprint);
                Notes.pairQuestion(app);
            }

            @Override
            public void clear() {
                shownSas = null;
                shownFingerprint = null;
                Notes.cancelPairQuestion(app);
            }
        };
        Pairing p = new Pairing(pins, ui, android.os.SystemClock::elapsedRealtime);
        pairing = p;
        Session.install(id, pins, p);
    }

    static Pairing pairing() {
        return pairing;
    }

    /** The number the pairing waits on, or null. */
    static String sas() {
        return shownSas;
    }

    static String fingerprint() {
        return shownFingerprint;
    }

    /** Whether a computer's key is pinned. */
    static boolean pinned(Context c) {
        return prefs(c.getApplicationContext()).getString(KEY_PUB, null) != null;
    }

    static void forget(Context c) {
        prefs(c.getApplicationContext()).edit().clear().apply();
        afterForget(c);
    }

    /**
     * No computer is paired any more. The relay switch goes off with it (the consent was for that computer: it
     * never carries over to the next one), and every session sealed with the forgotten key ends at once, the
     * relays with the reason {@code forgotten}.
     */
    private static void afterForget(Context c) {
        // (the switch first, without its own "switched_off" ending: the computer is told "forgotten"; the order and
        // the reasons are ConsentRules', which a JVM test runs)
        ConsentRules.afterForget(OptIns.relaySwitch(c.getApplicationContext()), new ConsentRules.Sessions() {
            @Override
            public void closeSealed(String why) {
                CompanionService cs = CompanionService.get();
                if (cs != null) {
                    cs.pairingForgotten();
                }
            }
        });
    }

    /**
     * The paired computer as the phone can name it: the phone knows no host name (only the key it pinned), so
     * the first 12 hex digits of that key's SHA-256, in groups of four as the pairing screen shows them.
     */
    static String computerLabel(Context c) {
        String pub = prefs(c.getApplicationContext()).getString(KEY_PUB, null);
        byte[] key = pub == null ? null : Secure.unhex(pub);
        return key == null ? c.getString(R.string.computer_unknown)
                : c.getString(R.string.computer_key, Secure.fingerprintGrouped(key));
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * The phone's key: ECDSA P-256 in the Android Keystore (StrongBox where
     * the phone has it), made on first use. It never leaves the Keystore;
     * this class only asks it to sign.
     */
    private static Secure.Identity identity() throws GeneralSecurityException {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (!ks.containsAlias(ALIAS)) {
                generate(true);
            }
        } catch (java.io.IOException e) {
            throw new GeneralSecurityException(e);
        }
        return new Secure.Identity() {
            @Override
            public String alg() {
                return "p256";
            }

            @Override
            public byte[] publicKey() {
                try {
                    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                    ks.load(null);
                    Certificate c = ks.getCertificate(ALIAS);
                    return Secure.point((ECPublicKey) c.getPublicKey());
                } catch (java.io.IOException | GeneralSecurityException e) {
                    throw new IllegalStateException("the Keystore's key", e);
                }
            }

            @Override
            public byte[] sign(byte[] message) throws GeneralSecurityException {
                try {
                    KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                    ks.load(null);
                    PrivateKey k = (PrivateKey) ks.getKey(ALIAS, null);
                    Signature s = Signature.getInstance("SHA256withECDSA");
                    s.initSign(k);
                    s.update(message);
                    return s.sign();
                } catch (java.io.IOException e) {
                    throw new GeneralSecurityException(e);
                }
            }
        };
    }

    private static void generate(boolean strongBox) throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256);
        if (strongBox && Build.VERSION.SDK_INT >= 28) {
            b.setIsStrongBoxBacked(true);
        }
        try {
            g.initialize(b.build());
            g.generateKeyPair();
        } catch (GeneralSecurityException | RuntimeException e) {
            if (strongBox) {
                // (no StrongBox on this phone: the Keystore's own)
                generate(false);
                return;
            }
            throw e instanceof GeneralSecurityException ? (GeneralSecurityException) e
                    : new GeneralSecurityException(e);
        }
    }
}
