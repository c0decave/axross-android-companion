package io.github.c0decave.axross.companion;

import java.io.IOException;
import java.util.Map;

/**
 * An encoder brought up whole - made, configured, its input surface made,
 * started - with the latency settings, and where any step of that fails,
 * once more with a fresh encoder without them (as the mirror helper's
 * VideoEncoder.create). A realtime priority is refused at {@code start()}
 * rather than at {@code configure()} (resource planning: a video call or
 * the camera holds a realtime codec), so the whole bring-up is retried, not
 * only the configure. A failed attempt's encoder and surface are released
 * before the next one. Pure Java: the tests bring up a fake.
 */
final class EncoderBringUp {
    /** One encoder (a MediaCodec on the phone). */
    interface Encoder {
        void configure(Map<String, Number> keys) throws IOException;

        void createInputSurface() throws IOException;

        void start() throws IOException;

        /** Stops and releases it and the input surface made (any state). */
        void release();
    }

    interface Factory {
        Encoder create() throws IOException;
    }

    interface Refused {
        void refused(Exception e);
    }

    private EncoderBringUp() {
    }

    /**
     * A started encoder: with {@code withLatency}, else (any step failed)
     * a fresh one with {@code basics}. Throws the second failure; nothing
     * is left unreleased.
     */
    static Encoder start(Factory make, Map<String, Number> withLatency, Map<String, Number> basics,
            Refused refused) throws IOException {
        try {
            return attempt(make, withLatency);
        } catch (IOException | RuntimeException e) {
            refused.refused(e);
        }
        return attempt(make, basics);
    }

    private static Encoder attempt(Factory make, Map<String, Number> keys) throws IOException {
        Encoder e = make.create();
        try {
            e.configure(keys);
            e.createInputSurface();
            e.start();
            return e;
        } catch (IOException | RuntimeException x) {
            e.release();
            throw x;
        }
    }
}
