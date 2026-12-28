package io.github.c0decave.axross.companion;

import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import io.github.c0decave.axross.companion.relay.LoopbackConnector;
import io.github.c0decave.axross.companion.relay.RelayEnd;
import io.github.c0decave.axross.companion.relay.RelayHub;
import io.github.c0decave.axross.companion.relay.WakeLockPolicy;

/**
 * The relay's Android side, kept thin on purpose (the logic is in {@link RelayHub} and
 * {@link WakeLockPolicy}, JVM-tested): the hub with the phone's switch, the build type and the one connector;
 * the wake lock; and the service's notification, which says while a relay runs whose adb it carries and
 * offers Stop (docs/ARCHITECTURE.md, "The relay's lifecycle").
 *
 * <p>The hub is only ever asked for by {@link Backend#relay}; {@code relay.enable} on a phone whose switch
 * is off never gets here ({@code opt_in_required}).
 */
final class RelayGlue implements RelayHub.Listener, WakeLockPolicy.Lock {
    private final CompanionService service;
    private final RelayHub hub;
    private final WakeLockPolicy policy = new WakeLockPolicy(this);
    private PowerManager.WakeLock wakeLock;
    /** What the notification shows (written by the listener, read by the service's notification). */
    private volatile int relaySessions;
    private volatile int streams;

    RelayGlue(CompanionService service) {
        this.service = service;
        this.hub = new RelayHub(new LoopbackConnector(), () -> OptIns.on(service, OptIns.RELAY),
                () -> Notes.connectionShown(service), Build.TYPE,
                android.os.SystemClock::elapsedRealtime, service.workers(), service.timers(), this, L.SESSION);
    }

    RelayHub hub() {
        return hub;
    }

    int relaySessions() {
        return relaySessions;
    }

    int streams() {
        return streams;
    }

    @Override
    public void changed(int sessions, int openStreams, long traffic) {
        // (while a relay runs the notice is posted again on every refresh: Android 14+ lets the user swipe it away)
        boolean notify = sessions != relaySessions || openStreams != streams || sessions > 0;
        relaySessions = sessions;
        streams = openStreams;
        policy.update(openStreams, traffic, android.os.SystemClock.elapsedRealtime());
        if (notify) {
            service.updateNotification();
        }
    }

    /**
     * The notification's Stop, the switch turned off, the pairing forgotten: every relay ends, cleanly, now.
     * {@code why} is a {@link RelayEnd} reason (the computer is told it).
     */
    void stop(final String why) {
        service.workers().execute(() -> hub.stopAll(why));
    }

    /** The service ends ({@code why}: fgs_timeout, or the orderly shutdown): whatever runs is reset and the lock is let go. */
    void shutdown(String why) {
        hub.stopAll(why);
        policy.update(0, 0, android.os.SystemClock.elapsedRealtime());
    }

    // -- the wake lock (PowerManager): policy decides, this only does ----------------------------

    @Override
    public synchronized void acquire(long timeoutMs) {
        try {
            if (wakeLock == null) {
                PowerManager pm = service.getSystemService(PowerManager.class);
                if (pm == null) {
                    return;
                }
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "axross:relay");
                wakeLock.setReferenceCounted(false);
            }
            // (always with a timeout: a lock nobody releases ends by itself)
            wakeLock.acquire(timeoutMs);
        } catch (RuntimeException e) {
            L.w("the relay's wake lock could not be taken", e);
        }
    }

    @Override
    public synchronized void release() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (RuntimeException e) {
            L.w("the relay's wake lock could not be released", e);
        }
    }

    static boolean running(Context c) {
        CompanionService cs = CompanionService.get();
        return cs != null && cs.relay() != null && cs.relay().relaySessions() > 0;
    }
}
