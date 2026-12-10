package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/** The command line (docs/ADB-MIRROR.md, "Start"). */
public class ArgsTest {
    private static final String V = "0.4.1";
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
        Args a = parse("version=0.4.1", SOCKET);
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
                "cleanup=" + JAR, "version=0.4.1");
        assertEquals(0, a.maxSize);
        assertEquals(250_000, a.bitRate);
        assertEquals(1, a.maxFps);
        assertFalse(a.video);
        assertFalse(a.control);
        assertEquals(JAR, a.cleanup);
        a = parse("version=0.4.1", SOCKET, "max_size=4096", "bit_rate=32000000", "max_fps=60");
        assertEquals(4096, a.maxSize);
        assertEquals(32_000_000, a.bitRate);
        a = parse("version=0.4.1", SOCKET, "max_size=320");
        assertEquals(320, a.maxSize);
    }

    @Test
    public void theVersionComesFirst() {
        refused("ERROR version 0.4.1", SOCKET);
        refused("ERROR version 0.4.1", "version=0.2.0", SOCKET);
        refused("ERROR version 0.4.1", "version=", SOCKET);
        // (an unknown argument of a newer computer side: the version says why)
        refused("ERROR version 0.4.1", "version=0.5.0", SOCKET, "audio=1");
        refused("ERROR version 0.4.1");
    }

    @Test
    public void eachArgumentIsChecked() {
        refused("ERROR args socket", "version=0.4.1");
        refused("ERROR args socket", "version=0.4.1", "socket=axross-mirror-0123456789ABCDEF");
        refused("ERROR args socket", "version=0.4.1", "socket=axross-mirror-0123456789abcde");
        refused("ERROR args socket", "version=0.4.1", "socket=axross-companion");
        refused("ERROR args max_size", "version=0.4.1", SOCKET, "max_size=319");
        refused("ERROR args max_size", "version=0.4.1", SOCKET, "max_size=4097");
        refused("ERROR args max_size", "version=0.4.1", SOCKET, "max_size=-1");
        refused("ERROR args max_size", "version=0.4.1", SOCKET, "max_size=0720");
        refused("ERROR args max_size", "version=0.4.1", SOCKET, "max_size=");
        refused("ERROR args bit_rate", "version=0.4.1", SOCKET, "bit_rate=249999");
        refused("ERROR args bit_rate", "version=0.4.1", SOCKET, "bit_rate=32000001");
        refused("ERROR args bit_rate", "version=0.4.1", SOCKET, "bit_rate=99999999999");
        refused("ERROR args max_fps", "version=0.4.1", SOCKET, "max_fps=0");
        refused("ERROR args max_fps", "version=0.4.1", SOCKET, "max_fps=61");
        refused("ERROR args video", "version=0.4.1", SOCKET, "video=2");
        refused("ERROR args control", "version=0.4.1", SOCKET, "control=yes");
        refused("ERROR args audio", "version=0.4.1", SOCKET, "audio=1");
        refused("ERROR args max_fps", "version=0.4.1", SOCKET, "max_fps=30", "max_fps=30");
        refused("ERROR args video", "version=0.4.1", SOCKET, "video");
        // (not a key of ours: never echoed)
        refused("ERROR args ?", "version=0.4.1", SOCKET, "--help");
        refused("ERROR args ?", "version=0.4.1", SOCKET, "X=1");
    }

    @Test
    public void cleanupIsExactlyTheJar() {
        refused("ERROR args cleanup", "version=0.4.1", SOCKET, "cleanup=/data/local/tmp/other.jar");
        refused("ERROR args cleanup", "version=0.4.1", SOCKET,
                "cleanup=/data/local/tmp/axross-adb-mirror-0123456789abcdef.jar/../x");
        refused("ERROR args cleanup", "version=0.4.1", SOCKET,
                "cleanup=/sdcard/axross-adb-mirror-0123456789abcdef.jar");
        refused("ERROR args cleanup", "version=0.4.1", SOCKET,
                "cleanup=/data/local/tmp/axross-adb-mirror-0123456789ABCDEF.jar");
        assertEquals(JAR, Args.cleanupPath(new String[] {"version=0.1.0", "cleanup=" + JAR}));
        assertNull(Args.cleanupPath(new String[] {"cleanup=/data/local/tmp/x.jar"}));
        assertNull(Args.cleanupPath(new String[] {"cleanup=" + JAR, "cleanup=" + JAR}));
        assertNull(Args.cleanupPath(new String[] {"version=0.4.1"}));
    }

    @Test
    public void theSourceIsTheDisplayUnlessAsked() throws Exception {
        Args a = parse("version=0.4.1", SOCKET);
        assertEquals(Args.SOURCE_DISPLAY, a.source);
        assertNull(a.cameraId);
        assertEquals(-1, a.cameraFacing);
        assertNull(a.cameraSize);
        assertNull(a.startApp);
        assertNull(a.displaySize);
        assertEquals(0, a.displayDpi);
        assertEquals(Args.SOURCE_DISPLAY, parse("version=0.4.1", SOCKET, "source=display").source);
        refused("ERROR args source", "version=0.4.1", SOCKET, "source=screen");
        refused("ERROR args source", "version=0.4.1", SOCKET, "source=");
    }

    @Test
    public void aCamera() throws Exception {
        Args a = parse("version=0.4.1", SOCKET, "source=camera", "camera_facing=front", "control=0");
        assertEquals(Args.SOURCE_CAMERA, a.source);
        assertEquals(Args.FACING_FRONT, a.cameraFacing);
        assertNull(a.cameraId);
        assertEquals(Args.FACING_BACK, parse("version=0.4.1", SOCKET, "source=camera", "camera_facing=back").cameraFacing);
        assertEquals(Args.FACING_EXTERNAL,
                parse("version=0.4.1", SOCKET, "source=camera", "camera_facing=external").cameraFacing);
        a = parse("version=0.4.1", SOCKET, "source=camera", "camera_id=1", "camera_size=1920x1080");
        assertEquals("1", a.cameraId);
        assertEquals(1920, a.cameraSize[0]);
        assertEquals(1080, a.cameraSize[1]);
        // (no camera key, no camera: the first one, its size by max_size)
        assertEquals(-1, parse("version=0.4.1", SOCKET, "source=camera").cameraFacing);
        refused("ERROR args camera_facing", "version=0.4.1", SOCKET, "source=camera", "camera_facing=side");
        refused("ERROR args camera_facing", "version=0.4.1", SOCKET, "source=camera", "camera_id=0",
                "camera_facing=back");
        refused("ERROR args camera_id", "version=0.4.1", SOCKET, "source=camera", "camera_id=0/1");
        refused("ERROR args camera_id", "version=0.4.1", SOCKET, "source=camera",
                "camera_id=012345678901234567890123456789012");
        refused("ERROR args camera_size", "version=0.4.1", SOCKET, "source=camera", "camera_size=1920x1081");
        refused("ERROR args camera_size", "version=0.4.1", SOCKET, "source=camera", "camera_size=8x8");
        refused("ERROR args camera_size", "version=0.4.1", SOCKET, "source=camera", "camera_size=1920");
        refused("ERROR args camera_size", "version=0.4.1", SOCKET, "source=camera", "camera_size=01920x1080");
        // the camera keys belong to a camera; a camera needs video
        refused("ERROR args camera_facing", "version=0.4.1", SOCKET, "camera_facing=back");
        refused("ERROR args camera_id", "version=0.4.1", SOCKET, "source=display", "camera_id=0");
        refused("ERROR args camera_size", "version=0.4.1", SOCKET, "source=app", "start_app=a.b",
                "camera_size=640x480");
        refused("ERROR args source", "version=0.4.1", SOCKET, "source=camera", "video=0");
    }

    @Test
    public void anAppOnItsOwnDisplay() throws Exception {
        Args a = parse("version=0.4.1", SOCKET, "source=app", "start_app=org.example.notes",
                "display_size=1080x1920", "display_dpi=420");
        assertEquals(Args.SOURCE_APP, a.source);
        assertEquals("org.example.notes", a.startApp);
        assertEquals(1080, a.displaySize[0]);
        assertEquals(1920, a.displaySize[1]);
        assertEquals(420, a.displayDpi);
        a = parse("version=0.4.1", SOCKET, "source=app", "start_app=com.Whats_App2.x");
        assertNull(a.displaySize);
        assertEquals(0, a.displayDpi);
        refused("ERROR args start_app", "version=0.4.1", SOCKET, "source=app");
        refused("ERROR args start_app", "version=0.4.1", SOCKET, "source=app", "start_app=notes");
        refused("ERROR args start_app", "version=0.4.1", SOCKET, "source=app", "start_app=org.example;reboot");
        refused("ERROR args start_app", "version=0.4.1", SOCKET, "source=app", "start_app=org..example");
        refused("ERROR args start_app", "version=0.4.1", SOCKET, "source=app", "start_app=1org.example");
        refused("ERROR args start_app", "version=0.4.1", SOCKET, "source=app", "start_app=org.example.");
        StringBuilder longName = new StringBuilder("a");
        while (longName.length() <= Args.MAX_PACKAGE) {
            longName.append(".b");
        }
        refused("ERROR args start_app", "version=0.4.1", SOCKET, "source=app", "start_app=" + longName);
        refused("ERROR args display_size", "version=0.4.1", SOCKET, "source=app", "start_app=a.b",
                "display_size=199x800");
        refused("ERROR args display_size", "version=0.4.1", SOCKET, "source=app", "start_app=a.b",
                "display_size=800x4097");
        refused("ERROR args display_dpi", "version=0.4.1", SOCKET, "source=app", "start_app=a.b", "display_dpi=71");
        refused("ERROR args display_dpi", "version=0.4.1", SOCKET, "source=app", "start_app=a.b",
                "display_dpi=1001");
        // the app keys belong to an app's display
        refused("ERROR args start_app", "version=0.4.1", SOCKET, "start_app=a.b");
        refused("ERROR args display_size", "version=0.4.1", SOCKET, "source=camera", "display_size=800x600");
        refused("ERROR args display_dpi", "version=0.4.1", SOCKET, "display_dpi=320");
        refused("ERROR args source", "version=0.4.1", SOCKET, "source=app", "start_app=a.b", "video=0");
    }
}
