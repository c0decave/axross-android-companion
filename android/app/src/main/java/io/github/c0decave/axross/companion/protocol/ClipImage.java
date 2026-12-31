package io.github.c0decave.axross.companion.protocol;

import java.util.regex.Pattern;

/**
 * clipboard.set_image (capability clipboard.image): the picture the
 * computer sends for the phone's clipboard - its parts joined and checked,
 * and the name it is served under. Plain Java, JVM-tested.
 */
public final class ClipImage {
    /** The largest picture, in either direction. */
    public static final int MAX_BYTES = 20 * 1024 * 1024;
    public static final int MAX_PARTS = 3;

    private static final Pattern NAME = Pattern.compile("[0-9a-f]{32}\\.(png|jpg|gif|webp)");

    private ClipImage() {
    }

    public static String extension(String mime) {
        switch (mime) {
            case "image/png":
                return "png";
            case "image/jpeg":
                return "jpg";
            case "image/gif":
                return "gif";
            case "image/webp":
                return "webp";
            default:
                return null;
        }
    }

    public static String name(String hex, String mime) {
        return hex + "." + extension(mime);
    }

    /** The type of a served name (null: not a name of ours). */
    public static String mimeOf(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            return null;
        }
        String ext = name.substring(name.indexOf('.') + 1);
        return "jpg".equals(ext) ? "image/jpeg" : "image/" + ext;
    }

    /** The parts as one picture, which must begin as its type does. */
    public static byte[] join(byte[][] parts, String mime) throws RequestException {
        int size = 0;
        for (byte[] p : parts) {
            size += p.length;
        }
        byte[] out = new byte[size];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        if (!matches(out, mime)) {
            throw RequestException.bad("mime", "the picture is not of this type");
        }
        return out;
    }

    private static boolean matches(byte[] b, String mime) {
        switch (mime) {
            case "image/png":
                return at(b, 0, 0x89, 'P', 'N', 'G', 13, 10, 26, 10);
            case "image/jpeg":
                return at(b, 0, 0xff, 0xd8, 0xff);
            case "image/gif":
                return at(b, 0, 'G', 'I', 'F', '8');
            case "image/webp":
                return at(b, 0, 'R', 'I', 'F', 'F') && at(b, 8, 'W', 'E', 'B', 'P');
            default:
                return false;
        }
    }

    private static boolean at(byte[] b, int off, int... magic) {
        if (b.length < off + magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if (b[off + i] != (byte) magic[i]) {
                return false;
            }
        }
        return true;
    }
}
