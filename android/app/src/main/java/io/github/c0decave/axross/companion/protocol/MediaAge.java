package io.github.c0decave.axross.companion.protocol;

/**
 * Revision 5 (docs/PROTOCOL.md, section 13): the session writer's rule for
 * MEDIA frames that waited too long. A frame older than the limit when the
 * writer takes it is dropped; after such a drop every frame that is not a
 * key frame is dropped too, until a key frame goes (an H.264 delta after a
 * gap decodes to garbage; a JPEG is always a key frame). The stream learns
 * of the drop and asks the encoder for a key frame. Plain Java, one writer
 * thread calls it; the times come from the caller (tests set them).
 */
public final class MediaAge {
    /** Write the frame. */
    public static final int SEND = 0;
    /** Dropped: it waited too long (the stream should ask for a key frame). */
    public static final int DROP_AGED = 1;
    /** Dropped: a delta after a drop, before the next key frame. */
    public static final int DROP_UNTIL_KEY = 2;

    private final long maxAgeMs;
    private boolean needKey;

    public MediaAge(long maxAgeMs) {
        if (maxAgeMs < 0) {
            throw new IllegalArgumentException("maxAgeMs");
        }
        this.maxAgeMs = maxAgeMs;
    }

    /**
     * What the writer does with the frame at the head of its queue.
     *
     * @param queuedAtMs when the frame was queued
     * @param key whether it decodes on its own (flags bit 0)
     * @param nowMs the writer's clock now
     */
    public int take(long queuedAtMs, boolean key, long nowMs) {
        if (nowMs - queuedAtMs > maxAgeMs) {
            needKey = true;
            return DROP_AGED;
        }
        if (needKey) {
            if (!key) {
                return DROP_UNTIL_KEY;
            }
            needKey = false;
        }
        return SEND;
    }

    /** Whether deltas are being dropped until a key frame. */
    public boolean waitingForKey() {
        return needKey;
    }
}
