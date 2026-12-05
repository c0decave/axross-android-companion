package io.github.c0decave.axross.companion.protocol;

import java.util.regex.Pattern;

/**
 * Buddy 0.2.0 privacy review I2: one-time codes are not kept in the chat
 * copy ({@link ChatStore}). Android 15 and later mark such notifications
 * themselves ({@code NotificationListenerService.Ranking#hasSensitiveContent},
 * checked in ChatCopy); below that, a message is taken for a one-time code
 * by this heuristic and not kept.
 *
 * <p>The rule (deliberately narrow, plain Java, JVM-tested): the text has
 * BOTH
 * <ul>
 *   <li>a code: 4 to 8 digits standing alone (no digit right before or
 *       after them), or two groups of 3 or 4 digits joined by one space or
 *       dash ("123 456", "123-456"); and
 *   <li>a word that names one, case-insensitive: "code" (also at the end
 *       of a compound, "Bestätigungscode", "passcode") or "codes", OTP, PIN,
 *       TAN (mTAN, smsTAN, pushTAN, iTAN), 2FA, MFA, a word starting with "verif" (verification, verify,
 *       Verifizierung), "password", "Passwort", "Kennwort" (these three
 *       also inside a compound), "one-time", "einmal…" (Einmalcode,
 *       Einmalpasswort), "Bestätigung…", "código", "codice", "mot de
 *       passe".
 * </ul>
 * A plain number ("see you at 1830", a phone number) is kept, and so is
 * "PIN" or "code" without a number. When in doubt it errs on the side of
 * not keeping: "postcode 10115" or "the code review at 1400" are not kept.
 */
public final class OneTimeCodes {
    // (ASCII digits and no UNICODE_CHARACTER_CLASS: the same on the JVM and
    // on Android, whose regex engine does not take that flag)
    private static final Pattern DIGITS = Pattern.compile(
            "(?<![0-9])(?:[0-9]{4,8}|[0-9]{3,4}[ -][0-9]{3,4})(?![0-9])");

    private static final Pattern WORD = Pattern.compile(
            "(?:codes?\\b|\\b(?:otp|pin|(?:m|sms|push|i)?tan|2fa|mfa)\\b|\\bv[e\\u00e9]rif|password|passwort|kennwort"
                    + "|\\bone[- ]?time\\b|\\beinmal|\\bbest[a\\u00e4]tigung|\\bc[o\\u00f3]digo|\\bcodice\\b"
                    + "|\\bmot de passe\\b)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private OneTimeCodes() {
    }

    /** Whether the text looks like a message carrying a one-time code (the rule above). */
    public static boolean looksLikeOne(CharSequence text) {
        if (text == null || text.length() == 0) {
            return false;
        }
        return DIGITS.matcher(text).find() && WORD.matcher(text).find();
    }
}
