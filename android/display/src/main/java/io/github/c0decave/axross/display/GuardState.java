package io.github.c0decave.axross.display;

/**
 * What the guard (a process of its own, {@link Guard}) knows: whether the
 * helper has the display off now. The helper writes one byte down the
 * guard's stdin on each change - '1' off, '0' on again; when that pipe
 * ends (the helper ended, however: a crash, SIGKILL, adbd ending it with
 * the cable or the computer gone) and the last byte said off, the guard
 * turns the display back on. Pure Java (unit-tested on the JVM).
 */
final class GuardState {
    private boolean off;

    void feed(int b) {
        if (b == '1') {
            off = true;
        } else if (b == '0') {
            off = false;
        }
        // (anything else changes nothing)
    }

    /** At the pipe's end: whether the display must be turned on again. */
    boolean restoreAtEnd() {
        return off;
    }
}
