package io.github.c0decave.axross.display;

/**
 * The command line (docs/ADB-DISPLAY.md, "Start"):
 *
 * <pre>
 * version=&lt;v&gt; [cleanup=/data/local/tmp/axross-adb-display-&lt;16 hex&gt;.jar]
 *     [apk_sha256=&lt;64 hex&gt;]
 * </pre>
 *
 * {@code apk_sha256}: run from the companion's APK (docs/HELPERS-IN-APK.md),
 * the APK's SHA-256 the computer checked - the helper checks it again right
 * before it starts its guard from the APK.
 *
 * Pure Java (unit-tested on the JVM). Anything else is refused with one
 * {@code ERROR} line - the computer reads it and says why.
 */
final class Args {
    /** The protocol of the lines on stdin and stdout. */
    static final int PROTOCOL = 1;
    /** The oldest Android the helper runs on (8.0, as the companion). */
    static final int MIN_SDK = 26;

    /** Why the arguments were refused: the line to print. */
    static final class Invalid extends Exception {
        private static final long serialVersionUID = 1L;
        final String line;

        Invalid(String line) {
            super(line);
            this.line = line;
        }
    }

    final String version;
    /** The jar to delete once started (null: none). */
    final String cleanup;
    /** The companion APK's SHA-256 (64 lowercase hex) to check before the guard starts (null: none). */
    final String apkSha256;

    private Args(String version, String cleanup, String apkSha256) {
        this.version = version;
        this.cleanup = cleanup;
        this.apkSha256 = apkSha256;
    }

    static Args parse(String[] argv, String mine) throws Invalid {
        String version = null;
        String cleanup = null;
        String apkSha256 = null;
        for (String a : argv) {
            int eq = a.indexOf('=');
            if (eq <= 0) {
                throw new Invalid("ERROR args");
            }
            String k = a.substring(0, eq);
            String v = a.substring(eq + 1);
            switch (k) {
                case "version":
                    if (version != null) {
                        throw new Invalid("ERROR args");
                    }
                    version = v;
                    break;
                case "cleanup":
                    if (cleanup != null || !isJarPath(v)) {
                        throw new Invalid("ERROR args");
                    }
                    cleanup = v;
                    break;
                case "apk_sha256":
                    if (apkSha256 != null || !isSha256(v)) {
                        throw new Invalid("ERROR args");
                    }
                    apkSha256 = v;
                    break;
                default:
                    throw new Invalid("ERROR args");
            }
        }
        if (version == null) {
            throw new Invalid("ERROR args");
        }
        if (!version.equals(mine)) {
            // (the computer pushed the jar it pinned: another version is a mix-up)
            throw new Invalid("ERROR version " + mine);
        }
        return new Args(version, cleanup, apkSha256);
    }

    /** 64 lowercase hex digits. */
    static boolean isSha256(String v) {
        if (v.length() != 64) {
            return false;
        }
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    /** A file's SHA-256 as 64 lowercase hex digits (null: it could not be read). */
    static String sha256Of(java.io.File f) {
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            StringBuilder sb = new StringBuilder(64);
            for (byte b : md.digest()) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
            return null;
        }
    }

    /** A path the helper may delete: its own jar in /data/local/tmp, nothing else. */
    static boolean isJarPath(String p) {
        String prefix = "/data/local/tmp/axross-adb-display-";
        if (!p.startsWith(prefix) || !p.endsWith(".jar")) {
            return false;
        }
        String id = p.substring(prefix.length(), p.length() - ".jar".length());
        if (id.length() != 16) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The cleanup path of a command line that was refused: still deleted
     * when it is the helper's own jar (nothing stays on the phone).
     */
    static String cleanupPathOf(String[] argv) {
        for (String a : argv) {
            if (a.startsWith("cleanup=") && isJarPath(a.substring("cleanup=".length()))) {
                return a.substring("cleanup=".length());
            }
        }
        return null;
    }

    /** Null when the helper runs on this Android, else its ERROR line. */
    static String unsupported(int sdk) {
        return sdk < MIN_SDK ? "ERROR android " + sdk : null;
    }
}
