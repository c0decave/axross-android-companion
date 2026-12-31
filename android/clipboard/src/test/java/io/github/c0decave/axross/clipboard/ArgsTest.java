package io.github.c0decave.axross.clipboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import org.junit.Test;

/** The command line (docs/ADB-CLIPBOARD.md, "Start"). */
public class ArgsTest {
    private static final String JAR = "/data/local/tmp/axross-adb-clipboard-0123456789abcdef.jar";

    private static void refused(String line, String... argv) {
        try {
            Args.parse(argv, Main.VERSION);
            fail("taken: " + String.join(" ", argv));
        } catch (Args.Invalid e) {
            assertEquals(line, e.line);
        }
    }

    @Test
    public void theVersionIsTheCompanions() {
        String built = System.getProperty("companion.version");
        if (built != null) {
            assertEquals(built, Main.VERSION);
        }
    }

    @Test
    public void versionAndCleanup() throws Exception {
        Args a = Args.parse(new String[] {"version=" + Main.VERSION, "cleanup=" + JAR}, Main.VERSION);
        assertEquals(JAR, a.cleanup);
        assertNull(Args.parse(new String[] {"version=" + Main.VERSION}, Main.VERSION).cleanup);
    }

    @Test
    public void anythingElseIsRefused() {
        refused("ERROR args");
        refused("ERROR args", "version");
        refused("ERROR args", "version=" + Main.VERSION, "x=1");
        refused("ERROR args", "version=" + Main.VERSION, "version=" + Main.VERSION);
        refused("ERROR args", "version=" + Main.VERSION, "cleanup=/data/local/tmp/other.jar");
        refused("ERROR args", "version=" + Main.VERSION,
                "cleanup=/data/local/tmp/axross-adb-clipboard-../x.jar");
        refused("ERROR version " + Main.VERSION, "version=0.0.1");
    }

    @Test
    public void onlyItsOwnJarIsDeletedAfterARefusal() {
        assertEquals(JAR, Args.cleanupPathOf(new String[] {"bad", "cleanup=" + JAR}));
        assertNull(Args.cleanupPathOf(new String[] {"cleanup=/sdcard/a"}));
    }
}
