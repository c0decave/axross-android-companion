package io.github.c0decave.axross.companion;

/**
 * While the stream waits for a key frame (at its start, after a drop) the
 * encoder is asked again every {@link #AGAIN_MS}: a request can be lost (a
 * rotation under way, an encoder that lets one go), and the safety key
 * frame is 10 s away. Thread-safe: the encoder's thread and a client's
 * {@code screen.keyframe} both ask.
 */
final class KeyRequests {
    static final long AGAIN_MS = 500;

    private long lastMs;
    private boolean asked;

    /** A request went now. */
    synchronized void asked(long nowMs) {
        lastMs = nowMs;
        asked = true;
    }

    /** Whether to ask again now (never asked, or {@link #AGAIN_MS} since). */
    synchronized boolean due(long nowMs) {
        return !asked || nowMs - lastMs >= AGAIN_MS;
    }
}
