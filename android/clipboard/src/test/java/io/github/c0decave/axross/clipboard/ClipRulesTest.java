package io.github.c0decave.axross.clipboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** What of a clip is taken (docs/ADB-CLIPBOARD.md, "Limits and security"). */
public class ClipRulesTest {
    @Test
    public void privateProvidersAreNeverOpened() {
        for (String a : new String[] {null, "", "sms", "0@sms", "MMS", "mms-sms", "rcs", "com.android.contacts",
                "contacts", "call_log", "icc", "telephony", "com.android.voicemail", "voicemail",
                "io.github.c0decave.axross.companion", "io.github.c0decave.axross.companion.files",
                "10@io.github.c0decave.axross.companion.other"}) {
            assertTrue(String.valueOf(a), ClipRules.refused(a));
        }
        assertFalse(ClipRules.refused("media"));
        assertFalse(ClipRules.refused("com.example.app.fileprovider"));
    }

    /** The one provider of the companion's that serves the picture the computer sent. */
    @Test
    public void theCompanionsClipboardPictureIsNotRefused() {
        assertFalse(ClipRules.refused("io.github.c0decave.axross.companion.clipimage"));
        assertFalse(ClipRules.refused("io.github.c0decave.axross.companion.debug.clipimage"));
        assertTrue(ClipRules.refused("io.github.c0decave.axross.companion.evil.clipimage"));
    }

    @Test
    public void onlyPicturesByTheirFirstBytes() {
        assertEquals("image/png", ClipRules.sniff(new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10}));
        assertEquals("image/jpeg", ClipRules.sniff(new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0}));
        assertEquals("image/gif", ClipRules.sniff("GIF89a..".getBytes()));
        assertEquals("image/webp", ClipRules.sniff("RIFF....WEBPVP8 ".getBytes()));
        assertNull(ClipRules.sniff("<svg>".getBytes()));
        assertNull(ClipRules.sniff(new byte[0]));
    }

    @Test
    public void whatElseIsNamed() {
        assertEquals("-", ClipRules.also(false, false, 1));
        assertEquals("html", ClipRules.also(true, false, 1));
        assertEquals("html,uri,more", ClipRules.also(true, true, 3));
    }

    @Test
    public void utf16LengthOfASetText() {
        assertTrue(ClipRules.textFits("a".repeat(100_000)));
        assertFalse(ClipRules.textFits("a".repeat(100_001)));
    }
}
