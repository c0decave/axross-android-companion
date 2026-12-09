package io.github.c0decave.axross.companion;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** The encoder's bring-up: retried whole, once, without the latency keys; nothing leaked. */
public class EncoderBringUpTest {
    private static final Map<String, Number> LATENCY = Collections.singletonMap("latency", 1);
    private static final Map<String, Number> BASICS = Collections.singletonMap("bitrate", 1);

    /** A fake encoder failing at one step (null: none). */
    private static final class Fake implements EncoderBringUp.Encoder {
        final String failAt;
        final List<String> steps = new ArrayList<>();
        Map<String, Number> keys;
        boolean surface;
        boolean released;

        Fake(String failAt) {
            this.failAt = failAt;
        }

        private void step(String s) throws IOException {
            steps.add(s);
            if (s.equals(failAt)) {
                if (s.equals("configure")) {
                    throw new IllegalArgumentException("refused at " + s);
                }
                if (s.equals("surface")) {
                    throw new IOException("refused at " + s);
                }
                throw new IllegalStateException("refused at " + s);
            }
        }

        @Override
        public void configure(Map<String, Number> k) throws IOException {
            keys = k;
            step("configure");
        }

        @Override
        public void createInputSurface() throws IOException {
            step("surface");
            surface = true;
        }

        @Override
        public void start() throws IOException {
            step("start");
        }

        @Override
        public void release() {
            released = true;
            surface = false;
        }
    }

    private static final class Factory implements EncoderBringUp.Factory {
        final List<Fake> made = new ArrayList<>();
        final String[] failAt;

        Factory(String... failAt) {
            this.failAt = failAt;
        }

        @Override
        public EncoderBringUp.Encoder create() {
            Fake f = new Fake(made.size() < failAt.length ? failAt[made.size()] : null);
            made.add(f);
            return f;
        }
    }

    @Test
    public void theLatencySettingsTakenNoRetry() throws IOException {
        Factory make = new Factory();
        List<Exception> refused = new ArrayList<>();
        EncoderBringUp.Encoder e = EncoderBringUp.start(make, LATENCY, BASICS, refused::add);
        assertEquals(1, make.made.size());
        assertSame(make.made.get(0), e);
        assertSame(LATENCY, make.made.get(0).keys);
        assertEquals(Arrays.asList("configure", "surface", "start"), make.made.get(0).steps);
        assertTrue(refused.isEmpty());
        assertTrue(!make.made.get(0).released);
    }

    @Test
    public void aFailureAtAnyStepIsRetriedOnceWithAFreshEncoderWithoutTheLatencyKeys() throws IOException {
        for (String step : new String[] {"configure", "surface", "start"}) {
            Factory make = new Factory(step);
            List<Exception> refused = new ArrayList<>();
            EncoderBringUp.Encoder e = EncoderBringUp.start(make, LATENCY, BASICS, refused::add);
            assertEquals(step, 2, make.made.size());
            Fake first = make.made.get(0);
            Fake second = make.made.get(1);
            // the failed one released, surface and all
            assertTrue(step, first.released);
            assertTrue(step, !first.surface);
            assertSame(LATENCY, first.keys);
            // the fresh one with the basics, started, kept
            assertSame(step, second, e);
            assertSame(BASICS, second.keys);
            assertEquals(Arrays.asList("configure", "surface", "start"), second.steps);
            assertTrue(!second.released);
            assertEquals(1, refused.size());
        }
    }

    @Test
    public void bothFailingThrowsAndLeavesNothing() {
        Factory make = new Factory("start", "configure");
        try {
            EncoderBringUp.start(make, LATENCY, BASICS, e -> { });
            fail("started");
        } catch (IOException | RuntimeException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("configure"));
        }
        assertEquals(2, make.made.size());
        for (Fake f : make.made) {
            assertTrue(f.released);
            assertTrue(!f.surface);
        }
    }

    @Test
    public void anEncoderThatCannotBeMadeIsRetriedToo() throws IOException {
        int[] calls = {0};
        Fake ok = new Fake(null);
        EncoderBringUp.Encoder e = EncoderBringUp.start(() -> {
            if (calls[0]++ == 0) {
                throw new IOException("no encoder");
            }
            return ok;
        }, LATENCY, BASICS, x -> { });
        assertSame(ok, e);
        assertSame(BASICS, ok.keys);
    }
}
