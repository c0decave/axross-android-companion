package io.github.c0decave.axross.companion.relay;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * One relay frame (docs/PROTOCOL.md, section 14): the payload of an inner frame of kind 0x10
 * (inside SEALED): {@code type u8 | sid u16 | body}, all big-endian. This class is the codec; the
 * rules about streams and credit are the {@link RelayMux}'s.
 */
public final class RelayFrame {
    public static final int OPEN = 1;
    public static final int OPENED = 2;
    public static final int DATA = 3;
    public static final int CREDIT = 4;
    public static final int FIN = 5;
    public static final int RST = 6;
    public static final int PING = 7;
    public static final int PONG = 8;

    /** OPENED.first: what adbd said first. */
    public static final int FIRST_STLS = 1;
    public static final int FIRST_AUTH = 2;
    public static final int FIRST_CNXN = 3;

    private static final int HEAD = 3;

    public final int type;
    public final int sid;
    /** OPEN: the port. */
    public final int port;
    /** OPENED: STLS 1, AUTH 2, CNXN 3. */
    public final int first;
    /** OPEN, OPENED: the initial credit; CREDIT: the bytes given back. */
    public final long credit;
    /** DATA: the bytes. */
    public final byte[] data;
    /** RST: the code and text. */
    public final int code;
    public final String text;
    /** PING, PONG. */
    public final long token;

    private RelayFrame(int type, int sid, int port, int first, long credit, byte[] data, int code, String text,
            long token) {
        this.type = type;
        this.sid = sid;
        this.port = port;
        this.first = first;
        this.credit = credit;
        this.data = data;
        this.code = code;
        this.text = text;
        this.token = token;
    }

    public static String typeName(int type) {
        switch (type) {
            case OPEN:
                return "OPEN";
            case OPENED:
                return "OPENED";
            case DATA:
                return "DATA";
            case CREDIT:
                return "CREDIT";
            case FIN:
                return "FIN";
            case RST:
                return "RST";
            case PING:
                return "PING";
            case PONG:
                return "PONG";
            default:
                return "type " + type;
        }
    }

    // -- encoding -----------------------------------------------------------------------------

    private static ByteBuffer buf(int type, int sid, int body) {
        if (sid < 0 || sid > RelayLimits.SID_MAX) {
            throw new IllegalArgumentException("sid");
        }
        ByteBuffer b = ByteBuffer.allocate(HEAD + body);
        b.put((byte) type).putShort((short) sid);
        return b;
    }

    private static void u32(long v) {
        if (v < 0 || v > 0xffffffffL) {
            throw new IllegalArgumentException("u32");
        }
    }

    public static byte[] open(int sid, int port, int flags, long credit) {
        u32(credit);
        if (port < 1 || port > 0xffff || flags < 0 || flags > 255) {
            throw new IllegalArgumentException("port or flags");
        }
        return buf(OPEN, sid, 7).putShort((short) port).put((byte) flags).putInt((int) credit).array();
    }

    public static byte[] opened(int sid, int first, long credit) {
        u32(credit);
        return buf(OPENED, sid, 5).put((byte) first).putInt((int) credit).array();
    }

    public static byte[] data(int sid, byte[] src, int off, int len) {
        if (len < 1 || len > RelayLimits.FRAME_MAX) {
            throw new IllegalArgumentException("data length");
        }
        return buf(DATA, sid, len).put(src, off, len).array();
    }

    public static byte[] credit(int sid, long n) {
        u32(n);
        return buf(CREDIT, sid, 4).putInt((int) n).array();
    }

    public static byte[] fin(int sid) {
        return buf(FIN, sid, 0).array();
    }

    public static byte[] rst(int sid, int code, String text) {
        byte[] t = text == null ? new byte[0] : clean(text).getBytes(StandardCharsets.UTF_8);
        if (t.length > RelayLimits.RST_TEXT_MAX) {
            // (cut on a character boundary)
            int n = RelayLimits.RST_TEXT_MAX;
            while (n > 0 && (t[n] & 0xc0) == 0x80) {
                n--;
            }
            t = java.util.Arrays.copyOf(t, n);
        }
        return buf(RST, sid, 1 + t.length).put((byte) code).put(t).array();
    }

    /** The text as the peer's decoder takes it: every control character (see {@link #isControl}) becomes a space. */
    static String clean(String text) {
        StringBuilder b = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            b.append(isControl(c) ? ' ' : c);
        }
        return b.toString();
    }

    /** "Control character" in an RST text, exactly: U+0000..U+001F, U+007F, U+0080..U+009F. */
    static boolean isControl(char c) {
        return c <= 0x1f || (c >= 0x7f && c <= 0x9f);
    }

    public static byte[] ping(long token) {
        return buf(PING, 0, 8).putLong(token).array();
    }

    public static byte[] pong(long token) {
        return buf(PONG, 0, 8).putLong(token).array();
    }

    // -- decoding -----------------------------------------------------------------------------

    /**
     * Reads a frame's payload, strictly: exact lengths, no reserved bits, the sid rules of each type.
     *
     * @throws RelayError what is wrong, as a rule of the protocol
     */
    public static RelayFrame decode(byte[] p) throws RelayError {
        if (p == null || p.length < HEAD) {
            throw new RelayError("relay frame shorter than its header");
        }
        if (p.length > HEAD + RelayLimits.FRAME_MAX) {
            throw new RelayError("relay frame larger than " + (HEAD + RelayLimits.FRAME_MAX));
        }
        ByteBuffer b = ByteBuffer.wrap(p);
        int type = b.get() & 0xff;
        int sid = b.getShort() & 0xffff;
        int body = p.length - HEAD;
        switch (type) {
            case OPEN: {
                need(type, body == 7, "OPEN body is 7 bytes");
                stream(type, sid);
                int port = b.getShort() & 0xffff;
                int flags = b.get() & 0xff;
                long credit = b.getInt() & 0xffffffffL;
                need(type, flags == 0, "OPEN flags are reserved");
                need(type, port != 0, "OPEN port 0");
                need(type, credit >= RelayLimits.FRAME_COST_MIN, "OPEN credit below one frame's cost");
                return new RelayFrame(type, sid, port, 0, credit, null, 0, null, 0);
            }
            case OPENED: {
                need(type, body == 5, "OPENED body is 5 bytes");
                stream(type, sid);
                int first = b.get() & 0xff;
                long credit = b.getInt() & 0xffffffffL;
                need(type, first >= FIRST_STLS && first <= FIRST_CNXN, "OPENED first unknown");
                need(type, credit >= RelayLimits.FRAME_COST_MIN, "OPENED credit below one frame's cost");
                return new RelayFrame(type, sid, 0, first, credit, null, 0, null, 0);
            }
            case DATA: {
                need(type, body >= 1 && body <= RelayLimits.FRAME_MAX, "DATA is 1.." + RelayLimits.FRAME_MAX + " bytes");
                stream(type, sid);
                byte[] d = new byte[body];
                b.get(d);
                return new RelayFrame(type, sid, 0, 0, 0, d, 0, null, 0);
            }
            case CREDIT: {
                need(type, body == 4, "CREDIT body is 4 bytes");
                stream(type, sid);
                long n = b.getInt() & 0xffffffffL;
                need(type, n >= 1, "CREDIT 0");
                return new RelayFrame(type, sid, 0, 0, n, null, 0, null, 0);
            }
            case FIN:
                need(type, body == 0, "FIN has no body");
                stream(type, sid);
                return new RelayFrame(type, sid, 0, 0, 0, null, 0, null, 0);
            case RST: {
                need(type, body >= 1 && body <= 1 + RelayLimits.RST_TEXT_MAX, "RST body is 1.." + (1 + RelayLimits.RST_TEXT_MAX));
                stream(type, sid);
                int code = b.get() & 0xff;
                need(type, Rst.valid(code), "RST code unknown");
                byte[] t = new byte[body - 1];
                b.get(t);
                return new RelayFrame(type, sid, 0, 0, 0, null, code, text(t), 0);
            }
            case PING:
            case PONG: {
                need(type, body == 8, typeName(type) + " body is 8 bytes");
                need(type, sid == 0, typeName(type) + " is on stream 0");
                return new RelayFrame(type, 0, 0, 0, 0, null, 0, null, b.getLong());
            }
            default:
                throw new RelayError("unknown relay frame type " + type);
        }
    }

    private static void need(int type, boolean ok, String rule) throws RelayError {
        if (!ok) {
            throw new RelayError(typeName(type) + ": " + rule);
        }
    }

    private static void stream(int type, int sid) throws RelayError {
        if (sid == 0) {
            throw new RelayError(typeName(type) + " on stream 0");
        }
    }

    /** UTF-8 without control characters, or an error. */
    private static String text(byte[] t) throws RelayError {
        try {
            String s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(t)).toString();
            for (int i = 0; i < s.length(); i++) {
                if (isControl(s.charAt(i))) {
                    throw new RelayError("RST text holds a control character");
                }
            }
            return s;
        } catch (CharacterCodingException e) {
            throw new RelayError("RST text is not UTF-8");
        }
    }
}
