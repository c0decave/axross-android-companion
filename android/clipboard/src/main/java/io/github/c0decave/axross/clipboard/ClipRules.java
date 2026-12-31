package io.github.c0decave.axross.clipboard;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * What of a clip is taken (docs/ADB-CLIPBOARD.md, "Limits and security").
 * The shell may read more than any app, and any app can put any address on
 * the clipboard: the private providers are never opened (the list of the
 * companion's ClipSource). Pure Java.
 */
final class ClipRules {
    static final int MAX_TEXT_BYTES = 1 << 20;
    static final int MAX_IMAGE_BYTES = 20 << 20;
    /** A set text's limits: Android's binder transaction carries not much more. */
    static final int MAX_SET_UNITS = 100_000;
    static final int MAX_SET_BYTES = 400_000;

    private static final String COMPANION = "io.github.c0decave.axross.companion";

    static boolean refused(String authority) {
        if (authority == null) {
            return true;
        }
        String a = authority.substring(authority.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
        // the companion's one provider that serves the picture the computer sent
        if (a.equals(COMPANION + ".clipimage") || a.equals(COMPANION + ".debug.clipimage")) {
            return false;
        }
        return a.isEmpty() || a.startsWith(COMPANION)
                || a.equals("sms") || a.equals("mms") || a.equals("mms-sms") || a.equals("mms-sms-v2")
                || a.equals("sms-changes") || a.equals("rcs")
                || a.equals("com.android.contacts") || a.equals("contacts")
                || a.equals("call_log") || a.equals("call_log_shadow") || a.equals("icc")
                || a.startsWith("telephony") || a.startsWith("com.android.voicemail") || a.equals("voicemail");
    }

    /** The picture type its first bytes say (null: not one taken). */
    static String sniff(byte[] b) {
        if (starts(b, 0, "\u0089PNG\r\n\u001a\n")) {
            return "image/png";
        }
        if (starts(b, 0, "\u00ff\u00d8\u00ff")) {
            return "image/jpeg";
        }
        if (starts(b, 0, "GIF87a") || starts(b, 0, "GIF89a")) {
            return "image/gif";
        }
        if (starts(b, 0, "RIFF") && starts(b, 8, "WEBP")) {
            return "image/webp";
        }
        return null;
    }

    private static boolean starts(byte[] b, int at, String magic) {
        byte[] m = magic.getBytes(StandardCharsets.ISO_8859_1);
        if (b.length < at + m.length) {
            return false;
        }
        for (int i = 0; i < m.length; i++) {
            if (b[at + i] != m[i]) {
                return false;
            }
        }
        return true;
    }

    /** What else the clip holds that is not sent. */
    static String also(boolean html, boolean uri, int items) {
        StringBuilder s = new StringBuilder();
        if (html) {
            s.append(",html");
        }
        if (uri) {
            s.append(",uri");
        }
        if (items > 1) {
            s.append(",more");
        }
        return s.length() == 0 ? "-" : s.substring(1);
    }

    static boolean textFits(String s) {
        return s.length() <= MAX_SET_UNITS;
    }

    private ClipRules() {
    }
}
