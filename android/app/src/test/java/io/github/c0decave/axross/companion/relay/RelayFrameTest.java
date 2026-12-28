package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import io.github.c0decave.axross.companion.protocol.Frame;
import io.github.c0decave.axross.companion.protocol.Json;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** The relay's codec, against the shared fixture protocol/fixtures/relay.json and by round trip. */
public class RelayFrameTest {
    static Map<String, Object> fixture() throws Exception {
        String dir = System.getProperty("protocol.dir");
        File f = new File(dir == null ? "../../protocol" : dir, "fixtures/relay.json");
        return Json.parseObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return b;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) {
            s.append(String.format("%02x", x));
        }
        return s.toString();
    }

    @SuppressWarnings("unchecked")
    @Test
    public void everyFixtureFrameDecodesToItsFieldsAndEncodesBack() throws Exception {
        List<Object> frames = (List<Object>) fixture().get("frames");
        for (Object o : frames) {
            Map<String, Object> c = (Map<String, Object>) o;
            String name = (String) c.get("name");
            byte[] payload = hex((String) c.get("hex"));
            RelayFrame f = RelayFrame.decode(payload);
            assertEquals(name, c.get("type"), RelayFrame.typeName(f.type));
            assertEquals(name, ((Long) c.get("sid")).intValue(), f.sid);
            byte[] again;
            switch (f.type) {
                case RelayFrame.OPEN:
                    assertEquals(name, ((Long) c.get("port")).intValue(), f.port);
                    assertEquals(name, (long) (Long) c.get("credit"), f.credit);
                    again = RelayFrame.open(f.sid, f.port, 0, f.credit);
                    break;
                case RelayFrame.OPENED:
                    assertEquals(name, c.get("first"), new String[] {"", "STLS", "AUTH", "CNXN"}[f.first]);
                    assertEquals(name, (long) (Long) c.get("credit"), f.credit);
                    again = RelayFrame.opened(f.sid, f.first, f.credit);
                    break;
                case RelayFrame.DATA:
                    if (c.containsKey("data")) {
                        assertEquals(name, c.get("data"), hex(f.data));
                    } else {
                        assertEquals(name, (long) (Long) c.get("data_len"), (long) f.data.length);
                        assertEquals(name, c.get("data_first"), hex(Arrays.copyOfRange(f.data, 0, 4)));
                        assertEquals(name, c.get("data_last"), hex(Arrays.copyOfRange(f.data, f.data.length - 4, f.data.length)));
                    }
                    again = RelayFrame.data(f.sid, f.data, 0, f.data.length);
                    break;
                case RelayFrame.CREDIT:
                    assertEquals(name, (long) (Long) c.get("credit"), f.credit);
                    again = RelayFrame.credit(f.sid, f.credit);
                    break;
                case RelayFrame.FIN:
                    again = RelayFrame.fin(f.sid);
                    break;
                case RelayFrame.RST:
                    assertEquals(name, ((Long) c.get("code")).intValue(), f.code);
                    assertEquals(name, c.get("text"), f.text);
                    again = RelayFrame.rst(f.sid, f.code, f.text);
                    break;
                case RelayFrame.PING:
                case RelayFrame.PONG:
                    long want = new java.math.BigInteger((String) c.get("token"), 16).longValue();
                    assertEquals(name, want, f.token);
                    again = f.type == RelayFrame.PING ? RelayFrame.ping(f.token) : RelayFrame.pong(f.token);
                    break;
                default:
                    throw new AssertionError(name);
            }
            assertArrayEquals(name, payload, again);
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    public void everyFixtureErrorIsRefused() throws Exception {
        List<Object> errors = (List<Object>) fixture().get("errors");
        assertEquals(true, errors.size() > 20);
        for (Object o : errors) {
            Map<String, Object> c = (Map<String, Object>) o;
            try {
                RelayFrame.decode(hex((String) c.get("hex")));
                fail((String) c.get("name"));
            } catch (RelayError expected) {
                // (a protocol error)
            }
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    public void theLimitsOfTheFixtureAreTheCodes() throws Exception {
        Map<String, Object> l = (Map<String, Object>) fixture().get("limits");
        assertEquals((long) RelayLimits.VERSION, l.get("version"));
        assertEquals((long) RelayLimits.FRAME_MAX, l.get("frame_max"));
        assertEquals((long) RelayLimits.MAX_STREAMS, l.get("max_streams"));
        assertEquals((long) RelayLimits.WINDOW_MIN, l.get("window_min"));
        assertEquals((long) RelayLimits.WINDOW_DEFAULT, l.get("window_default"));
        assertEquals((long) RelayLimits.WINDOW_MAX, l.get("window_max"));
        assertEquals(RelayLimits.SILENCE_MIN_MS, l.get("silence_ms_min"));
        assertEquals(RelayLimits.SILENCE_MAX_MS, l.get("silence_ms_max"));
        assertEquals(RelayLimits.FORCE_PING_MS, l.get("force_ping_ms"));
        assertEquals((long) RelayLimits.PING_MISSES, l.get("ping_misses"));
        assertEquals(RelayLimits.HALF_CLOSED_MS, l.get("half_closed_ms"));
        assertEquals((long) RelayLimits.CONNECT_TIMEOUT_MS, l.get("connect_timeout_ms"));
        assertEquals((long) RelayLimits.PORT_MIN, l.get("port_min"));
        assertEquals((long) RelayLimits.RST_TEXT_MAX, l.get("rst_text_max"));
        assertEquals((long) RelayLimits.SID_MAX, l.get("sid_max"));
        Map<String, Object> rate = (Map<String, Object>) l.get("open_rate");
        assertEquals((long) RelayLimits.OPEN_RATE_COUNT, rate.get("count"));
        assertEquals(RelayLimits.OPEN_RATE_WINDOW_MS, rate.get("per_ms"));
    }

    @Test
    public void whateverTextIsGivenTheEncodersRstIsOneTheDecoderTakes() throws Exception {
        for (int c = 0; c <= 0xffff; c++) {
            String text = "a" + (char) c + "b";
            RelayFrame f = RelayFrame.decode(RelayFrame.rst(1, Rst.RESET, text));
            boolean control = c <= 0x1f || (c >= 0x7f && c <= 0x9f);
            if (control) {
                assertEquals("a b", f.text);
            }
        }
        // (a message with a newline, as an exception's might have)
        assertEquals("line one line two", RelayFrame.decode(RelayFrame.rst(1, Rst.RESET, "line one\nline two")).text);
    }

    @Test
    public void controlCharactersAreExactlyC0DelAndC1() throws Exception {
        for (int c = 0; c <= 0x2fff; c++) {
            boolean control = c <= 0x1f || (c >= 0x7f && c <= 0x9f);
            assertEquals("U+" + Integer.toHexString(c), control, RelayFrame.isControl((char) c));
            if (c >= 0xd800 && c <= 0xdfff) {
                continue;
            }
            byte[] body = ("a" + (char) c).getBytes(StandardCharsets.UTF_8);
            byte[] payload = new byte[3 + 1 + body.length];
            payload[0] = RelayFrame.RST;
            payload[2] = 1;
            payload[3] = (byte) Rst.RESET;
            System.arraycopy(body, 0, payload, 4, body.length);
            try {
                RelayFrame.decode(payload);
                assertEquals("U+" + Integer.toHexString(c) + " decoded", false, control);
            } catch (RelayError e) {
                assertEquals("U+" + Integer.toHexString(c) + " refused", true, control);
            }
        }
    }

    @Test
    public void anRstTextOfThreeByteCharactersIsCutBeforeTheCharacterThatDoesNotFit() throws Exception {
        StringBuilder s = new StringBuilder("a");
        for (int i = 0; i < 50; i++) {
            s.append('\u20ac');
        }
        RelayFrame f = RelayFrame.decode(RelayFrame.rst(1, Rst.RESET, s.toString()));
        assertEquals(118, f.text.getBytes(StandardCharsets.UTF_8).length);
    }

    @Test
    public void anRstTextIsCutOnACharacterBoundary() throws Exception {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            s.append('ä');
        }
        RelayFrame f = RelayFrame.decode(RelayFrame.rst(3, Rst.POLICY, s.toString()));
        assertEquals(60, f.text.length());
        assertNull(null);
    }

    @Test
    public void theKindByteWrapsAFrameForTheSealedSession() throws Exception {
        byte[] body = RelayFrame.fin(2);
        byte[] w = Frame.relay(body);
        assertEquals(5 + body.length, w.length);
        assertEquals(Frame.KIND_RELAY, w[4] & 0xff);
        assertEquals(1 + body.length, w[3] & 0xff);
    }

    @Test
    public void everyBytePrefixOfEveryFrameEitherDecodesOrIsAnError() throws Exception {
        byte[][] all = {RelayFrame.open(1, 5555, 0, 65536), RelayFrame.opened(1, 1, 65536),
            RelayFrame.data(1, new byte[] {1, 2, 3}, 0, 3), RelayFrame.credit(1, 5), RelayFrame.fin(1),
            RelayFrame.rst(1, 3, "x"), RelayFrame.ping(9), RelayFrame.pong(9)};
        for (byte[] f : all) {
            for (int n = 0; n <= f.length; n++) {
                try {
                    RelayFrame.decode(Arrays.copyOf(f, n));
                } catch (RelayError e) {
                    // (fine)
                }
            }
        }
    }
}
