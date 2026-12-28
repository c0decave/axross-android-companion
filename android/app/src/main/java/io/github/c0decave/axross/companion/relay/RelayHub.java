package io.github.c0decave.axross.companion.relay;

import io.github.c0decave.axross.companion.protocol.ErrorCode;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Params;
import io.github.c0decave.axross.companion.protocol.RequestException;
import io.github.c0decave.axross.companion.protocol.Session;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * The phone's relay sessions (docs/PROTOCOL.md, section 14): what {@code relay.enable} turns a sealed session
 * into, how many there are for the paired computer, and how they end. Plain Java, no Android: the app gives it
 * the phone's switch, the build type and the one connector ({@link LoopbackConnector}); the tests give it fakes.
 *
 * <p>The phone has ONE paired computer (one pinned key), so "per paired computer" is "per phone": at most
 * {@link RelayEnable#MAX_PER_COMPUTER} relay sessions at once.
 *
 * <p>The three things the app's glue hangs on: {@link Listener} (the notification and the wake lock), the
 * switch (read at every {@code relay.enable} and at every OPEN, so turning it off refuses at once) and
 * {@link #stopAll} (the notification's Stop, the switch turned off, the pairing forgotten).
 */
public final class RelayHub {
    /** What the app shows and holds while relays run. Called on an executor thread, one at a time, never under a lock of the relay. */
    public interface Listener {
        /** {@code traffic}: the bytes that crossed any relay stream since the app started (pings do not count). */
        void changed(int relaySessions, int streams, long traffic);
    }

    private static final long REFRESH_MS = 30_000;

    private final Connector connector;
    private final BooleanSupplier switchOn;
    private final BooleanSupplier notificationsOn;
    private final String buildType;
    private final LongSupplier clock;
    private final Executor executor;
    private final ScheduledExecutorService timers;
    private final Listener listener;
    private final Session.Log log;

    private final Object lock = new Object();
    private final Map<Session, Entry> entries = new LinkedHashMap<>();
    private final Object fireLock = new Object();
    private ScheduledFuture<?> refresh;
    /** The bytes of relays that have ended (so that the traffic counter never goes back). */
    private long endedTraffic;

    private final class Entry implements RelayMux.Events {
        final Session session;
        RelayMux mux;
        ScheduledFuture<?> tick;
        volatile String endReason = "shutdown";
        volatile boolean started;

        Entry(Session session) {
            this.session = session;
        }

        @Override
        public void streamOpened(int sid, int port) {
            log.info("relay " + session.number + ": a connection to adbd opened");
            poke();
        }

        @Override
        public void streamClosed(int sid, int code, boolean byPeer) {
            log.info("relay " + session.number + ": a connection ended (" + (code == 0 ? "clean" : Rst.name(code))
                    + (byPeer ? ", by the computer" : "") + ")");
            poke();
        }

        @Override
        public void closed(String reason, String detail) {
            endReason = reason;
            log.info("relay " + session.number + ": ended (" + reason + ")");
            // (the hub never depends on the session calling back: an ended relay is not counted, not shown)
            // (not under the mux's lock: on the executor; sessionClosed is idempotent)
            try {
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        sessionClosed(session);
                    }
                });
            } catch (RejectedExecutionException stopping) {
                // (the app is stopping)
            }
            poke();
        }
    }

    /**
     * @param notificationsOn whether the service's notification can be seen (the relay's consent notice and its
     *     Stop): asked at every {@code relay.enable}, at every OPEN and on every refresh; a relay that runs when it
     *     turns false ends with {@link RelayEnd#NOTIFICATIONS_OFF}
     */
    public RelayHub(Connector connector, BooleanSupplier switchOn, BooleanSupplier notificationsOn, String buildType,
            LongSupplier clock, Executor executor, ScheduledExecutorService timers, Listener listener,
            Session.Log log) {
        this.connector = connector;
        this.switchOn = switchOn;
        this.notificationsOn = notificationsOn;
        this.buildType = buildType;
        this.clock = clock;
        this.executor = executor;
        this.timers = timers;
        this.listener = listener;
        this.log = log;
    }

    /** Whether the notice can be seen; a check that fails counts as "no" (the relay is not offered without its notice). */
    private boolean notificationsShown() {
        try {
            return notificationsOn.getAsBoolean();
        } catch (RuntimeException failed) {
            return false;
        }
    }

    /** The phone's switch "relay" (hello advertises the capability only while it is on). */
    public boolean switchOn() {
        return switchOn.getAsBoolean();
    }

    /** Relay sessions now. */
    public int sessions() {
        synchronized (lock) {
            return entries.size();
        }
    }

    /** Whether {@code s} is a relay session. */
    public boolean isRelay(Session s) {
        synchronized (lock) {
            return entries.containsKey(s);
        }
    }

    /**
     * {@code relay.enable} on {@code s}: the decision ({@link RelayEnable#check}) and, when it is yes, the
     * relay (its writer is not started yet: answer first, then {@link #start}).
     *
     * @param sealed the session is sealed
     * @throws RequestException the answer's error
     */
    public RelayConfig prepare(Session s, Params params, boolean sealed) throws RequestException {
        synchronized (lock) {
            RelayEnable.State st = new RelayEnable.State();
            st.authenticated = s.authenticated();
            st.sealed = sealed;
            st.relayEnabled = entries.containsKey(s);
            st.switchOn = switchOn.getAsBoolean();
            st.pinCurrent = s.pinCurrent();
            st.notificationsOn = notificationsShown();
            st.adbdSecure = RelayEnable.adbdLooksSecure(buildType);
            st.otherRelaySessions = entries.containsKey(s) ? entries.size() - 1 : entries.size();
            RelayConfig config = RelayEnable.check(params, st);
            final Entry e = new Entry(s);
            AdbGate gate = new AdbGate(connector, new AdbGate.Policy() {
                @Override
                public boolean allowed() {
                    // (every OPEN: the switch, the pairing this session was sealed with, the notice)
                    if (!notificationsShown()) {
                        // (a relay that runs without its notice ends: fire() does it, now, not at the next refresh)
                        poke();
                        return false;
                    }
                    return switchOn.getAsBoolean() && s.pinCurrent();
                }
            }, Collections.<Integer>emptySet(), clock);
            // (the one frame the session's writer holds at a time: Session#sendRelay returns once it is written)
            RelayMux.Sink sink = new RelayMux.Sink() {
                @Override
                public void write(byte[] relayFrame) throws IOException {
                    if (!s.sendRelay(relayFrame)) {
                        throw new IOException("the session is over");
                    }
                }

                @Override
                public void close() {
                    String why = e.endReason;
                    s.close("relay_" + why, !"transport_ended".equals(why) && !"sink_failed".equals(why));
                }
            };
            e.mux = new RelayMux(RelayMux.Role.PHONE, config, sink, gate, executor, clock, e, log);
            entries.put(s, e);
            if (!s.attachRelay(this, e.mux)) {
                // (the session ended since the checks, e.g. while the pairing was asked about: no ghost entry)
                entries.remove(s);
                throw new RequestException(ErrorCode.UNAVAILABLE, "the session is over",
                        Json.obj("reason", "session_closed"));
            }
            return config;
        }
    }

    /** After the answer to {@code relay.enable} is queued: the writer and the clock start. */
    public void start(Session s) {
        Entry e;
        synchronized (lock) {
            e = entries.get(s);
            if (e == null || e.started) {
                return;
            }
            e.started = true;
            if (refresh == null) {
                refresh = timers.scheduleWithFixedDelay(new Runnable() {
                    @Override
                    public void run() {
                        fire();
                    }
                }, REFRESH_MS, REFRESH_MS, TimeUnit.MILLISECONDS);
            }
        }
        final RelayMux mux = e.mux;
        mux.start();
        e.tick = timers.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                mux.tick();
            }
        }, 1, 1, TimeUnit.SECONDS);
        poke();
    }

    /** The session ended (any way): its streams are reset toward adbd, never ended cleanly. */
    public void sessionClosed(Session s) {
        Entry e;
        synchronized (lock) {
            e = entries.remove(s);
            if (e == null) {
                return;
            }
            if (entries.isEmpty() && refresh != null) {
                refresh.cancel(false);
                refresh = null;
            }
        }
        if (e.tick != null) {
            e.tick.cancel(false);
        }
        RelayMux.Stats st = e.mux.stats();
        e.mux.onTransportEnd();
        synchronized (lock) {
            endedTraffic += st.bytesIn + st.bytesOut;
        }
        poke();
    }

    /**
     * Ends every relay: RST(shutdown) for every stream (given a moment to go out), then the sessions. Blocks
     * for a moment: not on a UI thread. {@code why} is a {@link RelayEnd} reason, which the computer is told (the
     * RST's text, then {@code session.closing} {@code relay_<why>}); anything else is {@link RelayEnd#SHUTDOWN}.
     */
    public void stopAll(String why) {
        why = RelayEnd.of(why);
        List<Entry> all;
        synchronized (lock) {
            all = new ArrayList<>(entries.values());
        }
        for (Entry e : all) {
            log.info("relay " + e.session.number + ": stopping (" + why + ")");
            e.mux.shutdown(why);
        }
    }

    /**
     * The pairing was forgotten: every relay ends at once with {@link RelayEnd#FORGOTTEN} (RST on every stream,
     * then {@code session.closing}), and so does every other sealed session, which was sealed with the key that
     * is gone (a session that is not sealed is no computer's: it stays, the pairing itself may be running in
     * one). Blocks for a moment: not on a UI thread.
     *
     * @param hub the relay's hub, or null when none was ever made
     */
    public static void pairingForgotten(RelayHub hub, Iterable<Session> sessions) {
        if (hub != null) {
            hub.stopAll(RelayEnd.FORGOTTEN);
        }
        for (Session s : sessions) {
            if (s.sealed()) {
                s.close(RelayEnd.FORGOTTEN, true);
            }
        }
    }

    // -- what the app is told ---------------------------------------------------------------

    private void poke() {
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    fire();
                }
            });
        } catch (RejectedExecutionException stopping) {
            // (the app is stopping: nobody to tell)
        }
    }

    private void fire() {
        boolean blocked;
        try {
            blocked = !notificationsOn.getAsBoolean();
        } catch (RuntimeException e) {
            blocked = false;
        }
        if (blocked && sessions() > 0) {
            // (a relay without its notice and Stop is not what the user agreed to: it ends, and the computer is told why)
            try {
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        stopAll(RelayEnd.NOTIFICATIONS_OFF);
                    }
                });
            } catch (RejectedExecutionException stopping) {
                // (the app is stopping)
            }
        }
        synchronized (fireLock) {
            List<Entry> all;
            long ended;
            synchronized (lock) {
                all = new ArrayList<>(entries.values());
                ended = endedTraffic;
            }
            int streams = 0;
            long traffic = ended;
            for (Entry e : all) {
                RelayMux.Stats st = e.mux.stats();
                streams += st.streamsOpen;
                traffic += st.bytesIn + st.bytesOut;
            }
            try {
                listener.changed(all.size(), streams, traffic);
            } catch (RuntimeException ignored) {
                log.warn("relay: the listener failed");
            }
        }
    }

    /** The state as the listener gets it (sessions, open streams, bytes), read now: for a caller that cannot wait for the next change. */
    public long[] snapshot() {
        List<Entry> all;
        long traffic;
        synchronized (lock) {
            all = new ArrayList<>(entries.values());
            traffic = endedTraffic;
        }
        long streams = 0;
        for (Entry e : all) {
            RelayMux.Stats st = e.mux.stats();
            streams += st.streamsOpen;
            traffic += st.bytesIn + st.bytesOut;
        }
        return new long[] {all.size(), streams, traffic};
    }
}
