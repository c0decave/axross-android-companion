package io.github.c0decave.axross.companion.protocol;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * An MMS part's {@code chset} (an IANA MIBenum, as Android's
 * CharacterSets has them) as a Java charset (review CM-L4: a text part
 * stored in a file was read as UTF-8 whatever its charset).
 */
public final class Charsets {
    private Charsets() {
    }

    /** The charset of a MIBenum; UTF-8 when unknown, absent or unsupported. */
    public static Charset of(long mib) {
        String name;
        switch ((int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, mib))) {
            case 3:
                return StandardCharsets.US_ASCII;
            case 4:
                return StandardCharsets.ISO_8859_1;
            case 106:
                return StandardCharsets.UTF_8;
            case 1000:
                // (UCS-2: the BMP of UTF-16, big-endian without a mark)
            case 1013:
                return StandardCharsets.UTF_16BE;
            case 1014:
                return StandardCharsets.UTF_16LE;
            case 1015:
                return StandardCharsets.UTF_16;
            case 17:
                name = "Shift_JIS";
                break;
            case 2025:
                name = "GB2312";
                break;
            case 2026:
                name = "Big5";
                break;
            default:
                return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(name);
        } catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }
}
