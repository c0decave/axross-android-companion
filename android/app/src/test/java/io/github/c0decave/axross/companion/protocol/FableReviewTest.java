package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/** The fixes of the review of 2026-12-14 (fable-review). */
public class FableReviewTest {
    private static File sources() {
        return new File(Wire.protocolDir().getParentFile(),
                "android/app/src/main/java/io/github/c0decave/axross/companion");
    }

    private static String read(String name) throws Exception {
        return new String(Files.readAllBytes(new File(sources(), name).toPath()), StandardCharsets.UTF_8);
    }

    /**
     * M1: "Turn off" in "The computer read the clipboard" named the switch
     * clipboard_read, which OptOutReceiver did not take - the tap did
     * nothing and the computer went on reading the clipboard. Every switch
     * a notification offers "Turn off" for is one the receiver takes.
     */
    @Test
    public void everyTurnOffInANotificationTurnsItsSwitchOff() throws Exception {
        // OptIns' names by their constants
        Map<String, String> names = new HashMap<>();
        Matcher c = Pattern.compile("static final String ([A-Z_]+) = \"([a-z_]+)\";").matcher(read("OptIns.java"));
        while (c.find()) {
            names.put(c.group(1), c.group(2));
        }
        assertEquals("clipboard_read", names.get("CLIPBOARD_READ"));
        int offers = 0;
        for (File f : sources().listFiles((d, n) -> n.endsWith(".java"))) {
            String code = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            Matcher m = Pattern.compile("OptOutReceiver\\.intent\\(\\s*\\w+,\\s*OptIns\\.([A-Z_]+)\\)").matcher(code);
            while (m.find()) {
                offers++;
                String name = names.get(m.group(1));
                assertTrue(f.getName() + ": OptIns." + m.group(1), name != null && OptOut.takes(name));
            }
            // (no other way to name a switch to the receiver)
            Matcher any = Pattern.compile("OptOutReceiver\\.intent\\(").matcher(code);
            int all = 0;
            while (any.find()) {
                all++;
            }
            Matcher own = Pattern.compile("OptOutReceiver\\.intent\\(\\s*\\w+,\\s*OptIns\\.[A-Z_]+\\)").matcher(code);
            int known = 0;
            while (own.find()) {
                known++;
            }
            assertEquals(f.getName(), all, known);
        }
        // remote control's and the clipboard read's
        assertTrue(offers >= 2);
        // the receiver asks OptOut, with no list of its own, and only turns off
        String receiver = read("OptOutReceiver.java");
        assertTrue(receiver.contains("OptOut.takes(name)"));
        assertFalse(receiver.contains("OptIns.SCREEN.equals"));
        assertTrue(receiver.contains("OptIns.set(context, name, false);"));
        assertFalse(receiver.contains(", true)"));
    }

    @Test
    public void turnOffTakesEverySwitchAndNothingElse() {
        for (String name : Protocol.OPTINS) {
            assertTrue(name, OptOut.takes(name));
        }
        assertTrue(OptOut.takes("clipboard_read"));
        for (String bad : new String[] {null, "", "mirrored", "CONTROL", "control ", "optins", "screen,control"}) {
            assertFalse(String.valueOf(bad), OptOut.takes(bad));
        }
    }

    /**
     * L1: a clip's URI is not opened from the phone's messages, contacts or
     * call log - also when its authority carries a user ("0@sms" is the
     * provider "sms" to Android) or other case.
     */
    @Test
    public void aClipIsNeverReadFromThePhonesOwnData() {
        for (String a : new String[] {"sms", "mms", "mms-sms", "0@sms", "10@mms", "0@mms-sms", "SMS", "0@MMS",
                "com.android.contacts", "0@com.android.contacts", "contacts", "call_log", "0@call_log", "icc",
                "telephony", "0@telephony", "com.android.voicemail", "io.github.c0decave.axross.companion",
                "0@io.github.c0decave.axross.companion.debug", "", "0@", null}) {
            assertTrue(String.valueOf(a), ClipSource.refused(a));
        }
        for (String a : new String[] {"media", "com.android.providers.media.documents",
                "com.google.android.apps.photos.contentprovider", "0@media", "org.example.files"}) {
            assertFalse(a, ClipSource.refused(a));
        }
        // ClipboardRead asks it
        try {
            assertTrue(read("ClipboardRead.java").contains("ClipSource.refused(uri.getAuthority())"));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
