package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.Test;

/** Review CM-L4: an MMS text part in a file decoded in its own charset. */
public class CharsetsTest {
    private static String roundTrip(String text, long mib) {
        return new String(text.getBytes(Charsets.of(mib)), Charsets.of(mib));
    }

    @Test
    public void theMibEnumsOfAndroidsCharacterSets() {
        assertEquals(StandardCharsets.UTF_8, Charsets.of(106));
        assertEquals(StandardCharsets.US_ASCII, Charsets.of(3));
        assertEquals(StandardCharsets.ISO_8859_1, Charsets.of(4));
        assertEquals(StandardCharsets.UTF_16BE, Charsets.of(1000));
        assertEquals(StandardCharsets.UTF_16, Charsets.of(1015));
        assertEquals(StandardCharsets.UTF_8, Charsets.of(-1));
        assertEquals(StandardCharsets.UTF_8, Charsets.of(99999));
        assertEquals(StandardCharsets.UTF_8, Charsets.of(Long.MAX_VALUE));
    }

    @Test
    public void textsDecodeRight() {
        assertEquals("Grüße", new String("Grüße".getBytes(StandardCharsets.ISO_8859_1), Charsets.of(4)));
        // (UCS-2 as carriers send it: big-endian, no mark)
        assertEquals("Grüße 你好", new String("Grüße 你好".getBytes(StandardCharsets.UTF_16BE), Charsets.of(1000)));
        assertEquals("😀", roundTrip("😀", 1015));
        assertEquals("你好", roundTrip("你好", 2025));
        assertEquals("こんにちは", roundTrip("こんにちは", 17));
    }
}
