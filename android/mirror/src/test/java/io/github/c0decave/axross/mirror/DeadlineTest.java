package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import org.junit.Test;

/**
 * DEADLINE (buddy 0.2.0 robustness review M3, helper side): late input is
 * not done; releases and the other controls always go (docs/ADB-MIRROR.md,
 * "Late input").
 */
public class DeadlineTest {
    private static Control read(byte[] message) throws Exception {
        return Control.read(new DataInputStream(new ByteArrayInputStream(message)));
    }

    @Test
    public void theWire() throws Exception {
        assertEquals(0x0E, Control.DEADLINE);
        assertEquals(0x400, Packets.CAP_DEADLINE);
        assertArrayEquals(WireTest.hex("0e 0008 0000000102030405"), Control.deadline(0x0102030405L));
        Control c = read(WireTest.hex("0e 0008 0000000102030405"));
        assertEquals(Control.DEADLINE, c.type);
        assertEquals(0x0102030405L, c.deadline);
        // (u64: the top bit is a value, not a sign)
        assertEquals(-1L, read(WireTest.hex("0e 0008 ffffffffffffffff")).deadline);
        for (String bad : new String[] {"0e 0000", "0e 0007 00000000000000", "0e 0009 000000000000000000"}) {
            try {
                read(WireTest.hex(bad));
                throw new AssertionError(bad + " taken");
            } catch (Control.ProtocolError expected) {
                // ok: BYE "protocol"
            }
        }
        // (HELLO with every cap this helper may set, deadline among them)
        assertArrayEquals(WireTest.hex("01 00 0000000d 0000000000000000 41584d52 0001 0440 302e332e30"),
                Packets.hello(Packets.CAP_CLOCK | Packets.CAP_DEADLINE, "0.3.0"));
    }

    @Test
    public void withoutADeadlineNothingIsLate() {
        Deadline d = new Deadline();
        assertFalse(d.past(Long.MAX_VALUE));
        assertEquals(Deadline.DO, d.decide(touch(Control.TOUCH_DOWN), Long.MAX_VALUE));
        assertEquals(Deadline.DO, d.decide(hidInput(), Long.MAX_VALUE));
        assertEquals(0, d.late());
    }

    @Test
    public void theDeadlineHoldsForWhatFollowsUntilTheNext() {
        Deadline d = new Deadline();
        d.set(1_000);
        assertFalse(d.past(999));
        assertFalse(d.past(1_000));
        assertTrue(d.past(1_001));
        assertEquals(Deadline.DO, d.decide(touch(Control.TOUCH_DOWN), 1_000));
        assertEquals(Deadline.DROP, d.decide(touch(Control.TOUCH_DOWN), 1_001));
        // (a later DEADLINE: in time again)
        d.set(5_000);
        assertEquals(Deadline.DO, d.decide(touch(Control.TOUCH_MOVE), 1_001));
        assertEquals(1, d.late());
        // (unsigned: a deadline past 2^63 is far ahead, not behind)
        d.set(-1L);
        assertFalse(d.past(Long.MAX_VALUE));
        d.set(Long.MAX_VALUE);
        assertTrue(d.past(Long.MIN_VALUE));
    }

    @Test
    public void eachTypeLateAndInTime() {
        int[][] late = {
            {Control.TOUCH, Control.TOUCH_DOWN, Deadline.DROP},
            {Control.TOUCH, Control.TOUCH_MOVE, Deadline.DROP},
            {Control.TOUCH, Control.TOUCH_UP, Deadline.DO},
            {Control.TOUCH, Control.TOUCH_CANCEL, Deadline.DO},
            {Control.KEY, Control.KEY_DOWN, Deadline.DROP},
            {Control.KEY, Control.KEY_UP, Deadline.DO},
            {Control.TEXT, 0, Deadline.DROP},
            {Control.SCROLL, 0, Deadline.DROP},
            {Control.HID_INPUT, 0, Deadline.NEUTRAL},
            {Control.PING, 0, Deadline.DO},
            {Control.BITRATE, 0, Deadline.DO},
            {Control.MAXSIZE, 0, Deadline.DO},
            {Control.KEYFRAME, 0, Deadline.DO},
            {Control.CAMERA, 0, Deadline.DO},
            {Control.HID_OPEN, 0, Deadline.DO},
            {Control.HID_CLOSE, 0, Deadline.DO},
            {Control.BYE, 0, Deadline.DO},
            {Control.DEADLINE, 0, Deadline.DO},
        };
        for (int[] t : late) {
            String what = "type " + t[0] + " action " + t[1];
            assertEquals(what, t[2], Deadline.decide(t[0], t[1], true));
            assertEquals(what, Deadline.DO, Deadline.decide(t[0], t[1], false));
        }
    }

    @Test
    public void lateMessagesAreCounted() throws Exception {
        Deadline d = new Deadline();
        d.set(10);
        assertEquals(Deadline.DROP, d.decide(read(Control.key(Control.KEY_DOWN, 4, 0, 0)), 11));
        assertEquals(Deadline.DO, d.decide(read(Control.key(Control.KEY_UP, 4, 0, 0)), 11));
        assertEquals(Deadline.DROP, d.decide(read(Control.text("hi")), 11));
        assertEquals(Deadline.DROP, d.decide(read(Control.scroll(0, 0, 0, 128)), 11));
        assertEquals(Deadline.NEUTRAL, d.decide(hidInput(), 11));
        assertEquals(Deadline.DO, d.decide(read(Control.ping(1)), 11));
        assertEquals(4, d.late());
    }

    @Test
    public void neutralReportsAreTheReleaseState() {
        assertArrayEquals(new byte[8], Hid.neutral(Control.HID_KEYBOARD));
        // sticks X, Y, Z, Rz 0x8000 LE; triggers 0; buttons 0; hat 0 (centred)
        assertArrayEquals(WireTest.hex("0080 0080 0080 0080 0000 0000 0000 00"), Hid.neutral(Control.HID_GAMEPAD));
        assertEquals(Hid.reportSize(Control.HID_KEYBOARD), Hid.neutral(Control.HID_KEYBOARD).length);
        assertEquals(Hid.reportSize(Control.HID_GAMEPAD), Hid.neutral(Control.HID_GAMEPAD).length);
    }

    private static Control touch(int action) {
        try {
            return read(Control.touch(action, 0, 0x8000, 0x8000, 0xffff));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static Control hidInput() {
        try {
            return read(Control.hidInput(1, new byte[8]));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
