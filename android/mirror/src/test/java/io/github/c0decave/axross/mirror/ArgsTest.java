package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/** The command line (docs/ADB-MIRROR.md, "Start"). */
public class ArgsTest {
    private static final String V = "0.3.0";
    private static final String SOCKET = "socket=axross-mirror-0123456789abcdef";
    private static final String JAR = "/data/local/tmp/axross-adb-mirror-0123456789abcdef.jar";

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
        Args a = parse("version=0.3.0", SOCKET);
        assertEquals("axross-mirror-0123456789abcdef", a.socket);
        assertEquals(1280, a.maxSize);
        assertEquals(8_000_000, a.bitRate);
        assertEquals(60, a.maxFps);
        assertTrue(a.video);
        assertTrue(a.control);
        assertNull(a.cleanup);
    }

    @Test
    public void everything() throws Exception {
        Args a = parse(SOCKET, "max_size=0", "bit_rate=250000", "max_fps=1", "video=0", "control=0",
                "cleanup=" + JAR, "version=0.3.0");
        assertEquals(0, a.maxSize);
        assertEquals(250_000, a.bitRate);
        assertEquals(1, a.maxFps);
        assertFalse(a.video);
        assertFalse(a.control);
        assertEquals(JAR, a.cleanup);
        a = parse("version=0.3.0", SOCKET, "max_size=4096", "bit_rate=32000000", "max_fps=60");
        assertEquals(4096, a.maxSize);
        assertEquals(32_000_000, a.bitRate);
        a = parse("version=0.3.0", SOCKET, "max_size=320");
        assertEquals(320, a.maxSize);
    }

    @Test
    public void theVersionComesFirst() {
        refused("ERROR version 0.3.0", SOCKET);
        refused("ERROR version 0.3.0", "version=0.2.0", SOCKET);
        refused("ERROR version 0.3.0", "version=", SOCKET);
        // (an unknown argument of a newer computer side: the version says why)
        refused("ERROR version 0.3.0", "version=0.4.0", SOCKET, "audio=1");
        refused("ERROR version 0.3.0");
    }

    @Test
    public void eachArgumentIsChecked() {
        refused("ERROR args socket", "version=0.3.0");
        refused("ERROR args socket", "version=0.3.0", "socket=axross-mirror-0123456789ABCDEF");
        refused("ERROR args socket", "version=0.3.0", "socket=axross-mirror-0123456789abcde");
        refused("ERROR args socket", "version=0.3.0", "socket=axross-companion");
        refused("ERROR args max_size", "version=0.3.0", SOCKET, "max_size=319");
        refused("ERROR args max_size", "version=0.3.0", SOCKET, "max_size=4097");
        refused("ERROR args max_size", "version=0.3.0", SOCKET, "max_size=-1");
        refused("ERROR args max_size", "version=0.3.0", SOCKET, "max_size=0720");
        refused("ERROR args max_size", "version=0.3.0", SOCKET, "max_size=");
        refused("ERROR args bit_rate", "version=0.3.0", SOCKET, "bit_rate=249999");
        refused("ERROR args bit_rate", "version=0.3.0", SOCKET, "bit_rate=32000001");
        refused("ERROR args bit_rate", "version=0.3.0", SOCKET, "bit_rate=99999999999");
        refused("ERROR args max_fps", "version=0.3.0", SOCKET, "max_fps=0");
        refused("ERROR args max_fps", "version=0.3.0", SOCKET, "max_fps=61");
        refused("ERROR args video", "version=0.3.0", SOCKET, "video=2");
        refused("ERROR args control", "version=0.3.0", SOCKET, "control=yes");
        refused("ERROR args audio", "version=0.3.0", SOCKET, "audio=1");
        refused("ERROR args max_fps", "version=0.3.0", SOCKET, "max_fps=30", "max_fps=30");
        refused("ERROR args video", "version=0.3.0", SOCKET, "video");
        // (not a key of ours: never echoed)
        refused("ERROR args ?", "version=0.3.0", SOCKET, "--help");
        refused("ERROR args ?", "version=0.3.0", SOCKET, "X=1");
    }

    @Test
    public void cleanupIsExactlyTheJar() {
        refused("ERROR args cleanup", "version=0.3.0", SOCKET, "cleanup=/data/local/tmp/other.jar");
        refused("ERROR args cleanup", "version=0.3.0", SOCKET,
                "cleanup=/data/local/tmp/axross-adb-mirror-0123456789abcdef.jar/../x");
        refused("ERROR args cleanup", "version=0.3.0", SOCKET,
                "cleanup=/sdcard/axross-adb-mirror-0123456789abcdef.jar");
        refused("ERROR args cleanup", "version=0.3.0", SOCKET,
                "cleanup=/data/local/tmp/axross-adb-mirror-0123456789ABCDEF.jar");
        assertEquals(JAR, Args.cleanupPath(new String[] {"version=0.1.0", "cleanup=" + JAR}));
        assertNull(Args.cleanupPath(new String[] {"cleanup=/data/local/tmp/x.jar"}));
        assertNull(Args.cleanupPath(new String[] {"cleanup=" + JAR, "cleanup=" + JAR}));
        assertNull(Args.cleanupPath(new String[] {"version=0.3.0"}));
    }
}
