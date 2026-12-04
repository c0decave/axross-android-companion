package io.github.c0decave.axross.display;

/**
 * The lines the computer sends (docs/ADB-DISPLAY.md, "Lines"): one word
 * each. Pure Java (unit-tested on the JVM).
 */
final class Commands {
    static final int UNKNOWN = 0;
    static final int OFF = 1;
    static final int ON = 2;
    static final int STATE = 3;
    static final int QUIT = 4;

    /** The longest line taken; a longer one is unknown. */
    static final int MAX_LINE = 64;

    private Commands() {
    }

    static int parse(String line) {
        if (line == null || line.length() > MAX_LINE) {
            return UNKNOWN;
        }
        switch (line.trim()) {
            case "off":
                return OFF;
            case "on":
                return ON;
            case "state":
                return STATE;
            case "quit":
                return QUIT;
            default:
                return UNKNOWN;
        }
    }
}
