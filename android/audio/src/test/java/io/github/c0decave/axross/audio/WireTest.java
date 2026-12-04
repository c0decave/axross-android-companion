package io.github.c0decave.axross.audio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import org.junit.Test;

/**
 * The byte vectors of docs/ADB-AUDIO.md ("Byte vectors"); axross-android-
 * buddy's src/audio/helper.rs tests the same bytes.
 */
public class WireTest {
    static byte[] hex(String s) {
        String t = s.replace(" ", "");
        byte[] out = new byte[t.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(t.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    private static Wire.Control control(String bytes) throws IOException {
        return Wire.readControl(new DataInputStream(new ByteArrayInputStream(hex(bytes))));
    }

    @Test
    public void helperToComputer() {
        assertArrayEquals(hex("01 00 0000000d 0000000000000000 41584155 0001 0007 302e332e30"),
                Wire.hello(7, "0.3.0"));
        assertArrayEquals(hex("02 00 00000008 0000000000000000 0000bb80 02 01 01 01"),
                Wire.format(48_000, 2, Wire.SOURCE_PLAYBACK, true));
        assertArrayEquals(hex("02 00 00000008 0000000000000000 0000bb80 02 01 02 00"),
                Wire.format(48_000, 2, Wire.SOURCE_SUBMIX, false));
        assertArrayEquals(hex("03 01 00000004 0000000102030405 0100ff7f"),
                Wire.packet(Wire.PCM, Wire.FLAG_GAP, 0x0102030405L, hex("0100ff7f"), 0, 4));
        assertArrayEquals(hex("04 00 00000010 0000000000000000 0000000000000007 0000000000000010"),
                Wire.pong(7, 0x10));
        assertArrayEquals(hex("05 00 00000008 0000000000000000 00000064 00000002"),
                Wire.stats(100, 2));
        assertArrayEquals(hex("06 00 00000007 0000000000000000 63617074757265"),
                Wire.bye("capture"));
    }

    @Test
    public void computerToHelper() throws IOException {
        Wire.Control ping = control("01 0008 000000000000002a");
        assertEquals(Wire.CTL_PING, ping.type);
        assertEquals(0x2a, ping.value);
        assertEquals(Wire.CTL_BYE, control("02 0000").type);
        assertNull(control(""));
        assertNull(control("01"));
    }

    @Test
    public void aBadControlMessageIsAProtocolError() throws IOException {
        for (String bad : new String[] {"01 0004 00000000", "02 0001 00", "09 0000", "00 0000"}) {
            try {
                control(bad);
                fail("taken: " + bad);
            } catch (Wire.ProtocolError e) {
                // (BYE "protocol")
            }
        }
    }

    @Test
    public void capsForEachAndroid() {
        assertEquals(Wire.CAP_CLOCK, Session.caps(29));
        assertEquals(Wire.CAP_CLOCK | Wire.CAP_SUBMIX, Session.caps(30));
        assertEquals(Wire.CAP_CLOCK | Wire.CAP_SUBMIX, Session.caps(32));
        assertEquals(7, Session.caps(33));
    }
}
