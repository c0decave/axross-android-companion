package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.nio.ByteBuffer;
import org.junit.Test;

/** The wire of docs/ADB-MIRROR.md: every byte vector of the contract, both directions. */
public class WireTest {
    static byte[] hex(String s) {
        String h = s.replace(" ", "");
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        }
        return b;
    }

    private static Control decode(String hex) throws Exception {
        Control c = Control.read(new DataInputStream(new ByteArrayInputStream(hex(hex))));
        if (c == null) {
            throw new AssertionError("no message");
        }
        return c;
    }

    private static void refused(String hex) throws Exception {
        try {
            decode(hex);
            fail(hex + " taken");
        } catch (Control.ProtocolError expected) {
            // ok: BYE "protocol"
        }
    }

    // -- helper -> computer -----------------------------------------------------------------

    @Test
    public void frameVector() {
        byte[] want = hex("04 01 00000003 0000000102030405 090807");
        assertArrayEquals(want, Packets.frame(true, 0x0102030405L, new byte[] {9, 8, 7}, 0, 3));
        // (from the encoder's ByteBuffer, as the helper builds it)
        ByteBuffer buf = ByteBuffer.wrap(new byte[] {1, 9, 8, 7, 1});
        buf.position(1);
        assertArrayEquals(want, Packets.packet(Packets.FRAME, Packets.FLAG_KEY, 0x0102030405L, buf, 3));
        assertEquals(4, buf.position());
    }

    @Test
    public void helloVector() {
        assertArrayEquals(hex("01 00 0000000d 0000000000000000 41584d52 0001 007f 302e332e30"),
                Packets.hello(0x007f, "0.3.0"));
        assertEquals(0x7f, Packets.CAP_VIDEO | Packets.CAP_TOUCH | Packets.CAP_KEYS | Packets.CAP_TEXT
                | Packets.CAP_SCROLL | Packets.CAP_ADAPT | Packets.CAP_CLOCK);
    }

    @Test
    public void formatVector() {
        assertArrayEquals(hex("02 00 00000012 0000000000000000 00000240 00000500 00000438 00000960 005a"),
                Packets.format(576, 1280, 1080, 2400, 90));
    }

    @Test
    public void pongVector() {
        assertArrayEquals(hex("05 00 00000010 0000000000000000 0000000000000007 0000000000000010"),
                Packets.pong(7, 0x10));
    }

    @Test
    public void theOtherPackets() {
        assertArrayEquals(hex("03 01 00000002 0000000000000000 6768"),
                Packets.config(0, new byte[] {0x67, 0x68}, 0, 2));
        assertArrayEquals(hex("04 00 00000001 0000000000000021 41"),
                Packets.frame(false, 0x21, new byte[] {0x41}, 0, 1));
        assertArrayEquals(hex("06 00 0000000c 0000000000000000 0000000a 00000002 00000fa0"),
                Packets.stats(10, 2, 4000));
        assertArrayEquals(hex("06 00 0000000c 0000000000000000 ffffffff 00000000 00000000"),
                Packets.stats(1L << 40, -1, 0));
        assertArrayEquals(hex("07 00 00000007 0000000000000000 656e636f646572"), Packets.bye("encoder"));
        assertArrayEquals(hex("08 00 00000005 0000000000000000 03 6f66 6620"), Packets.error(3, "off "));
        assertEquals(14, Packets.HEADER);
    }

    @Test
    public void theLengthIsBounded() {
        try {
            Packets.packet(Packets.FRAME, 0, 0, new byte[0], 0, Packets.MAX_PAYLOAD + 1);
            fail("too large");
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException expected) {
            // ok
        }
    }

    // -- computer -> helper -----------------------------------------------------------------

    @Test
    public void touchVector() throws Exception {
        String v = "01 0008 00 00 8000 4000 ffff";
        assertArrayEquals(hex(v), Control.touch(0, 0, 0x8000, 0x4000, 0xffff));
        Control c = decode(v);
        assertEquals(Control.TOUCH, c.type);
        assertEquals(Control.TOUCH_DOWN, c.action);
        assertEquals(0, c.pointer);
        assertEquals(0x8000, c.x);
        assertEquals(0x4000, c.y);
        assertEquals(0xffff, c.pressure);
        assertEquals(9, decode("01 0008 02 09 0000 0000 0000").pointer);
        refused("01 0008 04 00 8000 4000 ffff");
        refused("01 0008 00 0a 8000 4000 ffff");
        refused("01 0007 00 00 8000 4000 ff");
        refused("01 0009 00 00 8000 4000 ffff 00");
    }

    @Test
    public void keyVector() throws Exception {
        String v = "02 000d 00 00000004 00000000 00000000";
        assertArrayEquals(hex(v), Control.key(0, 4, 0, 0));
        Control c = decode(v);
        assertEquals(Control.KEY, c.type);
        assertEquals(Control.KEY_DOWN, c.action);
        assertEquals(4, c.keycode);
        assertEquals(0, c.repeat);
        assertEquals(0, c.metaState);
        Control up = decode("02 000d 01 00000042 00000003 00001001");
        assertEquals(Control.KEY_UP, up.action);
        assertEquals(0x42, up.keycode);
        assertEquals(3, up.repeat);
        assertEquals(0x1001, up.metaState);
        refused("02 000d 02 00000004 00000000 00000000");
        refused("02 000d 00 00010000 00000000 00000000");
        refused("02 000d 00 00000004 80000000 00000000");
        refused("02 000c 00 00000004 00000000 000000");
    }

    @Test
    public void textVector() throws Exception {
        String v = "03 0002 6869";
        assertArrayEquals(hex(v), Control.text("hi"));
        assertEquals("hi", decode(v).text);
        assertEquals("grüß 😀", decode(bytesHex(Control.text("grüß 😀"))).text);
        assertEquals("", decode("03 0000").text);
        // not UTF-8, too long
        refused("03 0002 c328");
        refused("03 0001 ff");
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < Control.MAX_TEXT; i++) {
            big.append('a');
        }
        assertEquals(Control.MAX_TEXT, decode(bytesHex(Control.text(big.toString()))).text.length());
        big.append('a');
        refused(bytesHex(Control.text(big.toString())));
    }

    @Test
    public void scrollVector() throws Exception {
        String v = "04 0008 8000 8000 0000 ff80";
        assertArrayEquals(hex(v), Control.scroll(0x8000, 0x8000, 0, -128));
        Control c = decode(v);
        assertEquals(Control.SCROLL, c.type);
        assertEquals(0x8000, c.x);
        assertEquals(0x8000, c.y);
        assertEquals(0, c.hScroll);
        assertEquals(-128, c.vScroll);
        assertEquals(32767, decode("04 0008 0000 0000 7fff 8000").hScroll);
        assertEquals(-32768, decode("04 0008 0000 0000 7fff 8000").vScroll);
        refused("04 0006 8000 8000 0000");
    }

    @Test
    public void keyframeBitrateMaxsizePingByeVectors() throws Exception {
        assertArrayEquals(hex("05 0000"), Control.encode(Control.KEYFRAME, new byte[0]));
        assertEquals(Control.KEYFRAME, decode("05 0000").type);
        refused("05 0001 00");

        assertArrayEquals(hex("06 0004 003d0900"), Control.bitRate(4_000_000));
        assertEquals(4_000_000, decode("06 0004 003d0900").value);
        assertEquals(250_000, decode(bytesHex(Control.bitRate(250_000))).value);
        assertEquals(32_000_000, decode(bytesHex(Control.bitRate(32_000_000))).value);
        refused(bytesHex(Control.bitRate(249_999)));
        refused(bytesHex(Control.bitRate(32_000_001)));
        refused("06 0004 ffffffff");

        assertArrayEquals(hex("07 0002 02d0"), Control.maxSize(720));
        assertEquals(720, decode("07 0002 02d0").value);
        assertEquals(0, decode("07 0002 0000").value);
        assertEquals(320, decode(bytesHex(Control.maxSize(320))).value);
        assertEquals(4096, decode(bytesHex(Control.maxSize(4096))).value);
        refused(bytesHex(Control.maxSize(319)));
        refused(bytesHex(Control.maxSize(4097)));

        assertArrayEquals(hex("08 0008 000000000000002a"), Control.ping(0x2a));
        assertEquals(0x2a, decode("08 0008 000000000000002a").ping);
        assertEquals(-1L, decode("08 0008 ffffffffffffffff").ping);
        refused("08 0004 0000002a");

        assertArrayEquals(hex("09 0000"), Control.encode(Control.BYE, new byte[0]));
        assertEquals(Control.BYE, decode("09 0000").type);
        refused("09 0001 00");
    }

    @Test
    public void unknownTypesAndTheEnd() throws Exception {
        refused("00 0000");
        refused("0a 0000");
        refused("0e 0000"); // DEADLINE without its 8 bytes
        refused("0f 0000");
        refused("ff 0000");
        // the end before a message: null (the computer closed); inside one: EOF
        assertNull(Control.read(new DataInputStream(new ByteArrayInputStream(new byte[0]))));
        try {
            Control.read(new DataInputStream(new ByteArrayInputStream(hex("08 0008 0000"))));
            fail("a cut message");
        } catch (EOFException expected) {
            // ok
        }
        // messages back to back
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(hex("05 0000 08 0008 000000000000002a 09 0000")));
        assertEquals(Control.KEYFRAME, Control.read(in).type);
        assertEquals(Control.PING, Control.read(in).type);
        assertEquals(Control.BYE, Control.read(in).type);
        assertNull(Control.read(in));
    }

    private static String bytesHex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) {
            s.append(String.format("%02x", x & 0xff));
        }
        return s.toString();
    }

    // -- cameras, an app's display, HID ---------------------------------------------------

    @Test
    public void theNewCaps() {
        assertEquals(0x80, Packets.CAP_CAMERA);
        assertEquals(0x100, Packets.CAP_DISPLAY);
        assertEquals(0x200, Packets.CAP_UHID);
        assertArrayEquals(hex("01 00 0000000d 0000000000000000 41584d52 0001 02c1 302e332e30"),
                Packets.hello(Packets.CAP_VIDEO | Packets.CAP_CLOCK | Packets.CAP_CAMERA | Packets.CAP_UHID, "0.3.0"));
    }

    @Test
    public void camerasVector() {
        java.util.List<Cameras.Info> list = java.util.Collections.singletonList(
                new Cameras.Info("0", Args.FACING_BACK, 90, 30, new int[][] {{1920, 1080}, {640, 480}}));
        assertArrayEquals(hex("09 00 00000011 0000000000000000 01 01 30 01 005a 001e 02 0780 0438 0280 01e0"),
                Packets.cameras(list));
        assertArrayEquals(hex("09 00 00000001 0000000000000000 00"),
                Packets.cameras(java.util.Collections.<Cameras.Info>emptyList()));
        // (cut at 16 cameras and 32 sizes each)
        java.util.List<Cameras.Info> many = new java.util.ArrayList<>();
        int[][] sizes = new int[40][];
        for (int i = 0; i < sizes.length; i++) {
            sizes[i] = new int[] {16 + 8 * i, 16};
        }
        for (int i = 0; i < 20; i++) {
            many.add(new Cameras.Info(Integer.toString(i), Args.FACING_EXTERNAL, 0, 60, sizes));
        }
        byte[] p = Packets.cameras(many);
        assertEquals(16, p[Packets.HEADER] & 0xff);
        // first camera: id "0" (1 byte), facing, orientation, fps, then the count
        assertEquals(32, p[Packets.HEADER + 1 + 1 + 1 + 1 + 2 + 2] & 0xff);
    }

    @Test
    public void sourceVector() {
        assertArrayEquals(hex("0a 00 00000006 0000000000000000 01 00000000 30"),
                Packets.source(Args.SOURCE_CAMERA, 0, "0"));
        assertArrayEquals(hex("0a 00 00000014 0000000000000000 02 00000007 636f6d2e6578616d706c652e617070"),
                Packets.source(Args.SOURCE_APP, 7, "com.example.app"));
        assertArrayEquals(hex("0a 00 00000005 0000000000000000 00 00000000"),
                Packets.source(Args.SOURCE_DISPLAY, 0, ""));
    }

    @Test
    public void hidPacketVector() {
        assertArrayEquals(hex("0b 00 00000003 0000000000000000 0001 01"), Packets.hid(1, Packets.HID_OPENED));
        assertArrayEquals(hex("0b 00 00000003 0000000000000000 000f 00"), Packets.hid(15, Packets.HID_CLOSED));
    }

    @Test
    public void cameraControlVector() throws Exception {
        String v = "0a 0006 01 31 0500 02d0";
        assertArrayEquals(hex(v), Control.cameraSwitch("1", 1280, 720));
        Control c = decode(v);
        assertEquals(Control.CAMERA, c.type);
        assertEquals("1", c.cameraId);
        assertEquals(1280, c.width);
        assertEquals(720, c.height);
        Control auto = decode("0a 0006 01 30 0000 0000");
        assertEquals(0, auto.width);
        assertEquals(0, auto.height);
        refused("0a 0006 01 2f 0500 02d0"); // "/" is no camera id
        refused("0a 0005 00 0500 02d0"); // an empty id
        refused("0a 0006 01 31 0500 02d1"); // not a multiple of 8
        refused("0a 0006 01 31 0000 02d0"); // one side 0
        refused("0a 0006 01 31 2008 02d0"); // over 8192
        refused("0a 0007 01 31 0500 02d0 00"); // a byte too many
        refused("0a 0006 05 31 0500 02d0"); // the id's length past the end
    }

    @Test
    public void hidControlVectors() throws Exception {
        assertArrayEquals(hex("0b 0003 0001 01"), Control.hidOpen(1, Control.HID_KEYBOARD));
        Control o = decode("0b 0003 0001 01");
        assertEquals(Control.HID_OPEN, o.type);
        assertEquals(1, o.hidId);
        assertEquals(Control.HID_KEYBOARD, o.hidKind);
        assertEquals(Control.HID_GAMEPAD, decode("0b 0003 0002 02").hidKind);
        refused("0b 0003 0001 03"); // no such kind
        refused("0b 0003 0000 01"); // id 0
        refused("0b 0003 0010 01"); // id 16
        refused("0b 0002 0001");

        String in = "0c 000a 0001 02 00 04 00 00 00 00 00";
        assertArrayEquals(hex(in), Control.hidInput(1, hex("02 00 04 00 00 00 00 00")));
        Control i = decode(in);
        assertEquals(Control.HID_INPUT, i.type);
        assertEquals(1, i.hidId);
        assertArrayEquals(hex("02 00 04 00 00 00 00 00"), i.report);
        refused("0c 0002 0001"); // no report
        StringBuilder big = new StringBuilder("0c 0043 0001");
        for (int k = 0; k < Control.MAX_REPORT + 1; k++) {
            big.append(" 00");
        }
        refused(big.toString());

        assertArrayEquals(hex("0d 0002 0001"), Control.hidClose(1));
        assertEquals(1, decode("0d 0002 0001").hidId);
        refused("0d 0003 0001 00");
    }
}
