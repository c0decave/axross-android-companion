package io.github.c0decave.axross.audio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/** The command line (docs/ADB-AUDIO.md, "Start"). */
public class ArgsTest {
    private static final String V = "0.4.1";
    private static final String SOCKET = "socket=axross-audio-0123456789abcdef";
    private static final String JAR = "/data/local/tmp/axross-adb-audio-0123456789abcdef.jar";

    private static Args parse(String... argv) throws Args.Invalid {
        return Args.parse(argv, V);
    }

    private static void refused(String line, String... argv) {
        try {
            parse(argv);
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
    public void defaults() throws Exception {
        Args a = parse("version=0.4.1", SOCKET);
        assertEquals("axross-audio-0123456789abcdef", a.socket);
        assertEquals(Args.PLAYBACK, a.source);
        assertTrue(a.keep);
        assertNull(a.cleanup);
    }

    @Test
    public void everything() throws Exception {
        Args a = parse(SOCKET, "source=playback", "keep=0", "cleanup=" + JAR, "version=0.4.1");
        assertEquals(Args.PLAYBACK, a.source);
        assertFalse(a.keep);
        assertEquals(JAR, a.cleanup);
        a = parse("version=0.4.1", SOCKET, "source=submix", "keep=0");
        assertEquals(Args.SUBMIX, a.source);
        assertFalse(a.keep);
        // (the submix never keeps the phone playing: no keep given is keep=0)
        a = parse("version=0.4.1", SOCKET, "source=submix");
        assertFalse(a.keep);
    }

    @Test
    public void theVersionComesFirst() {
        refused("ERROR version 0.4.1", SOCKET);
        refused("ERROR version 0.4.1", "version=0.2.1", SOCKET);
        refused("ERROR version 0.4.1", "version=", SOCKET);
        // (an unknown argument of a newer computer side: the version says why)
        refused("ERROR version 0.4.1", "version=0.5.0", SOCKET, "codec=opus");
        refused("ERROR version 0.4.1");
    }

    @Test
    public void eachArgumentIsChecked() {
        refused("ERROR args socket", "version=0.4.1");
        refused("ERROR args socket", "version=0.4.1", "socket=axross-audio-0123");
        refused("ERROR args socket", "version=0.4.1", "socket=axross-audio-0123456789ABCDEF");
        refused("ERROR args socket", "version=0.4.1", "socket=axross-mirror-0123456789abcdef");
        refused("ERROR args socket", "version=0.4.1", SOCKET, SOCKET);
        refused("ERROR args source", "version=0.4.1", SOCKET, "source=mic");
        refused("ERROR args source", "version=0.4.1", SOCKET, "source=");
        refused("ERROR args keep", "version=0.4.1", SOCKET, "keep=2");
        refused("ERROR args keep", "version=0.4.1", SOCKET, "keep=yes");
        // (the submix cannot keep the phone playing: refused, not changed)
        refused("ERROR args keep", "version=0.4.1", SOCKET, "source=submix", "keep=1");
        refused("ERROR args cleanup", "version=0.4.1", SOCKET, "cleanup=/data/local/tmp/other.jar");
        refused("ERROR args cleanup", "version=0.4.1", SOCKET,
                "cleanup=/data/local/tmp/axross-adb-mirror-0123456789abcdef.jar");
        refused("ERROR args mic", "version=0.4.1", SOCKET, "mic=1");
        refused("ERROR args keep", "version=0.4.1", SOCKET, "keep");
        // (a key that is not ours is never echoed)
        refused("ERROR args ?", "version=0.4.1", SOCKET, "X$(reboot)=1");
        refused("ERROR args ?", "version=0.4.1", SOCKET, "=1");
    }

    @Test
    public void theJarIsDeletedEvenWhenTheRestIsRefused() {
        assertEquals(JAR, Args.cleanupPath(new String[] {"version=9", "cleanup=" + JAR}));
        assertNull(Args.cleanupPath(new String[] {"cleanup=/sdcard/x.jar"}));
        assertNull(Args.cleanupPath(new String[] {"cleanup=" + JAR, "cleanup=" + JAR}));
        assertNull(Args.cleanupPath(new String[] {}));
    }

    @Test
    public void whatEachAndroidCanDo() throws Exception {
        Args playback = parse("version=0.4.1", SOCKET);
        Args submix = parse("version=0.4.1", SOCKET, "source=submix");
        assertEquals("ERROR android 29", playback.unsupported(29));
        assertEquals("ERROR android 29", submix.unsupported(29));
        assertNull(submix.unsupported(30));
        assertEquals("ERROR source", playback.unsupported(32));
        assertNull(playback.unsupported(33));
        assertNull(submix.unsupported(36));
    }
}
