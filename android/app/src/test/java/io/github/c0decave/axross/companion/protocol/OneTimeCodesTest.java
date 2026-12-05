package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Buddy 0.2.0 privacy review I2: one-time codes are not kept in the chat copy (below Android 15). */
public class OneTimeCodesTest {
    @Test
    public void oneTimeCodesAreRecognised() {
        String[] codes = {
            "Your verification code is 482913.",
            "G-482913 is your Google verification code.",
            "Your OTP: 4829",
            "Use 123-456 to sign in. This code expires in 10 minutes.",
            "123 456 is your one-time password",
            "Dein Bestätigungscode lautet 482913",
            "BESTÄTIGUNGSCODE: 48291337",
            "Ihre mTAN: 734912",
            "Your PIN is 0000",
            "Einmalpasswort 9876",
            "Tu código de verificación es 554433",
            "Votre mot de passe temporaire: 77881",
            "Il tuo codice è 33445",
            "Verify with 5566",
        };
        for (String c : codes) {
            assertTrue(c, OneTimeCodes.looksLikeOne(c));
        }
    }

    @Test
    public void ordinaryMessagesAreKept() {
        String[] kept = {
            "See you at 1830",
            "Call me on 0171 2345678",
            "What is the code for the wifi?",
            "Ich bin um 9 da",
            "pinned the 2024 photos",
            "Spinach costs 1234 cents, important instant tantrum",
            "The 123 bus at 14:30",
            "A 9-digit number 123456789 is not a code, nor is a 3-digit one 123",
            "",
        };
        for (String k : kept) {
            assertFalse(k, OneTimeCodes.looksLikeOne(k));
        }
        assertFalse(OneTimeCodes.looksLikeOne(null));
    }
}
