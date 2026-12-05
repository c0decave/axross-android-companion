package io.github.c0decave.axross.mirror;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * The helper's packets to the computer (docs/ADB-MIRROR.md, "Wire"), all
 * integers big-endian:
 *
 * <pre>
 * u8 type | u8 flags | u32 length | u64 pts_us | payload[length]   (14-byte header, length &lt;= 16 MiB)
 * </pre>
 *
 * Plain Java (unit-tested on the JVM against the byte vectors).
 */
public final class Packets {
    public static final int HELLO = 0x01;
    public static final int FORMAT = 0x02;
    public static final int CONFIG = 0x03;
    public static final int FRAME = 0x04;
    public static final int PONG = 0x05;
    public static final int STATS = 0x06;
    public static final int BYE = 0x07;
    public static final int ERROR = 0x08;
    /** source=camera: the phone's cameras (once, after HELLO). */
    public static final int CAMERAS = 0x09;
    /** What is captured now (before the first FORMAT, and again when it changes). */
    public static final int SOURCE = 0x0A;
    /** A HID device of the session opened or closed. */
    public static final int HID = 0x0B;

    /** FRAME: a key frame; CONFIG: always set. */
    public static final int FLAG_KEY = 0x01;
    public static final int HEADER = 14;
    public static final int MAX_PAYLOAD = 16 * 1024 * 1024;

    /** HELLO's magic, "AXMR", and the wire's version. */
    public static final byte[] MAGIC = {'A', 'X', 'M', 'R'};
    public static final int PROTOCOL = 1;

    /** HELLO's capability bits. */
    public static final int CAP_VIDEO = 1;
    public static final int CAP_TOUCH = 1 << 1;
    public static final int CAP_KEYS = 1 << 2;
    public static final int CAP_TEXT = 1 << 3;
    public static final int CAP_SCROLL = 1 << 4;
    /** BITRATE and MAXSIZE. */
    public static final int CAP_ADAPT = 1 << 5;
    /** PING. */
    public static final int CAP_CLOCK = 1 << 6;
    /** The source is a camera (CAMERAS, CAMERA). */
    public static final int CAP_CAMERA = 1 << 7;
    /** The source is a display of the session's own (an app on it; input goes there). */
    public static final int CAP_DISPLAY = 1 << 8;
    /** /dev/uhid could be opened (HID_OPEN, HID_INPUT, HID_CLOSE). */
    public static final int CAP_UHID = 1 << 9;
    /** DEADLINE: late input is not done (always; {@link Deadline}). */
    public static final int CAP_DEADLINE = 1 << 10;

    /** HID's events. */
    public static final int HID_CLOSED = 0;
    public static final int HID_OPENED = 1;

    /** At most this many cameras, and sizes per camera, in CAMERAS. */
    public static final int MAX_CAMERAS = 16;
    public static final int MAX_SIZES = 32;

    private Packets() {
    }

    /** A packet: the header, then {@code length} bytes of {@code payload} from {@code offset}. */
    public static byte[] packet(int type, int flags, long ptsUs, byte[] payload, int offset, int length) {
        byte[] out = header(type, flags, ptsUs, length);
        System.arraycopy(payload, offset, out, HEADER, length);
        return out;
    }

    /** A packet whose payload is the next {@code length} bytes of {@code src} (its position moves on). */
    public static byte[] packet(int type, int flags, long ptsUs, ByteBuffer src, int length) {
        byte[] out = header(type, flags, ptsUs, length);
        src.get(out, HEADER, length);
        return out;
    }

    private static byte[] header(int type, int flags, long ptsUs, int length) {
        if (type < 1 || type > 255 || flags < 0 || flags > 255) {
            throw new IllegalArgumentException("type or flags");
        }
        if (length < 0 || length > MAX_PAYLOAD) {
            throw new IllegalArgumentException("payload too large");
        }
        byte[] out = new byte[HEADER + length];
        out[0] = (byte) type;
        out[1] = (byte) flags;
        putU32(out, 2, length);
        putU64(out, 6, ptsUs);
        return out;
    }

    public static byte[] hello(int caps, String version) {
        byte[] v = version.getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[8 + v.length];
        System.arraycopy(MAGIC, 0, p, 0, 4);
        putU16(p, 4, PROTOCOL);
        putU16(p, 6, caps);
        System.arraycopy(v, 0, p, 8, v.length);
        return packet(HELLO, 0, 0, p, 0, p.length);
    }

    /** The stream's size, the display's (in its rotation) and the rotation in degrees. */
    public static byte[] format(int streamWidth, int streamHeight, int displayWidth, int displayHeight, int rotation) {
        byte[] p = new byte[18];
        putU32(p, 0, streamWidth);
        putU32(p, 4, streamHeight);
        putU32(p, 8, displayWidth);
        putU32(p, 12, displayHeight);
        putU16(p, 16, rotation);
        return packet(FORMAT, 0, 0, p, 0, p.length);
    }

    public static byte[] config(long ptsUs, byte[] data, int offset, int length) {
        return packet(CONFIG, FLAG_KEY, ptsUs, data, offset, length);
    }

    public static byte[] frame(boolean key, long ptsUs, byte[] data, int offset, int length) {
        return packet(FRAME, key ? FLAG_KEY : 0, ptsUs, data, offset, length);
    }

    /** The PING's value back, and the helper's clock (System.nanoTime() / 1000). */
    public static byte[] pong(long echo, long nowUs) {
        byte[] p = new byte[16];
        putU64(p, 0, echo);
        putU64(p, 8, nowUs);
        return packet(PONG, 0, 0, p, 0, p.length);
    }

    /** Frames sent and dropped (since the start), and the last two seconds' kbit/s; each capped at 2^32-1. */
    public static byte[] stats(long sent, long dropped, long kbps) {
        byte[] p = new byte[12];
        putU32(p, 0, cap(sent));
        putU32(p, 4, cap(dropped));
        putU32(p, 8, cap(kbps));
        return packet(STATS, 0, 0, p, 0, p.length);
    }

    public static byte[] bye(String reason) {
        byte[] r = reason.getBytes(StandardCharsets.UTF_8);
        return packet(BYE, 0, 0, r, 0, r.length);
    }

    /** A control message ({@code controlType}) could not be done; the session goes on. */
    public static byte[] error(int controlType, String text) {
        byte[] t = text.getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[1 + t.length];
        p[0] = (byte) controlType;
        System.arraycopy(t, 0, p, 1, t.length);
        return packet(ERROR, 0, 0, p, 0, p.length);
    }

    /**
     * CAMERAS: u8 count, then per camera u8 id length, the id (ASCII), u8
     * facing (0 front, 1 back, 2 external), u16 sensor orientation (degrees),
     * u16 highest frame rate, u8 size count, that many u16 width, u16 height.
     * Cut at {@link #MAX_CAMERAS} cameras and {@link #MAX_SIZES} sizes each.
     */
    public static byte[] cameras(java.util.List<Cameras.Info> list) {
        java.io.ByteArrayOutputStream p = new java.io.ByteArrayOutputStream();
        int n = Math.min(list.size(), MAX_CAMERAS);
        p.write(n);
        for (int i = 0; i < n; i++) {
            Cameras.Info c = list.get(i);
            byte[] id = c.id.getBytes(StandardCharsets.US_ASCII);
            p.write(id.length);
            p.write(id, 0, id.length);
            p.write(c.facing);
            writeU16(p, c.orientation);
            writeU16(p, c.maxFps);
            int sizes = Math.min(c.sizes.length, MAX_SIZES);
            p.write(sizes);
            for (int s = 0; s < sizes; s++) {
                writeU16(p, c.sizes[s][0]);
                writeU16(p, c.sizes[s][1]);
            }
        }
        byte[] b = p.toByteArray();
        return packet(CAMERAS, 0, 0, b, 0, b.length);
    }

    /**
     * SOURCE: u8 kind (Args.SOURCE_*), u32 the display shown (0 the main
     * one, the new display's id; 0 for a camera), then its name as UTF-8
     * (the camera's id, the app's package; empty for the main display).
     */
    public static byte[] source(int kind, int displayId, String name) {
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[5 + n.length];
        p[0] = (byte) kind;
        putU32(p, 1, displayId & 0xffffffffL);
        System.arraycopy(n, 0, p, 5, n.length);
        return packet(SOURCE, 0, 0, p, 0, p.length);
    }

    /** HID: u16 the device's id, u8 event (HID_OPENED, HID_CLOSED). */
    public static byte[] hid(int id, int event) {
        byte[] p = new byte[3];
        putU16(p, 0, id);
        p[2] = (byte) event;
        return packet(HID, 0, 0, p, 0, p.length);
    }

    private static void writeU16(java.io.ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static long cap(long v) {
        return Math.max(0, Math.min(0xffffffffL, v));
    }

    static void putU16(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 8);
        b[at + 1] = (byte) v;
    }

    static void putU32(byte[] b, int at, long v) {
        b[at] = (byte) (v >>> 24);
        b[at + 1] = (byte) (v >>> 16);
        b[at + 2] = (byte) (v >>> 8);
        b[at + 3] = (byte) v;
    }

    static void putU64(byte[] b, int at, long v) {
        putU32(b, at, v >>> 32);
        putU32(b, at + 4, v & 0xffffffffL);
    }

    /** The packet's type (for the queue). */
    public static int type(byte[] packet) {
        return packet[0] & 0xff;
    }
}
