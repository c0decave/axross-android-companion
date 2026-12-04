package io.github.c0decave.axross.audio;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * The wire (docs/ADB-AUDIO.md, "Wire"; all integers big-endian). Plain
 * Java: the byte vectors are unit-tested here and in axross-android-buddy.
 *
 * <p>Helper to computer: {@code u8 type | u8 flags | u32 length | u64
 * pts_us | payload}. Computer to helper: {@code u8 type | u16 length |
 * payload}.
 */
public final class Wire {
    public static final int HEADER = 14;

    public static final int HELLO = 0x01;
    public static final int FORMAT = 0x02;
    public static final int PCM = 0x03;
    public static final int PONG = 0x04;
    public static final int STATS = 0x05;
    public static final int BYE = 0x06;

    /** PCM: packets were dropped on the phone before this one. */
    public static final int FLAG_GAP = 0x01;

    public static final int CAP_PLAYBACK = 0x01;
    public static final int CAP_SUBMIX = 0x02;
    public static final int CAP_CLOCK = 0x04;

    public static final int SOURCE_PLAYBACK = 1;
    public static final int SOURCE_SUBMIX = 2;
    public static final int ENCODING_S16LE = 1;

    /** The protocol HELLO names. */
    public static final int PROTOCOL = 1;

    /** Control messages (computer to helper). */
    public static final int CTL_PING = 0x01;
    public static final int CTL_BYE = 0x02;

    private Wire() {
    }

    /** A packet: header and payload[off, off + len). */
    public static byte[] packet(int type, int flags, long pts, byte[] payload, int off, int len) {
        byte[] out = new byte[HEADER + len];
        out[0] = (byte) type;
        out[1] = (byte) flags;
        putInt(out, 2, len);
        putLong(out, 6, pts);
        System.arraycopy(payload, off, out, HEADER, len);
        return out;
    }

    public static byte[] packet(int type, byte[] payload) {
        return packet(type, 0, 0, payload, 0, payload.length);
    }

    /** HELLO: "AXAU", u16 protocol, u16 caps, the version as UTF-8. */
    public static byte[] hello(int caps, String version) {
        byte[] v = version.getBytes(StandardCharsets.UTF_8);
        byte[] p = new byte[8 + v.length];
        p[0] = 'A';
        p[1] = 'X';
        p[2] = 'A';
        p[3] = 'U';
        putShort(p, 4, PROTOCOL);
        putShort(p, 6, caps);
        System.arraycopy(v, 0, p, 8, v.length);
        return packet(HELLO, p);
    }

    /** FORMAT: u32 rate, u8 channels, u8 encoding, u8 source, u8 keep. */
    public static byte[] format(int rate, int channels, int source, boolean keep) {
        byte[] p = new byte[8];
        putInt(p, 0, rate);
        p[4] = (byte) channels;
        p[5] = (byte) ENCODING_S16LE;
        p[6] = (byte) source;
        p[7] = (byte) (keep ? 1 : 0);
        return packet(FORMAT, p);
    }

    /** PONG: u64 the PING's value, u64 the helper's clock (us). */
    public static byte[] pong(long echo, long nowUs) {
        byte[] p = new byte[16];
        putLong(p, 0, echo);
        putLong(p, 8, nowUs);
        return packet(PONG, p);
    }

    /** STATS: u32 PCM packets sent, u32 PCM packets dropped (since the start). */
    public static byte[] stats(int sent, int dropped) {
        byte[] p = new byte[8];
        putInt(p, 0, sent);
        putInt(p, 4, dropped);
        return packet(STATS, p);
    }

    /** BYE: the reason, a short word ("capture", "read", "protocol", "client"). */
    public static byte[] bye(String reason) {
        return packet(BYE, reason.getBytes(StandardCharsets.UTF_8));
    }

    /** A control message from the computer. */
    public static final class Control {
        public final int type;
        /** PING's value (0 for BYE). */
        public final long value;

        Control(int type, long value) {
            this.type = type;
            this.value = value;
        }
    }

    /** The control message was not one this helper takes (BYE "protocol"). */
    public static final class ProtocolError extends IOException {
        private static final long serialVersionUID = 1L;

        ProtocolError(String what) {
            super(what);
        }
    }

    /**
     * The next control message; null at the end of the stream. A bad
     * length or an unknown type: {@link ProtocolError}.
     */
    public static Control readControl(DataInputStream in) throws IOException {
        int type = in.read();
        if (type < 0) {
            return null;
        }
        int len;
        try {
            len = in.readUnsignedShort();
        } catch (EOFException e) {
            return null;
        }
        switch (type) {
            case CTL_PING:
                if (len != 8) {
                    throw new ProtocolError("ping length");
                }
                return new Control(type, in.readLong());
            case CTL_BYE:
                if (len != 0) {
                    throw new ProtocolError("bye length");
                }
                return new Control(type, 0);
            default:
                throw new ProtocolError("type");
        }
    }

    static void putShort(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 8);
        b[at + 1] = (byte) v;
    }

    static void putInt(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 24);
        b[at + 1] = (byte) (v >>> 16);
        b[at + 2] = (byte) (v >>> 8);
        b[at + 3] = (byte) v;
    }

    static void putLong(byte[] b, int at, long v) {
        for (int i = 0; i < 8; i++) {
            b[at + i] = (byte) (v >>> (56 - 8 * i));
        }
    }
}
