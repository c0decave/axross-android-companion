package io.github.c0decave.axross.clipboard;

/** The lines on stdin and stdout (docs/ADB-CLIPBOARD.md, "Lines"). Pure Java. */
final class Wire {
    static final int BAD = 0;
    static final int GET = 1;
    static final int SET_TEXT = 2;
    static final int WATCH = 3;
    static final int QUIT = 4;

    /** What every line of the helper starts with. */
    static final String MARK = "@C ";

    static final class Command {
        final int kind;
        /** GET: the stamp of the sensitive clip to give (-1: none). */
        final long reveal;
        /** SET_TEXT: the bytes that follow. */
        final int length;
        final boolean secret;
        final boolean on;

        private Command(int kind, long reveal, int length, boolean secret, boolean on) {
            this.kind = kind;
            this.reveal = reveal;
            this.length = length;
            this.secret = secret;
            this.on = on;
        }
    }

    private static Command of(int kind) {
        return new Command(kind, -1, 0, false, false);
    }

    static Command parse(String line) {
        if (line == null) {
            return of(BAD);
        }
        switch (line) {
            case "get":
                return of(GET);
            case "quit":
                return of(QUIT);
            case "watch on":
                return new Command(WATCH, -1, 0, false, true);
            case "watch off":
                return of(WATCH);
            default:
                break;
        }
        int space = line.lastIndexOf(' ');
        if (space < 0) {
            return of(BAD);
        }
        String head = line.substring(0, space);
        long n = number(line.substring(space + 1));
        if (n < 0) {
            return of(BAD);
        }
        if (head.equals("get reveal")) {
            return new Command(GET, n, 0, false, false);
        }
        boolean secret = head.equals("settext-secret");
        if ((secret || head.equals("settext")) && n <= ClipRules.MAX_SET_BYTES) {
            return new Command(SET_TEXT, -1, (int) n, secret, false);
        }
        return of(BAD);
    }

    /** A decimal number of at most 18 digits, else -1. */
    private static long number(String s) {
        if (s.isEmpty() || s.length() > 18) {
            return -1;
        }
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') {
                return -1;
            }
        }
        return Long.parseLong(s);
    }

    static String clip(long stamp, String what) {
        return MARK + "CLIP " + stamp + " " + what;
    }

    static String text(long stamp, String also, int length) {
        return clip(stamp, "text " + also + " " + length);
    }

    static String image(long stamp, String mime, int length) {
        return clip(stamp, "image " + mime + " " + length);
    }

    private Wire() {
    }
}
