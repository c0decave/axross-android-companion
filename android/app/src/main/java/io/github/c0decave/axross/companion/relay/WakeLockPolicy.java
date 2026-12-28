package io.github.c0decave.axross.companion.relay;

/**
 * When the phone's CPU is kept awake for the relay (docs/ARCHITECTURE.md, "The relay's lifecycle"): while at
 * least one relay stream is open AND bytes crossed it within the last {@link #TIMEOUT_MS}. The lock always
 * carries that timeout, so a bug here or a killed app can never leave it held; it is renewed every
 * {@link #RENEW_MS} while data flows, and released the moment no stream is open. An idle adb connection (a
 * stream with no bytes) lets it lapse: the phone may sleep, and the carrier's own pings stay the carrier's.
 * No Wi-Fi lock: the loopback leg needs no radio, and the carrier is adb's, not the app's.
 *
 * <p>Plain Java: {@link Lock} is the one Android call (PowerManager.WakeLock), so the policy is tested on the JVM.
 */
public final class WakeLockPolicy {
    public interface Lock {
        /** Takes the lock for at most {@code timeoutMs} (taking it again renews the time). */
        void acquire(long timeoutMs);

        void release();
    }

    /** The longest the lock is held without a renewal. */
    public static final long TIMEOUT_MS = 10 * 60_000L;
    /** Data flowing: the lock is taken again this often. */
    public static final long RENEW_MS = 5 * 60_000L;

    private final Lock lock;
    private boolean held;
    private long heldAt;
    private long lastTraffic = -1;
    /** When bytes last moved (or the first stream opened). */
    private long lastMove;
    private boolean hadStreams;

    public WakeLockPolicy(Lock lock) {
        this.lock = lock;
    }

    public synchronized boolean held() {
        return held;
    }

    /**
     * The relay's state now: open streams, the bytes that have crossed since the app started, the time
     * (milliseconds, any monotonic clock). Called on every change and at least every 30 seconds while a relay exists.
     */
    public synchronized void update(int streams, long traffic, long now) {
        if (streams <= 0) {
            hadStreams = false;
            lastTraffic = traffic;
            release();
            return;
        }
        if (!hadStreams || traffic != lastTraffic) {
            lastMove = now;
        }
        hadStreams = true;
        lastTraffic = traffic;
        boolean want = now - lastMove < TIMEOUT_MS;
        if (!want) {
            release();
        } else if (!held) {
            take(now);
        } else if (now - heldAt >= RENEW_MS) {
            take(now);
        }
    }

    private void take(long now) {
        lock.acquire(TIMEOUT_MS);
        held = true;
        heldAt = now;
    }

    private void release() {
        if (held) {
            held = false;
            lock.release();
        }
    }
}
