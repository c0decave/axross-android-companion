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

    /** The (usage page, usage) of each Input item's fields, in report order, and each field's bits and range. */
    private static java.util.List<String> inputFields(byte[] d) {
        java.util.List<String> out = new java.util.ArrayList<>();
        java.util.List<Long> usages = new java.util.ArrayList<>();
        long page = 0;
        long size = 0;
        long count = 0;
        long min = 0;
        long max = 0;
        long usageMin = -1;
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
            if (tag == 0x04) {
                page = value;
            } else if (tag == 0x08) {
                usages.add(value);
            } else if (tag == 0x18) {
                usageMin = value;
            } else if (tag == 0x28) {
                for (long u = usageMin; u <= value; u++) {
                    usages.add(u);
                }
            } else if (tag == 0x14) {
                min = value;
            } else if (tag == 0x24) {
                max = value;
            } else if (tag == 0x74) {
                size = value;
            } else if (tag == 0x94) {
                count = value;
            } else if (tag == 0x84) {
                fail("no report id expected");
            } else if (tag == 0xa0) {
                // (a main item: the local items so far - the collection's usage - are its)
                usages.clear();
            } else if (tag == 0x80) {
                for (int n = 0; n < count; n++) {
                    String usage = n < usages.size() ? String.format("%02x:%02x", page, usages.get(n)) : "const";
                    out.add(usage + " " + size + "b " + min + ".." + max);
                }
                usages.clear();
            }
            i += 1 + len;
        }
        return out;
    }

    /**
     * Buddy 0.2.0 correctness review I5: the right stick on Generic Desktop
     * Z/Rz, the triggers on Simulation Controls Brake/Accelerator (scrcpy's
     * usages: Android's AXIS_Z/RZ and AXIS_BRAKE/GAS) - and the report the
     * same bytes as before (fields, order, sizes, ranges, no report id).
     */
    @Test
    public void theGamepadsRightStickIsZRzAndItsTriggersBrakeAndGas() {
        byte[] g = Hid.descriptor(Control.HID_GAMEPAD);
        java.util.List<String> f = inputFields(g);
        assertEquals(java.util.Arrays.asList(
                "01:30 16b 0..65535", "01:31 16b 0..65535", // left stick X, Y
                "01:32 16b 0..65535", "01:35 16b 0..65535", // right stick Z, Rz
                "02:c5 16b 0..32767", "02:c4 16b 0..32767", // L2 Brake, R2 Accelerator
                "09:01 1b 0..1", "09:02 1b 0..1", "09:03 1b 0..1", "09:04 1b 0..1",
                "09:05 1b 0..1", "09:06 1b 0..1", "09:07 1b 0..1", "09:08 1b 0..1",
                "09:09 1b 0..1", "09:0a 1b 0..1", "09:0b 1b 0..1", "09:0c 1b 0..1",
                "09:0d 1b 0..1", "09:0e 1b 0..1", "09:0f 1b 0..1", "09:10 1b 0..1",
                "01:39 4b 1..8", // the hat
                "const 4b 1..8"), f);
        assertEquals(15, Hid.reportSize(Control.HID_GAMEPAD));
        assertEquals(15 * 8, inputBits(g));
        // (the bytes themselves: X, Y, Z, Rz; Simulation Controls, Brake, Accelerator)
        assertTrue(contains(g, WireTest.hex("09300931 09320935")));
        assertTrue(contains(g, WireTest.hex("0502 09c5 09c4")));
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            if (java.util.Arrays.equals(java.util.Arrays.copyOfRange(haystack, i, i + needle.length), needle)) {
                return true;
            }
        }
        return false;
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
