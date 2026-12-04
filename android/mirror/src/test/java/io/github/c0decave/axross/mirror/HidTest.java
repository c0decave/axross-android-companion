package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;

/** The HID devices' descriptors and the UHID requests (docs/ADB-MIRROR.md, "HID"). */
public class HidTest {
    /** The input report's bits the descriptor declares (Report Size x Report Count per Input item). */
    private static int inputBits(byte[] d) {
        int size = 0;
        int count = 0;
        int bits = 0;
        for (int i = 0; i < d.length;) {
            int prefix = d[i] & 0xff;
            int len = prefix & 3;
            if (len == 3) {
                len = 4;
            }
            long value = 0;
            for (int k = 0; k < len; k++) {
                value |= (long) (d[i + 1 + k] & 0xff) << (8 * k);
            }
            int tag = prefix & 0xfc;
            if (tag == 0x74) {
                size = (int) value;
            } else if (tag == 0x94) {
                count = (int) value;
            } else if (tag == 0x80) {
                bits += size * count;
            }
            i += 1 + len;
        }
        return bits;
    }

    @Test
    public void theDescriptorsMatchTheReports() {
        byte[] k = Hid.descriptor(Control.HID_KEYBOARD);
        assertEquals(Hid.KEYBOARD_REPORT * 8, inputBits(k));
        byte[] g = Hid.descriptor(Control.HID_GAMEPAD);
        assertEquals(Hid.GAMEPAD_REPORT * 8, inputBits(g));
        // a keyboard, a game pad (Generic Desktop usages 6 and 5), each one application collection
        assertArrayEquals(new byte[] {0x05, 0x01, 0x09, 0x06, (byte) 0xA1, 0x01}, java.util.Arrays.copyOf(k, 6));
        assertArrayEquals(new byte[] {0x05, 0x01, 0x09, 0x05, (byte) 0xA1, 0x01}, java.util.Arrays.copyOf(g, 6));
        assertEquals((byte) 0xC0, k[k.length - 1]);
        assertEquals((byte) 0xC0, g[g.length - 1]);
        assertEquals(8, Hid.reportSize(Control.HID_KEYBOARD));
        assertEquals(15, Hid.reportSize(Control.HID_GAMEPAD));
        // (a copy each time: nobody changes the helper's own)
        Hid.descriptor(Control.HID_KEYBOARD)[0] = 0;
        assertEquals(0x05, Hid.descriptor(Control.HID_KEYBOARD)[0]);
        try {
            Hid.descriptor(3);
            fail("kind 3");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void create2() {
        byte[] r = Hid.create2(Control.HID_KEYBOARD, null);
        byte[] desc = Hid.descriptor(Control.HID_KEYBOARD);
        assertEquals(280, Hid.CREATE2_HEADER);
        assertEquals(280 + desc.length, r.length);
        ByteBuffer b = ByteBuffer.wrap(r).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(Hid.UHID_CREATE2, b.getInt(0));
        assertEquals("axross keyboard", cString(r, 4, 128));
        assertEquals("", cString(r, 4 + 128, 64));
        assertEquals("axross-keyboard", cString(r, 4 + 192, 64));
        assertEquals(desc.length, b.getShort(260) & 0xffff);
        assertEquals(Hid.BUS_USB, b.getShort(262));
        assertEquals(0, b.getInt(264)); // vendor
        assertEquals(0, b.getInt(268)); // product
        assertArrayEquals(desc, java.util.Arrays.copyOfRange(r, 280, r.length));

        byte[] g = Hid.create2(Control.HID_GAMEPAD, "axross-mirror:1234");
        assertEquals("axross gamepad", cString(g, 4, 128));
        assertEquals("axross-mirror:1234", cString(g, 4 + 128, 64));
        assertEquals("axross-gamepad", cString(g, 4 + 192, 64));
    }

    @Test
    public void input2AndDestroy() {
        byte[] report = {2, 0, 4, 0, 0, 0, 0, 0};
        assertArrayEquals(WireTest.hex("0c000000 0800 0200040000000000"), Hid.input2(report));
        assertArrayEquals(WireTest.hex("01000000"), Hid.destroy());
    }

    private static String cString(byte[] b, int at, int max) {
        int n = 0;
        while (n < max && b[at + n] != 0) {
            n++;
        }
        assertTrue("NUL-terminated", n < max);
        return new String(b, at, n, java.nio.charset.StandardCharsets.US_ASCII);
    }
}
