package io.github.c0decave.axross.display;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/** The command line (docs/ADB-DISPLAY.md, "Start"). */
public class ArgsTest {
    private static final String JAR = "/data/local/tmp/axross-adb-display-0123456789abcdef.jar";

    private static void refused(String line, String... argv) {
        try {
            Args.parse(argv, Main.VERSION);
            fail("taken: " + String.join(" ", argv));
        } catch (Args.Invalid e) {
            assertEquals(line, e.line);
        }
    }

    /** The helper's own version is the companion's (gradle.properties, passed by the build). */
    @Test
    public void theVersionIsTheCompanions() {
        String built = System.getProperty("companion.version");
        if (built != null) {
            assertEquals(built, Main.VERSION);
        }
        assertTrue(Main.VERSION.matches("\\d+\\.\\d+\\.\\d+"));
    }

    @Test
    public void versionAndCleanup() throws Exception {
        Args a = Args.parse(new String[] {"version=" + Main.VERSION, "cleanup=" + JAR}, Main.VERSION);
        assertEquals(Main.VERSION, a.version);
        assertEquals(JAR, a.cleanup);
        Args b = Args.parse(new String[] {"version=" + Main.VERSION}, Main.VERSION);
        assertNull(b.cleanup);
    }

    @Test
    public void anotherVersionSaysItsOwn() {
        refused("ERROR version " + Main.VERSION, "version=9.9.9");
    }

    @Test
    public void wrongArgumentsAreRefused() {
        refused("ERROR args");
        refused("ERROR args", "cleanup=" + JAR);
        refused("ERROR args", "version=" + Main.VERSION, "version=" + Main.VERSION);
        refused("ERROR args", "version=" + Main.VERSION, "socket=x");
        refused("ERROR args", "version=" + Main.VERSION, "off");
        refused("ERROR args", "=x");
    }

    /** Only its own jar in /data/local/tmp is ever deleted. */
    @Test
    public void onlyItsOwnJarIsDeleted() {
        assertTrue(Args.isJarPath(JAR));
        assertFalse(Args.isJarPath("/data/local/tmp/axross-adb-display-0123456789ABCDEF.jar"));
        assertFalse(Args.isJarPath("/data/local/tmp/axross-adb-display-0123456789abcde.jar"));
        assertFalse(Args.isJarPath("/data/local/tmp/axross-adb-display-../../../../x.jar"));
        assertFalse(Args.isJarPath("/sdcard/axross-adb-display-0123456789abcdef.jar"));
        assertFalse(Args.isJarPath("/data/local/tmp/axross-adb-audio-0123456789abcdef.jar"));
        refused("ERROR args", "version=" + Main.VERSION, "cleanup=/system/framework/services.jar");
        assertEquals(JAR, Args.cleanupPathOf(new String[] {"version=1", "cleanup=" + JAR}));
        assertNull(Args.cleanupPathOf(new String[] {"cleanup=/data/local/tmp/other.jar"}));
    }

    /** Run from the companion's APK: its digest, checked again before the guard starts. */
    @Test
    public void theApksDigest() throws Exception {
        String h = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        Args a = Args.parse(new String[] {"version=" + Main.VERSION, "apk_sha256=" + h}, Main.VERSION);
        assertEquals(h, a.apkSha256);
        assertNull(a.cleanup);
        assertNull(Args.parse(new String[] {"version=" + Main.VERSION}, Main.VERSION).apkSha256);
        refused("ERROR args", "version=" + Main.VERSION, "apk_sha256=" + h.toUpperCase());
        refused("ERROR args", "version=" + Main.VERSION, "apk_sha256=" + h.substring(1));
        refused("ERROR args", "version=" + Main.VERSION, "apk_sha256=" + h, "apk_sha256=" + h);
        java.io.File f = java.io.File.createTempFile("apk", ".bin");
        try {
            java.nio.file.Files.write(f.toPath(), "abc".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Args.sha256Of(f));
        } finally {
            assertTrue(f.delete());
        }
        assertNull(Args.sha256Of(new java.io.File("/nonexistent/axross-apk")));
    }

    @Test
    public void androidEightAndNewer() {
        assertEquals("ERROR android 25", Args.unsupported(25));
        assertNull(Args.unsupported(26));
        assertNull(Args.unsupported(36));
    }
}
