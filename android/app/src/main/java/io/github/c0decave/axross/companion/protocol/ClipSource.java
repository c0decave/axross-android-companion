package io.github.c0decave.axross.companion.protocol;

import java.util.Locale;

/**
 * clipboard.get: the content providers a clip's URI is never opened from
 * (ClipboardRead) - the phone's messages, contacts and call log, which the
 * companion may read itself, and the companion's own. Any app can put a
 * clip with any URI on the clipboard; opened with the companion's
 * permissions it would hand that data over as "a picture". The authority
 * is compared without a user prefix ({@code 0@sms} is the provider
 * {@code sms} of user 0 to Android) and without regard to case. Plain
 * Java, JVM-tested.
 */
public final class ClipSource {
    private ClipSource() {
    }

    /** Whether a clip's URI with this authority is refused (null: refused). */
    public static boolean refused(String authority) {
        if (authority == null) {
            return true;
        }
        String a = authority.substring(authority.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
        if (a.isEmpty()) {
            return true;
        }
        // the one provider of the companion's that serves the picture the computer sent
        // (ClipImageProvider): reading it back is reading the computer's own picture
        if (a.equals("io.github.c0decave.axross.companion.clipimage")
                || a.equals("io.github.c0decave.axross.companion.debug.clipimage")) {
            return false;
        }
        return a.startsWith("io.github.c0decave.axross.companion")
                || a.equals("sms") || a.equals("mms") || a.equals("mms-sms") || a.equals("mms-sms-v2")
                || a.equals("sms-changes") || a.equals("rcs")
                || a.equals("com.android.contacts") || a.equals("contacts")
                || a.equals("call_log") || a.equals("call_log_shadow") || a.equals("icc")
                || a.startsWith("telephony") || a.startsWith("com.android.voicemail") || a.equals("voicemail");
    }
}
