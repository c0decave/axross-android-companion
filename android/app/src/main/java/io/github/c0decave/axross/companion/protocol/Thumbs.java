package io.github.c0decave.axross.companion.protocol;

/**
 * Revision 5, companion 0.3.1: {@code mms.thumbnail} - an MMS picture made
 * small on the phone, so a client shows it in a conversation without
 * fetching the whole part ({@code mms.part_data}). Plain Java: the sizes
 * are worked out here (JVM tests), the decode and encode are Android's.
 */
public final class Thumbs {
    private Thumbs() {}

    /** The longest side asked for: at least, at most, and by default. */
    public static final int MIN_SIDE = 64;
    public static final int MAX_SIDE = 1024;
    public static final int DEFAULT_SIDE = 320;
    /** The largest part decoded for a thumbnail (a larger one: too_large). */
    public static final int MAX_SOURCE_BYTES = 24 * 1024 * 1024;
    /** The largest picture decoded, in pixels per side after sampling. */
    public static final int MAX_DECODED_SIDE = 4096;
    /** The JPEG quality of a thumbnail. */
    public static final int QUALITY = 82;

    /**
     * The size a picture of {@code w} x {@code h} is drawn at so its longest
     * side is at most {@code maxSide} - never larger than it is, never a
     * side below 1, the aspect kept. {@code {0, 0}} for a picture with no
     * size.
     */
    public static int[] fit(int w, int h, int maxSide) {
        if (w <= 0 || h <= 0 || maxSide <= 0) {
            return new int[] {0, 0};
        }
        int longest = Math.max(w, h);
        if (longest <= maxSide) {
            return new int[] {w, h};
        }
        double k = (double) maxSide / longest;
        int nw = Math.max(1, (int) Math.round(w * k));
        int nh = Math.max(1, (int) Math.round(h * k));
        return new int[] {Math.min(nw, maxSide), Math.min(nh, maxSide)};
    }

    /**
     * The power of two BitmapFactory's inSampleSize takes so the decoded
     * picture is still at least {@code maxSide} on its longest side (then
     * scaled down exactly) - and never more than {@link #MAX_DECODED_SIDE}.
     */
    public static int sampleSize(int w, int h, int maxSide) {
        if (w <= 0 || h <= 0 || maxSide <= 0) {
            return 1;
        }
        int longest = Math.max(w, h);
        int s = 1;
        while (longest / (s * 2) >= maxSide && s < (1 << 12)) {
            s *= 2;
        }
        while (longest / s > MAX_DECODED_SIDE && s < (1 << 12)) {
            s *= 2;
        }
        return s;
    }

    /** Whether a part's type is a picture a thumbnail can be made of. */
    public static boolean picture(String mime) {
        if (mime == null) {
            return false;
        }
        String m = mime.toLowerCase(java.util.Locale.ROOT);
        return m.equals("image/jpeg") || m.equals("image/jpg") || m.equals("image/png")
                || m.equals("image/gif") || m.equals("image/webp") || m.equals("image/bmp")
                || m.equals("image/heic") || m.equals("image/heif");
    }

    /**
     * Revision 5, companion 0.3.1: {@code thread.open} - the conversation's
     * address for the default SMS app (ACTION_VIEW), the same URI every SMS
     * app of AOSP's lineage answers.
     */
    public static String conversationUri(long threadId) {
        return "content://mms-sms/conversations/" + threadId;
    }
}
