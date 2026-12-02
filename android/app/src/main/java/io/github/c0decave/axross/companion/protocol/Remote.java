package io.github.c0decave.axross.companion.protocol;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Revision 3's requests (docs/PROTOCOL.md, section 11): the screen stream
 * and input. Plain Java like the rest of this package: what a client sends
 * is checked here, before anything reaches the phone.
 */
public final class Remote {
    private Remote() {
    }

    public static final String CODEC_H264 = "h264";
    public static final String CODEC_JPEG = "jpeg";

    /** MEDIA frame types. */
    public static final int TYPE_CONFIG = 1;
    public static final int TYPE_H264 = 2;
    public static final int TYPE_JPEG = 3;
    /** MEDIA flag: a picture that decodes on its own (a sync frame, every JPEG). */
    public static final int FLAG_KEY = 0x01;

    /** At most this many MEDIA frames wait for the writer; more are dropped. */
    public static final int MAX_QUEUED_MEDIA = 6;
    public static final long MAX_QUEUED_MEDIA_BYTES = 8L * 1024 * 1024;

    /** Input requests per second and session. */
    public static final int INPUTS_PER_SECOND = 50;
    /** clipboard.set requests per second and session. */
    public static final int CLIPBOARD_PER_SECOND = 2;
    public static final int MAX_POINTS = 64;
    public static final int MAX_COORD = 100_000;
    public static final int MAX_INPUT_TEXT = 10_000;
    /** The longest text clipboard.set takes (UTF-16 units). */
    public static final int MAX_CLIPBOARD = 100_000;

    /** Revision 5: screen.adapt calls per second and session. */
    public static final int ADAPTS_PER_SECOND = 4;
    /** Revision 5: input.touch events per second and session (a budget apart from the other input's). */
    public static final int TOUCHES_PER_SECOND = 240;
    /** Revision 5: a MEDIA frame that waited longer than this for the writer is dropped. */
    public static final long MAX_MEDIA_AGE_MS = 200;
    public static final List<String> TOUCH_ACTIONS = Collections.unmodifiableList(Arrays.asList(
            "down", "move", "up", "cancel"));

    public static final List<String> GLOBAL_ACTIONS = Collections.unmodifiableList(Arrays.asList(
            "back", "home", "recents", "notifications", "quick_settings", "power_dialog",
            "lock_screen", "screenshot"));

    /** screen.start's parameters. */
    public static final class ScreenStart {
        public final String codec;
        /** The longer side in pixels; 0: the display's own size. */
        public final int maxSize;
        public final int bitRate;
        public final int maxFps;
        /** JPEG quality. */
        public final int quality;

        ScreenStart(String codec, int maxSize, int bitRate, int maxFps, int quality) {
            this.codec = codec;
            this.maxSize = maxSize;
            this.bitRate = bitRate;
            this.maxFps = maxFps;
            this.quality = quality;
        }
    }

    /** A point in display pixels (of the current rotation). */
    public static final class Point {
        public final int x;
        public final int y;

        Point(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    /** A tap (one point, short), a long press (one point) or a swipe (2..64). */
    public static final class Gesture {
        public final List<Point> points;
        public final long durationMs;

        Gesture(List<Point> points, long durationMs) {
            this.points = points;
            this.durationMs = durationMs;
        }
    }

    /**
     * Revision 5: screen.adapt's parameters; -1 where a value was not given
     * (it stays as it is).
     */
    public static final class Adapt {
        public final int bitRate;
        public final int maxSize;
        public final int maxFps;

        Adapt(int bitRate, int maxSize, int maxFps) {
            this.bitRate = bitRate;
            this.maxSize = maxSize;
            this.maxFps = maxFps;
        }

        /**
         * The values in force after this call, from those in force before
         * ({bit_rate, max_size, max_fps}).
         */
        public int[] applyTo(int bitRate, int maxSize, int maxFps) {
            return new int[] {
                this.bitRate >= 0 ? this.bitRate : bitRate,
                this.maxSize >= 0 ? this.maxSize : maxSize,
                this.maxFps >= 0 ? this.maxFps : maxFps,
            };
        }
    }

    /** Revision 5: one event of a touch stroke (input.touch). */
    public static final class Touch {
        /** "down", "move", "up" or "cancel". */
        public final String action;
        public final Point point;

        Touch(String action, Point point) {
            this.action = action;
            this.point = point;
        }
    }

    public static final class Global {
        public final String action;

        Global(String action) {
            this.action = action;
        }
    }

    public static final class TextInput {
        public final String text;
        public final boolean append;
        /**
         * Revision 4: the focused field's name (input.focus) the text is
         * meant for; another field has the focus now: refused, focus_changed.
         * Null: any.
         */
        public final String field;

        TextInput(String text, boolean append) {
            this(text, append, null);
        }

        TextInput(String text, boolean append, String field) {
            this.text = text;
            this.append = append;
            this.field = field;
        }
    }

    /** Whether the method is one of revision 3's. */
    public static boolean handles(String method) {
        return method.startsWith("screen.") || method.startsWith("input.") || method.equals("clipboard.set");
    }

    /** The opt-in a method needs ("screen", "control"). */
    public static String optIn(String method) {
        if (method.startsWith("clipboard.")) {
            return "clipboard";
        }
        return method.startsWith("input.") ? "control" : "screen";
    }

    static Object parse(String method, Params p) throws RequestException {
        switch (method) {
            case "screen.prepare":
            case "screen.stop":
            case "screen.keyframe":
            case "screen.clock":
                return Requests.NONE;
            case "screen.adapt":
                return adapt(p);
            case "input.touch":
                return new Touch(p.reqEnum("action", TOUCH_ACTIONS.toArray(new String[0])),
                        point(p.reqList("point", 2, 2), "point"));
            case "screen.start": {
                String codec = p.optEnum("codec", CODEC_H264, CODEC_H264, CODEC_JPEG);
                int maxSize = p.optInt("max_size", 1280, 0, 4096);
                if (maxSize != 0 && maxSize < 320) {
                    throw RequestException.bad("max_size", "max_size must be 0 or 320..4096");
                }
                return new ScreenStart(codec, maxSize,
                        p.optInt("bit_rate", 4_000_000, 250_000, 32_000_000),
                        p.optInt("max_fps", 30, 1, 60),
                        p.optInt("quality", 70, 10, 95));
            }
            case "input.tap":
                return new Gesture(Collections.singletonList(point(p.reqList("point", 2, 2), "point")), 50);
            case "input.long_press":
                return new Gesture(Collections.singletonList(point(p.reqList("point", 2, 2), "point")),
                        p.optLong("duration_ms", 600, 400, 10_000));
            case "input.swipe": {
                List<Object> raw = p.reqList("points", 2, MAX_POINTS);
                List<Point> points = new ArrayList<>(raw.size());
                for (Object o : raw) {
                    if (!(o instanceof List)) {
                        throw RequestException.bad("points", "points must be [x, y] pairs");
                    }
                    points.add(point((List<?>) o, "points"));
                }
                return new Gesture(Collections.unmodifiableList(points), p.optLong("duration_ms", 300, 1, 10_000));
            }
            case "input.global":
                return new Global(p.reqEnum("action", GLOBAL_ACTIONS.toArray(new String[0])));
            case "clipboard.set":
                return new TextInput(text(p, MAX_CLIPBOARD), false);
            case "input.text": {
                String text = p.reqString("text", 1, MAX_INPUT_TEXT);
                for (int i = 0; i < text.length(); i++) {
                    char c = text.charAt(i);
                    if (c == 0) {
                        throw RequestException.bad("text", "text contains NUL");
                    }
                    if (Character.isHighSurrogate(c)) {
                        if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) {
                            throw RequestException.bad("text", "text contains an unpaired surrogate");
                        }
                        i++;
                    } else if (Character.isLowSurrogate(c)) {
                        throw RequestException.bad("text", "text contains an unpaired surrogate");
                    }
                }
                String field = p.optString("field", 32, 32);
                if (field != null && !Messenger.hex(field)) {
                    throw RequestException.bad("field", "field must be 32 hex digits");
                }
                return new TextInput(text, "append".equals(p.optEnum("mode", "set", "set", "append")), field);
            }
            default:
                throw new RequestException(ErrorCode.UNKNOWN_METHOD, "no such method");
        }
    }

    /**
     * screen.adapt {[bit_rate: 250000..32000000], [max_size: 0 or
     * 320..4096], [max_fps: 1..60]} - the bounds of screen.start.
     */
    private static Adapt adapt(Params p) throws RequestException {
        int bitRate = p.has("bit_rate") ? p.optInt("bit_rate", -1, 250_000, 32_000_000) : -1;
        int maxSize = -1;
        if (p.has("max_size")) {
            maxSize = p.optInt("max_size", -1, 0, 4096);
            if (maxSize != 0 && maxSize < 320) {
                throw RequestException.bad("max_size", "max_size must be 0 or 320..4096");
            }
        }
        int maxFps = p.has("max_fps") ? p.optInt("max_fps", -1, 1, 60) : -1;
        return new Adapt(bitRate, maxSize, maxFps);
    }

    /** A text of 1..max UTF-16 units, no NUL, no unpaired surrogate. */
    private static String text(Params p, int max) throws RequestException {
        String text = p.reqString("text", 1, max);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == 0) {
                throw RequestException.bad("text", "text contains NUL");
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1))) {
                    throw RequestException.bad("text", "text contains an unpaired surrogate");
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                throw RequestException.bad("text", "text contains an unpaired surrogate");
            }
        }
        return text;
    }

    /**
     * Every point inside a display of {@code width} x {@code height} pixels
     * (0 <= x < width, 0 <= y < height); a display of unknown size (0)
     * refuses all (buddy review 1, L16).
     */
    public static void checkInside(Gesture g, int width, int height) throws RequestException {
        for (Point p : g.points) {
            if (p.x >= width || p.y >= height) {
                throw RequestException.bad(g.points.size() == 1 ? "point" : "points",
                        "outside the display (" + width + "x" + height + ")");
            }
        }
    }

    /** One point inside the display, as {@link #checkInside(Gesture, int, int)} (revision 5: input.touch). */
    public static void checkInside(Point p, int width, int height, String field) throws RequestException {
        if (p.x >= width || p.y >= height) {
            throw RequestException.bad(field, "outside the display (" + width + "x" + height + ")");
        }
    }

    /** [x, y]: integers 0..100000 (the companion checks them against the display). */
    private static Point point(List<?> xy, String field) throws RequestException {
        if (xy.size() != 2 || !(xy.get(0) instanceof Long) || !(xy.get(1) instanceof Long)) {
            throw RequestException.bad(field, field + " must be [x, y] integers");
        }
        long x = (Long) xy.get(0);
        long y = (Long) xy.get(1);
        if (x < 0 || y < 0 || x > MAX_COORD || y > MAX_COORD) {
            throw RequestException.bad(field, field + " out of range");
        }
        return new Point((int) x, (int) y);
    }

    /**
     * At most {@link #INPUTS_PER_SECOND} requests in any second (one per
     * session; the clock injectable for the tests).
     */
    public static final class InputLimiter {
        private final RateLimiter.Clock clock;
        private final int perSecond;
        private final ArrayDeque<Long> times = new ArrayDeque<>();

        public InputLimiter(RateLimiter.Clock clock) {
            this(clock, INPUTS_PER_SECOND);
        }

        public InputLimiter(RateLimiter.Clock clock, int perSecond) {
            this.clock = clock;
            this.perSecond = perSecond;
        }

        /** @return 0 when taken, else the milliseconds to wait */
        public synchronized long tryAcquire() {
            long now = clock.nowMs();
            while (!times.isEmpty() && now - times.peekFirst() >= 1000) {
                times.pollFirst();
            }
            if (times.size() >= perSecond) {
                return Math.max(1, 1000 - (now - times.peekFirst()));
            }
            times.addLast(now);
            return 0;
        }
    }

    /**
     * The size a stream gets: the display's, scaled so that the longer side
     * is at most {@code maxSize} (0: not scaled), both sides even (encoders
     * want that) and at least 2.
     *
     * @return {width, height}
     */
    public static int[] streamSize(int width, int height, int maxSize) {
        if (width < 2 || height < 2) {
            throw new IllegalArgumentException("display size");
        }
        double scale = 1.0;
        int longer = Math.max(width, height);
        if (maxSize > 0 && longer > maxSize) {
            scale = (double) maxSize / longer;
        }
        int w = Math.max(2, (int) Math.round(width * scale) & ~1);
        int h = Math.max(2, (int) Math.round(height * scale) & ~1);
        return new int[] {w, h};
    }
}
