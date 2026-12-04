package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import org.junit.Test;

/** An app on a display of its own: the display's flags per Android version, its density, the app's start. */
public class LaunchTest {
    @Test
    public void theCommand() {
        assertEquals(Arrays.asList("am", "start", "--user", "current", "--display", "7", "-f", "0x10000000", "-a",
                "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", "org.example.notes"),
                Launch.command(7, "org.example.notes"));
        for (String bad : new String[] {"notes", "org.example;reboot", "org.example notes", "-p", "a.b\nc.d"}) {
            try {
                Launch.command(7, bad);
                fail(bad);
            } catch (IllegalArgumentException expected) {
                // ok
            }
        }
    }

    @Test
    public void amsAnswer() {
        assertFalse(Launch.failed(0, "Starting: Intent { act=android.intent.action.MAIN }\n"));
        assertTrue(Launch.failed(0, "Starting: Intent { }\nError: Activity not started, unable to resolve Intent\n"));
        assertTrue(Launch.failed(0, "Exception occurred while executing 'start':\n"));
        assertTrue(Launch.failed(255, ""));
    }

    @Test
    public void theFlagsPerAndroidVersion() {
        int base = DisplayFlags.PUBLIC | DisplayFlags.PRESENTATION | DisplayFlags.OWN_CONTENT_ONLY
                | DisplayFlags.SUPPORTS_TOUCH | DisplayFlags.DESTROY_CONTENT_ON_REMOVAL;
        assertEquals(0x14b, base);
        assertEquals(base, DisplayFlags.flags(29));
        assertEquals(base, DisplayFlags.flags(32));
        int t = base | DisplayFlags.TRUSTED | DisplayFlags.OWN_DISPLAY_GROUP | DisplayFlags.ALWAYS_UNLOCKED
                | DisplayFlags.TOUCH_FEEDBACK_DISABLED;
        assertEquals(t, DisplayFlags.flags(33));
        assertEquals(t | DisplayFlags.OWN_FOCUS | DisplayFlags.DEVICE_DISPLAY_GROUP, DisplayFlags.flags(34));
        assertEquals(DisplayFlags.flags(34), DisplayFlags.flags(36));
        for (int sdk = 29; sdk <= 36; sdk++) {
            assertEquals("never secure", 0, DisplayFlags.flags(sdk) & DisplayFlags.SECURE);
        }
        try {
            DisplayFlags.flags(28);
            fail("Android 9");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void theDensity() {
        assertEquals(320, DisplayFlags.dpi(320, 420, 2400, 1920));
        assertEquals(336, DisplayFlags.dpi(0, 420, 2400, 1920));
        assertEquals(72, DisplayFlags.dpi(0, 420, 2400, 100));
        assertEquals(1000, DisplayFlags.dpi(0, 640, 100, 4000));
        // (no main density known: 72 as its floor)
        assertEquals(72, DisplayFlags.dpi(0, 0, 2400, 2400));
        assertEquals(224, DisplayFlags.scaled(336, 1920, 1280));
        assertEquals(336, DisplayFlags.scaled(336, 1280, 1280));
        assertEquals(336, DisplayFlags.scaled(336, 1280, 1920));
    }
}
