package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** The wake lock's policy (docs/ARCHITECTURE.md, "The relay's lifecycle"): minimal, always with a timeout, released when idle. */
public class WakeLockPolicyTest {
    private static final class Fake implements WakeLockPolicy.Lock {
        final List<String> calls = new ArrayList<>();

        @Override
        public void acquire(long timeoutMs) {
            calls.add("acquire " + timeoutMs);
        }

        @Override
        public void release() {
            calls.add("release");
        }
    }

    private static final long MIN = 60_000L;

    @Test
    public void noStreamNoLock() {
        Fake f = new Fake();
        WakeLockPolicy p = new WakeLockPolicy(f);
        p.update(0, 0, 0);
        p.update(0, 500, MIN);
        assertTrue(f.calls.isEmpty());
        assertFalse(p.held());
    }

    @Test
    public void aStreamTakesTheLockWithATimeoutAndTheLastOneReleasesIt() {
        Fake f = new Fake();
        WakeLockPolicy p = new WakeLockPolicy(f);
        p.update(1, 0, 0);
        assertEquals("[acquire " + WakeLockPolicy.TIMEOUT_MS + "]", f.calls.toString());
        assertTrue(p.held());
        // (not taken twice while it is fresh)
        p.update(2, 10, 1000);
        p.update(1, 20, 2000);
        assertEquals(1, f.calls.size());
        p.update(0, 20, 3000);
        assertEquals("release", f.calls.get(1));
        assertFalse(p.held());
        p.update(0, 20, 4000);
        assertEquals(2, f.calls.size());
    }

    @Test
    public void dataFlowingRenewsItBeforeItLapses() {
        Fake f = new Fake();
        WakeLockPolicy p = new WakeLockPolicy(f);
        long t = 0;
        long bytes = 0;
        p.update(1, bytes, t);
        for (int i = 0; i < 40; i++) {
            t += 30_000;
            bytes += 100;
            p.update(1, bytes, t);
            assertTrue("held at " + t, p.held());
        }
        // (20 minutes: renewed every five, never left to lapse)
        assertEquals(1 + (int) (t / WakeLockPolicy.RENEW_MS), f.calls.size());
        for (int i = 1; i < f.calls.size(); i++) {
            assertEquals("acquire " + WakeLockPolicy.TIMEOUT_MS, f.calls.get(i));
        }
    }

    @Test
    public void anIdleStreamLetsTheLockGoAfterTheTimeoutAndNewDataTakesItAgain() {
        Fake f = new Fake();
        WakeLockPolicy p = new WakeLockPolicy(f);
        long t = 0;
        p.update(1, 0, t);
        // (open but no byte for the whole timeout: the phone may sleep)
        for (t = 30_000; t < WakeLockPolicy.TIMEOUT_MS; t += 30_000) {
            p.update(1, 0, t);
        }
        p.update(1, 0, WakeLockPolicy.TIMEOUT_MS);
        assertFalse(p.held());
        assertEquals("release", f.calls.get(f.calls.size() - 1));
        int before = f.calls.size();
        p.update(1, 0, WakeLockPolicy.TIMEOUT_MS + 30_000);
        assertEquals("an idle stream does not take it again", before, f.calls.size());
        p.update(1, 4096, WakeLockPolicy.TIMEOUT_MS + 60_000);
        assertTrue(p.held());
        assertEquals(before + 1, f.calls.size());
    }

    @Test
    public void aNewStreamAfterAnIdleOneStartsTheClockAgain() {
        Fake f = new Fake();
        WakeLockPolicy p = new WakeLockPolicy(f);
        p.update(1, 0, 0);
        p.update(0, 0, 1000);
        p.update(1, 0, 10 * WakeLockPolicy.TIMEOUT_MS);
        assertTrue(p.held());
    }
}
