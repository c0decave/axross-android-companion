package io.github.c0decave.axross.mirror;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * The HID devices the helper can make (docs/ADB-MIRROR.md, "HID"): their
 * report descriptors are the helper's own - the computer names only the
 * kind - and the Linux UHID requests that create them and feed them
 * reports (include/uapi/linux/uhid.h, packed, the host's byte order:
 * little-endian on every Android ABI). Plain Java (unit-tested on the JVM).
 */
public final class Hid {
    private Hid() {
    }

    /** struct uhid_event's types used. */
    public static final int UHID_DESTROY = 1;
    public static final int UHID_CREATE2 = 11;
    public static final int UHID_INPUT2 = 12;
    /** BUS_USB: Android counts the device as an external one (its keyboard layout setting applies). */
    public static final int BUS_USB = 0x03;
    /** HID_MAX_DESCRIPTOR_SIZE, UHID_DATA_MAX. */
    public static final int MAX_DESCRIPTOR = 4096;
    /** type + name[128] + phys[64] + uniq[64] + rd_size + bus + vendor + product + version + country. */
    public static final int CREATE2_HEADER = 4 + 128 + 64 + 64 + 2 + 2 + 4 * 4;

    /**
     * A boot-protocol keyboard: one 8-byte input report (modifier bits
     * LeftCtrl..RightGUI, a reserved byte, six key usages 0x00..0xFF) and
     * the five LEDs as an output report.
     */
    static final byte[] KEYBOARD = {
        0x05, 0x01, // Usage Page (Generic Desktop)
        0x09, 0x06, // Usage (Keyboard)
        (byte) 0xA1, 0x01, // Collection (Application)
        0x05, 0x07, //   Usage Page (Keyboard/Keypad)
        0x19, (byte) 0xE0, //   Usage Minimum (Left Control)
        0x29, (byte) 0xE7, //   Usage Maximum (Right GUI)
        0x15, 0x00, //   Logical Minimum (0)
        0x25, 0x01, //   Logical Maximum (1)
        0x75, 0x01, //   Report Size (1)
        (byte) 0x95, 0x08, //   Report Count (8)
        (byte) 0x81, 0x02, //   Input (Data, Variable, Absolute): the modifiers
        0x75, 0x08, //   Report Size (8)
        (byte) 0x95, 0x01, //   Report Count (1)
        (byte) 0x81, 0x01, //   Input (Constant): reserved
        0x05, 0x08, //   Usage Page (LEDs)
        0x19, 0x01, //   Usage Minimum (Num Lock)
        0x29, 0x05, //   Usage Maximum (Kana)
        0x75, 0x01, //   Report Size (1)
        (byte) 0x95, 0x05, //   Report Count (5)
        (byte) 0x91, 0x02, //   Output (Data, Variable, Absolute): the LEDs
        0x75, 0x03, //   Report Size (3)
        (byte) 0x95, 0x01, //   Report Count (1)
        (byte) 0x91, 0x01, //   Output (Constant): padding
        0x05, 0x07, //   Usage Page (Keyboard/Keypad)
        0x19, 0x00, //   Usage Minimum (0)
        0x2A, (byte) 0xFF, 0x00, //   Usage Maximum (255)
        0x15, 0x00, //   Logical Minimum (0)
        0x26, (byte) 0xFF, 0x00, //   Logical Maximum (255)
        0x75, 0x08, //   Report Size (8)
        (byte) 0x95, 0x06, //   Report Count (6)
        (byte) 0x81, 0x00, //   Input (Data, Array): the keys held
        (byte) 0xC0, // End Collection
    };

    /**
     * A gamepad, the layout Android's generic gamepad mapping takes: one
     * 15-byte input report - left stick X, Y and right stick Z, Rz (u16
     * 0..65535, centre 32768), the triggers Brake (L2) and Accelerator (R2)
     * of the Simulation Controls page (u16 0..32767), 16 buttons (bit 0
     * A/south, 1 B/east, 3 X/west, 4 Y/north, 6 L1, 7 R1, 10 back, 11
     * start, 12 guide, 13 L3, 14 R3) and a hat
     * switch (low 4 bits: 0 centred, 1 up, 2 up-right ... 8 up-left).
     *
     * <p>The usages are scrcpy's UHID gamepad's (buddy 0.2.0 correctness
     * review I5): Android's Generic.kl maps Generic Desktop Z/Rz to
     * AXIS_Z/AXIS_RZ - where games read the right stick - and Simulation
     * Controls Brake/Accelerator to AXIS_BRAKE/AXIS_GAS. Before, the right
     * stick was Rx/Ry (AXIS_RX/RY) and the triggers Z/Rz. The report's
     * layout did not change: the same fields in the same order, sizes and
     * ranges, no report id.
     */
    static final byte[] GAMEPAD = {
        0x05, 0x01, // Usage Page (Generic Desktop)
        0x09, 0x05, // Usage (Game Pad)
        (byte) 0xA1, 0x01, // Collection (Application)
        (byte) 0xA1, 0x00, //   Collection (Physical)
        0x05, 0x01, //     Usage Page (Generic Desktop)
        0x09, 0x30, //     Usage (X)
        0x09, 0x31, //     Usage (Y)
        0x09, 0x32, //     Usage (Z): the right stick's X
        0x09, 0x35, //     Usage (Rz): the right stick's Y
        0x15, 0x00, //     Logical Minimum (0)
        0x27, (byte) 0xFF, (byte) 0xFF, 0x00, 0x00, //     Logical Maximum (65535)
        0x75, 0x10, //     Report Size (16)
        (byte) 0x95, 0x04, //     Report Count (4)
        (byte) 0x81, 0x02, //     Input (Data, Variable, Absolute): the sticks
        0x05, 0x02, //     Usage Page (Simulation Controls)
        0x09, (byte) 0xC5, //     Usage (Brake): L2
        0x09, (byte) 0xC4, //     Usage (Accelerator): R2
        0x15, 0x00, //     Logical Minimum (0)
        0x26, (byte) 0xFF, 0x7F, //     Logical Maximum (32767)
        0x75, 0x10, //     Report Size (16)
        (byte) 0x95, 0x02, //     Report Count (2)
        (byte) 0x81, 0x02, //     Input (Data, Variable, Absolute): the triggers
        0x05, 0x09, //     Usage Page (Button)
        0x19, 0x01, //     Usage Minimum (1)
        0x29, 0x10, //     Usage Maximum (16)
        0x15, 0x00, //     Logical Minimum (0)
        0x25, 0x01, //     Logical Maximum (1)
        (byte) 0x95, 0x10, //     Report Count (16)
        0x75, 0x01, //     Report Size (1)
        (byte) 0x81, 0x02, //     Input (Data, Variable, Absolute): the buttons
        0x05, 0x01, //     Usage Page (Generic Desktop)
        0x09, 0x39, //     Usage (Hat switch)
        0x15, 0x01, //     Logical Minimum (1)
        0x25, 0x08, //     Logical Maximum (8)
        0x75, 0x04, //     Report Size (4)
        (byte) 0x95, 0x01, //     Report Count (1)
        (byte) 0x81, 0x42, //     Input (Data, Variable, Absolute, Null state): the hat
        0x75, 0x04, //     Report Size (4)
        (byte) 0x95, 0x01, //     Report Count (1)
        (byte) 0x81, 0x01, //     Input (Constant): padding
        (byte) 0xC0, //   End Collection
        (byte) 0xC0, // End Collection
    };

    public static final int KEYBOARD_REPORT = 8;
    public static final int GAMEPAD_REPORT = 15;

    /**
     * The kind's neutral report - the release state, nothing pressed: the
     * keyboard's all zeros; the gamepad's sticks centred (0x8000, little-
     * endian), triggers 0, buttons 0, hat 0 (centred: outside 1..8, the
     * null state). What a late HID_INPUT becomes ({@link Deadline}).
     */
    public static byte[] neutral(int kind) {
        byte[] r = new byte[reportSize(kind)];
        if (kind == Control.HID_GAMEPAD) {
            // (X, Y, Z, Rz: u16 LE 0x8000 each, bytes 0..7)
            for (int i = 0; i < 4; i++) {
                r[2 * i + 1] = (byte) 0x80;
            }
        }
        return r;
    }

    /** The kind's descriptor (Control.HID_KEYBOARD, HID_GAMEPAD). */
    public static byte[] descriptor(int kind) {
        switch (kind) {
            case Control.HID_KEYBOARD:
                return KEYBOARD.clone();
            case Control.HID_GAMEPAD:
                return GAMEPAD.clone();
            default:
                throw new IllegalArgumentException("hid kind");
        }
    }

    /** The kind's input report's length. */
    public static int reportSize(int kind) {
        switch (kind) {
            case Control.HID_KEYBOARD:
                return KEYBOARD_REPORT;
            case Control.HID_GAMEPAD:
                return GAMEPAD_REPORT;
            default:
                throw new IllegalArgumentException("hid kind");
        }
    }

    /**
     * The device's name, the same each time (Android keeps the keyboard
     * layout the phone's user picks for it by its name and ids).
     */
    public static String name(int kind) {
        return kind == Control.HID_KEYBOARD ? "axross keyboard" : "axross gamepad";
    }

    /**
     * UHID_CREATE2 for a device of {@code kind}: name, phys (the input
     * port, may be null), uniq, the descriptor; BUS_USB, vendor and product
     * 0 (generic: Android's generic key layouts apply).
     */
    public static byte[] create2(int kind, String phys) {
        byte[] desc = descriptor(kind);
        ByteBuffer b = ByteBuffer.allocate(CREATE2_HEADER + desc.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(UHID_CREATE2);
        putString(b, 4, 128, name(kind));
        if (phys != null) {
            putString(b, 4 + 128, 64, phys);
        }
        putString(b, 4 + 192, 64, kind == Control.HID_KEYBOARD ? "axross-keyboard" : "axross-gamepad");
        b.position(4 + 256);
        b.putShort((short) desc.length);
        b.putShort((short) BUS_USB);
        b.putInt(0); // vendor
        b.putInt(0); // product
        b.putInt(0); // version
        b.putInt(0); // country
        b.put(desc);
        return b.array();
    }

    /** UHID_INPUT2 with {@code report}. */
    public static byte[] input2(byte[] report) {
        if (report.length > MAX_DESCRIPTOR) {
            throw new IllegalArgumentException("report");
        }
        ByteBuffer b = ByteBuffer.allocate(6 + report.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(UHID_INPUT2);
        b.putShort((short) report.length);
        b.put(report);
        return b.array();
    }

    /** UHID_DESTROY. */
    public static byte[] destroy() {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(UHID_DESTROY).array();
    }

    /** ASCII, NUL-terminated within {@code max} bytes, at {@code at}. */
    private static void putString(ByteBuffer b, int at, int max, String s) {
        byte[] v = s.getBytes(StandardCharsets.US_ASCII);
        int n = Math.min(v.length, max - 1);
        for (int i = 0; i < n; i++) {
            b.put(at + i, v[i]);
        }
    }
}
