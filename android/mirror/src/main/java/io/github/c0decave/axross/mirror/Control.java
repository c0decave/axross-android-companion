package io.github.c0decave.axross.mirror;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * One control message from the computer (docs/ADB-MIRROR.md, "Wire"):
 *
 * <pre>
 * u8 type | u16 length | payload[length]   (big-endian)
 * </pre>
 *
 * Every length and value is checked; anything else is a {@link
 * ProtocolError} (the helper then says BYE "protocol" and ends). Plain Java
 * (unit-tested on the JVM against the byte vectors).
 */
public final class Control {
    public static final int TOUCH = 0x01;
    public static final int KEY = 0x02;
    public static final int TEXT = 0x03;
    public static final int SCROLL = 0x04;
    public static final int KEYFRAME = 0x05;
    public static final int BITRATE = 0x06;
    public static final int MAXSIZE = 0x07;
    public static final int PING = 0x08;
    public static final int BYE = 0x09;
    /** source=camera: another camera or size (the encoder restarts). */
    public static final int CAMERA = 0x0A;
    /** A HID device of the session: opened, a report, closed (/dev/uhid). */
    public static final int HID_OPEN = 0x0B;
    public static final int HID_INPUT = 0x0C;
    public static final int HID_CLOSE = 0x0D;
    /**
     * The deadline of the input that follows (until the next DEADLINE): u64
     * microseconds of the helper's clock, System.nanoTime() / 1000 (PONG's);
     * see {@link Deadline}.
     */
    public static final int DEADLINE = 0x0E;

    /** HID devices: ids 1..MAX_HID_ID; the kinds the helper knows (its own descriptors, {@link Hid}). */
    public static final int MAX_HID_ID = 15;
    public static final int HID_KEYBOARD = 1;
    public static final int HID_GAMEPAD = 2;
    /** The longest report taken (the kinds' reports are shorter). */
    public static final int MAX_REPORT = 64;

    /** TOUCH's actions. */
    public static final int TOUCH_DOWN = 0;
    public static final int TOUCH_UP = 1;
    public static final int TOUCH_MOVE = 2;
    public static final int TOUCH_CANCEL = 3;
    /** Pointer ids 0..9. */
    public static final int MAX_POINTERS = 10;
    /** KEY's actions. */
    public static final int KEY_DOWN = 0;
    public static final int KEY_UP = 1;
    public static final int MAX_KEYCODE = 0xffff;
    public static final int MAX_TEXT = 4096;

    /** A message that breaks the rules: the session ends. */
    public static final class ProtocolError extends Exception {
        private static final long serialVersionUID = 1L;

        ProtocolError(String what) {
            super(what);
        }
    }

    public final int type;
    /** TOUCH: action, pointer id; KEY: action. */
    public final int action;
    public final int pointer;
    /** TOUCH, SCROLL: fractions of the display (0..65535). */
    public final int x;
    public final int y;
    /** TOUCH: 0..65535 (65535 = 1.0). */
    public final int pressure;
    /** KEY. */
    public final int keycode;
    public final int repeat;
    public final int metaState;
    /** TEXT. */
    public final String text;
    /** SCROLL: the amounts times 128. */
    public final int hScroll;
    public final int vScroll;
    /** BITRATE: bits per second; MAXSIZE: the longer side (0: the display's). */
    public final int value;
    /** PING. */
    public final long ping;
    /** CAMERA: the camera's id; its size (0 x 0: the helper picks one by max_size). */
    public final String cameraId;
    public final int width;
    public final int height;
    /** HID_*: the device's id; HID_OPEN: its kind; HID_INPUT: the report. */
    public final int hidId;
    public final int hidKind;
    public final byte[] report;
    /** DEADLINE: microseconds of the helper's clock (an unsigned 64-bit value). */
    public final long deadline;

    private Control(int type, int action, int pointer, int x, int y, int pressure, int keycode, int repeat,
            int metaState, String text, int hScroll, int vScroll, int value, long ping) {
        this(type, action, pointer, x, y, pressure, keycode, repeat, metaState, text, hScroll, vScroll, value, ping,
                null, 0, 0, 0, 0, null, 0);
    }

    private Control(int type, int action, int pointer, int x, int y, int pressure, int keycode, int repeat,
            int metaState, String text, int hScroll, int vScroll, int value, long ping, String cameraId, int width,
            int height, int hidId, int hidKind, byte[] report, long deadline) {
        this.type = type;
        this.action = action;
        this.pointer = pointer;
        this.x = x;
        this.y = y;
        this.pressure = pressure;
        this.keycode = keycode;
        this.repeat = repeat;
        this.metaState = metaState;
        this.text = text;
        this.hScroll = hScroll;
        this.vScroll = vScroll;
        this.value = value;
        this.ping = ping;
        this.cameraId = cameraId;
        this.width = width;
        this.height = height;
        this.hidId = hidId;
        this.hidKind = hidKind;
        this.report = report;
        this.deadline = deadline;
    }

    private static Control camera(String id, int width, int height) {
        return new Control(CAMERA, 0, 0, 0, 0, 0, 0, 0, 0, null, 0, 0, 0, 0, id, width, height, 0, 0, null, 0);
    }

    private static Control hid(int type, int id, int kind, byte[] report) {
        return new Control(type, 0, 0, 0, 0, 0, 0, 0, 0, null, 0, 0, 0, 0, null, 0, 0, id, kind, report, 0);
    }

    private static Control deadlineOf(long us) {
        return new Control(DEADLINE, 0, 0, 0, 0, 0, 0, 0, 0, null, 0, 0, 0, 0, null, 0, 0, 0, 0, null, us);
    }

    private static Control simple(int type) {
        return new Control(type, 0, 0, 0, 0, 0, 0, 0, 0, null, 0, 0, 0, 0);
    }

    /**
     * The next message, or null at the end of the stream before one began
     * (the computer closed the connection).
     *
     * @throws EOFException when the stream ends inside a message
     */
    public static Control read(DataInputStream in) throws IOException, ProtocolError {
        int type = in.read();
        if (type < 0) {
            return null;
        }
        int length = in.readUnsignedShort();
        byte[] payload = new byte[length];
        in.readFully(payload);
        return decode(type, payload);
    }

    /** One message from its type and payload. */
    public static Control decode(int type, byte[] p) throws ProtocolError {
        ByteBuffer b = ByteBuffer.wrap(p);
        switch (type) {
            case TOUCH: {
                length(p, 8);
                int action = b.get() & 0xff;
                int pointer = b.get() & 0xff;
                if (action > TOUCH_CANCEL) {
                    throw new ProtocolError("touch action");
                }
                if (pointer >= MAX_POINTERS) {
                    throw new ProtocolError("pointer id");
                }
                int x = b.getShort() & 0xffff;
                int y = b.getShort() & 0xffff;
                int pressure = b.getShort() & 0xffff;
                return new Control(type, action, pointer, x, y, pressure, 0, 0, 0, null, 0, 0, 0, 0);
            }
            case KEY: {
                length(p, 13);
                int action = b.get() & 0xff;
                long keycode = b.getInt() & 0xffffffffL;
                long repeat = b.getInt() & 0xffffffffL;
                int meta = b.getInt();
                if (action > KEY_UP) {
                    throw new ProtocolError("key action");
                }
                if (keycode > MAX_KEYCODE) {
                    throw new ProtocolError("keycode");
                }
                if (repeat > Integer.MAX_VALUE) {
                    throw new ProtocolError("repeat");
                }
                return new Control(type, action, 0, 0, 0, 0, (int) keycode, (int) repeat, meta, null, 0, 0, 0, 0);
            }
            case TEXT: {
                if (p.length > MAX_TEXT) {
                    throw new ProtocolError("text too long");
                }
                String text;
                try {
                    text = StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(b)
                            .toString();
                } catch (CharacterCodingException e) {
                    throw new ProtocolError("text is not UTF-8");
                }
                return new Control(type, 0, 0, 0, 0, 0, 0, 0, 0, text, 0, 0, 0, 0);
            }
            case SCROLL: {
                length(p, 8);
                int x = b.getShort() & 0xffff;
                int y = b.getShort() & 0xffff;
                int h = b.getShort();
                int v = b.getShort();
                return new Control(type, 0, 0, x, y, 0, 0, 0, 0, null, h, v, 0, 0);
            }
            case KEYFRAME:
            case BYE:
                length(p, 0);
                return simple(type);
            case BITRATE: {
                length(p, 4);
                long rate = b.getInt() & 0xffffffffL;
                if (rate < Args.MIN_BIT_RATE || rate > Args.MAX_BIT_RATE) {
                    throw new ProtocolError("bit rate");
                }
                return new Control(type, 0, 0, 0, 0, 0, 0, 0, 0, null, 0, 0, (int) rate, 0);
            }
            case MAXSIZE: {
                length(p, 2);
                int size = b.getShort() & 0xffff;
                if (size != 0 && (size < 320 || size > 4096)) {
                    throw new ProtocolError("max size");
                }
                return new Control(type, 0, 0, 0, 0, 0, 0, 0, 0, null, 0, 0, size, 0);
            }
            case PING:
                length(p, 8);
                return new Control(type, 0, 0, 0, 0, 0, 0, 0, 0, null, 0, 0, 0, b.getLong());
            case CAMERA: {
                if (p.length < 1) {
                    throw new ProtocolError("length");
                }
                int n = b.get() & 0xff;
                length(p, 1 + n + 4);
                byte[] id = new byte[n];
                b.get(id);
                String cameraId = new String(id, StandardCharsets.US_ASCII);
                if (!Args.CAMERA_ID.matcher(cameraId).matches()) {
                    throw new ProtocolError("camera id");
                }
                int w = b.getShort() & 0xffff;
                int h = b.getShort() & 0xffff;
                boolean auto = w == 0 && h == 0;
                if (!auto && (w < 16 || h < 16 || w > 8192 || h > 8192 || w % 8 != 0 || h % 8 != 0)) {
                    throw new ProtocolError("camera size");
                }
                return camera(cameraId, w, h);
            }
            case HID_OPEN: {
                length(p, 3);
                int id = hidId(b);
                int kind = b.get() & 0xff;
                if (kind != HID_KEYBOARD && kind != HID_GAMEPAD) {
                    throw new ProtocolError("hid kind");
                }
                return hid(type, id, kind, null);
            }
            case HID_INPUT: {
                if (p.length < 3 || p.length > 2 + MAX_REPORT) {
                    throw new ProtocolError("length");
                }
                int id = hidId(b);
                byte[] report = new byte[p.length - 2];
                b.get(report);
                return hid(type, id, 0, report);
            }
            case HID_CLOSE:
                length(p, 2);
                return hid(type, hidId(b), 0, null);
            case DEADLINE:
                length(p, 8);
                return deadlineOf(b.getLong());
            default:
                throw new ProtocolError("unknown type");
        }
    }

    private static int hidId(ByteBuffer b) throws ProtocolError {
        int id = b.getShort() & 0xffff;
        if (id < 1 || id > MAX_HID_ID) {
            throw new ProtocolError("hid id");
        }
        return id;
    }

    private static void length(byte[] p, int want) throws ProtocolError {
        if (p.length != want) {
            throw new ProtocolError("length");
        }
    }

    // -- encoders: what the computer sends (the tests, and the docs' vectors) ----------------

    public static byte[] encode(int type, byte[] payload) {
        if (payload.length > 0xffff) {
            throw new IllegalArgumentException("payload too large");
        }
        byte[] out = new byte[3 + payload.length];
        out[0] = (byte) type;
        Packets.putU16(out, 1, payload.length);
        System.arraycopy(payload, 0, out, 3, payload.length);
        return out;
    }

    public static byte[] touch(int action, int pointer, int x, int y, int pressure) {
        byte[] p = new byte[8];
        p[0] = (byte) action;
        p[1] = (byte) pointer;
        Packets.putU16(p, 2, x);
        Packets.putU16(p, 4, y);
        Packets.putU16(p, 6, pressure);
        return encode(TOUCH, p);
    }

    public static byte[] key(int action, long keycode, long repeat, long metaState) {
        byte[] p = new byte[13];
        p[0] = (byte) action;
        Packets.putU32(p, 1, keycode);
        Packets.putU32(p, 5, repeat);
        Packets.putU32(p, 9, metaState);
        return encode(KEY, p);
    }

    public static byte[] text(String text) {
        return encode(TEXT, text.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] scroll(int x, int y, int h, int v) {
        byte[] p = new byte[8];
        Packets.putU16(p, 0, x);
        Packets.putU16(p, 2, y);
        Packets.putU16(p, 4, h);
        Packets.putU16(p, 6, v);
        return encode(SCROLL, p);
    }

    public static byte[] bitRate(long bitsPerSecond) {
        byte[] p = new byte[4];
        Packets.putU32(p, 0, bitsPerSecond);
        return encode(BITRATE, p);
    }

    public static byte[] maxSize(int size) {
        byte[] p = new byte[2];
        Packets.putU16(p, 0, size);
        return encode(MAXSIZE, p);
    }

    public static byte[] ping(long value) {
        byte[] p = new byte[8];
        Packets.putU64(p, 0, value);
        return encode(PING, p);
    }

    public static byte[] cameraSwitch(String id, int width, int height) {
        byte[] i = id.getBytes(StandardCharsets.US_ASCII);
        byte[] p = new byte[1 + i.length + 4];
        p[0] = (byte) i.length;
        System.arraycopy(i, 0, p, 1, i.length);
        Packets.putU16(p, 1 + i.length, width);
        Packets.putU16(p, 3 + i.length, height);
        return encode(CAMERA, p);
    }

    public static byte[] hidOpen(int id, int kind) {
        byte[] p = new byte[3];
        Packets.putU16(p, 0, id);
        p[2] = (byte) kind;
        return encode(HID_OPEN, p);
    }

    public static byte[] hidInput(int id, byte[] report) {
        byte[] p = new byte[2 + report.length];
        Packets.putU16(p, 0, id);
        System.arraycopy(report, 0, p, 2, report.length);
        return encode(HID_INPUT, p);
    }

    public static byte[] hidClose(int id) {
        byte[] p = new byte[2];
        Packets.putU16(p, 0, id);
        return encode(HID_CLOSE, p);
    }

    /** DEADLINE: microseconds of the helper's clock (System.nanoTime() / 1000). */
    public static byte[] deadline(long us) {
        byte[] p = new byte[8];
        Packets.putU64(p, 0, us);
        return encode(DEADLINE, p);
    }
}
