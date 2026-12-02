package io.github.c0decave.axross.companion;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import io.github.c0decave.axross.companion.protocol.ErrorCode;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Remote;
import io.github.c0decave.axross.companion.protocol.RequestException;
import io.github.c0decave.axross.companion.protocol.Session;
import java.util.Map;

/**
 * The screen stream's service (revision 3): a foreground service of type
 * mediaProjection, started by {@link ScreenCaptureActivity} with the user's
 * consent. It holds the MediaProjection and at most one
 * {@link ScreenStreamer}. One consent is one stream: when the stream stops
 * (screen.stop, the session closed, Stop in the notification, the switch
 * turned off, Android ending the projection) the projection is stopped too,
 * and the next stream asks the user again (Android 14 allows one virtual
 * display per consent anyway). Not exported.
 */
public final class ScreenService extends Service {
    static final String ACTION_BEGIN = "io.github.c0decave.axross.companion.screen.BEGIN";
    static final String ACTION_STOP = "io.github.c0decave.axross.companion.screen.STOP";
    private static final String EXTRA_RESULT = "result";
    private static final String EXTRA_DATA = "data";
    /** A consent not used for a stream within this long is given back. */
    static final long CONSENT_TTL_MS = 60_000;

    private static volatile ScreenService instance;

    private MediaProjection projection;
    private ScreenStreamer streamer;
    private boolean used;
    private long nextStream = 1;
    private final Handler main = new Handler(Looper.getMainLooper());

    /** Starts the service with the consent's result (from the activity). */
    static void begin(Context c, int resultCode, Intent data) {
        Intent i = new Intent(c, ScreenService.class)
                .setAction(ACTION_BEGIN)
                .putExtra(EXTRA_RESULT, resultCode)
                .putExtra(EXTRA_DATA, data);
        try {
            c.startForegroundService(i);
        } catch (RuntimeException e) {
            L.w("the screen service could not be started", e);
            announce("denied", "unavailable");
        }
    }

    /** Stops the stream and the projection, if there are any. */
    static void stopAll(Context c, String reason) {
        ScreenService s = instance;
        if (s != null) {
            s.main.post(() -> s.end(reason));
        }
    }

    /** Whether a consent is there and not used yet: screen.start can go. */
    static boolean ready() {
        ScreenService s = instance;
        return s != null && s.isReady();
    }

    /** screen.state to every authenticated session. */
    static void announce(String state, String reason) {
        CompanionService cs = CompanionService.get();
        if (cs == null) {
            return;
        }
        Map<String, Object> data = Json.obj("state", state);
        if (reason != null) {
            data.put("reason", reason);
        }
        for (Session s : cs.sessions()) {
            if (s.authenticated()) {
                s.event("screen.state", data);
            }
        }
    }

    /** screen.start: the stream to {@code session}; its id. */
    static long start(Context c, Session session, Remote.ScreenStart params) throws RequestException {
        ScreenService s = instance;
        if (s == null) {
            throw new RequestException(ErrorCode.CONSENT_REQUIRED, "the user has not allowed screen capture yet");
        }
        return s.startStream(session, params);
    }

    static void stopStream(String reason) {
        ScreenService s = instance;
        if (s != null) {
            s.main.post(() -> s.end(reason));
        }
    }

    /**
     * screen.stop from {@code session}: only its own stream (buddy review 1,
     * L16: another session's stream is not its to stop). False when the
     * stream running is another session's.
     */
    static boolean stopStreamOf(Session session, String reason) {
        ScreenService s = instance;
        ScreenStreamer st = s == null ? null : s.current();
        if (st != null && st.session != session) {
            return false;
        }
        // (no stream: nothing of this session's to stop - an unused consent
        // stays; the stream stopped is the one seen here, never one that
        // started meanwhile: buddy review 2, C2)
        if (st != null) {
            s.main.post(() -> s.endWhen((p, cur, used) -> cur == st, reason));
        }
        return true;
    }

    /**
     * Revision 5: screen.adapt from {@code session}, for its own stream
     * (as screen.stop): no stream runs - bad_request (field "stream");
     * another session's - busy.
     *
     * @return the values now in force {bit_rate, max_size, max_fps}
     */
    static int[] adapt(Session session, Remote.Adapt a) throws RequestException {
        ScreenService s = instance;
        ScreenStreamer st = s == null ? null : s.current();
        if (st == null) {
            throw RequestException.bad("stream", "no stream runs");
        }
        if (st.session != session) {
            throw new RequestException(ErrorCode.BUSY, "the stream running is another session's");
        }
        return st.adapt(a);
    }

    /** The streamer's own error: ends the stream only if it is still the one. */
    private void streamerFailed(ScreenStreamer st) {
        main.post(() -> endWhen((p, cur, used) -> cur == st, "encoder"));
    }

    static void keyFrame() {
        ScreenService s = instance;
        ScreenStreamer st = s == null ? null : s.current();
        if (st != null) {
            st.requestKeyFrame();
        }
    }

    /** A session ended: its stream ends with it (that stream, only). */
    static void sessionClosed(Session session) {
        ScreenService s = instance;
        ScreenStreamer st = s == null ? null : s.current();
        if (st != null && st.session == session) {
            s.main.post(() -> s.endWhen((p, cur, used) -> cur == st, "session_closed"));
        }
    }

    private synchronized boolean isReady() {
        return projection != null && !used;
    }

    private synchronized ScreenStreamer current() {
        return streamer;
    }

    private synchronized long startStream(Session session, Remote.ScreenStart params) throws RequestException {
        if (projection == null) {
            throw new RequestException(ErrorCode.CONSENT_REQUIRED, "the user has not allowed screen capture yet");
        }
        if (streamer != null) {
            throw new RequestException(ErrorCode.BUSY, "a stream runs already");
        }
        if (used) {
            throw new RequestException(ErrorCode.CONSENT_REQUIRED, "a new stream needs the user's consent again");
        }
        long id = nextStream++;
        ScreenStreamer[] self = new ScreenStreamer[1];
        ScreenStreamer st = new ScreenStreamer(this, projection, session, params, id,
                () -> streamerFailed(self[0]));
        self[0] = st;
        try {
            st.start();
        } catch (Exception e) {
            L.w("the screen stream could not start", e);
            st.stop();
            // (the consent is spent: Android 14 makes one virtual display per
            // consent - a retry asks the user again; review 2, C4)
            used = true;
            final MediaProjection spent = projection;
            main.post(() -> endWhen((p, cur, u) -> p == spent && cur == null, "encoder"));
            throw new RequestException(ErrorCode.INTERNAL, "the stream could not start");
        }
        used = true;
        streamer = st;
        L.i("screen stream " + id + " started (" + params.codec + ")");
        return id;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            end("user");
            return START_NOT_STICKY;
        }
        if (!ACTION_BEGIN.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // (the foreground service of type mediaProjection first: Android 14
        // gives the projection only to one)
        if (!goForeground()) {
            announce("denied", "unavailable");
            stopSelf();
            return START_NOT_STICKY;
        }
        int result = intent.getIntExtra(EXTRA_RESULT, 0);
        Intent data;
        try {
            data = intent.getParcelableExtra(EXTRA_DATA);
        } catch (RuntimeException e) {
            data = null;
        }
        MediaProjection p = null;
        if (data != null) {
            try {
                p = getSystemService(MediaProjectionManager.class).getMediaProjection(result, data);
            } catch (RuntimeException e) {
                L.w("no media projection", e);
            }
        }
        if (p == null) {
            announce("denied", "unavailable");
            end(null);
            return START_NOT_STICKY;
        }
        // (Android 14 wants the callback before a virtual display is made;
        // each callback acts on its own projection only: the old one's
        // onStop must not end the new one. Registered before the projection
        // is published, so no stream can start without it: review 2, C3)
        final MediaProjection mine = p;
        p.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                main.post(() -> endIf(mine, "system"));
            }
        }, main);
        // A new consent while one is held (the buddy reconnected): the old
        // stream and projection end first - its encoder, thread and reader
        // stopped, never left behind (buddy review 1, M12).
        ScreenStreamer oldStreamer;
        MediaProjection oldProjection;
        synchronized (this) {
            oldStreamer = streamer;
            oldProjection = projection;
            projection = p;
            used = false;
            streamer = null;
        }
        if (oldStreamer != null) {
            oldStreamer.stop();
            announce("stopped", "replaced");
        }
        if (oldProjection != null) {
            try {
                oldProjection.stop();
            } catch (RuntimeException e) {
                // (already stopped)
            }
        }
        // a consent nobody uses is given back after a minute (decided and
        // ended in one step: a stream that starts meanwhile is never ended
        // by it - review 2, C1)
        main.postDelayed(() -> endWhen((cur, st, used) -> cur == mine && !used, "consent_expired"),
                CONSENT_TTL_MS);
        instance = this;
        L.i("screen capture allowed");
        announce("ready", null);
        return START_NOT_STICKY;
    }

    private boolean goForeground() {
        Intent stop = new Intent(this, ScreenService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 10, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, Notes.CHANNEL_CONNECTION)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.note_screen_title))
                .setContentText(getString(R.string.note_screen_text))
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(Notes.openApp(this))
                .addAction(new Notification.Action.Builder(null, getString(R.string.stop), stopPi).build());
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(Notes.ID_SCREEN, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            } else {
                startForeground(Notes.ID_SCREEN, b.build());
            }
            return true;
        } catch (RuntimeException e) {
            L.w("startForeground (mediaProjection) failed", e);
            return false;
        }
    }

    /** What must still hold when an end is carried out. */
    interface Still {
        boolean holds(MediaProjection projection, ScreenStreamer streamer, boolean used);
    }

    /** Ends everything if {@code p} is still the projection held. */
    private void endIf(MediaProjection p, String reason) {
        endWhen((cur, st, used) -> cur == p, reason);
    }

    /** Everything stops: the stream, the projection, the service. */
    private void end(String reason) {
        endWhen((p, st, used) -> true, reason);
    }

    /**
     * Ends everything - only if {@code still} holds, decided under the same
     * lock that takes the stream and projection away: nothing that started
     * after the decision is ended by it (review 2, C1/C2).
     */
    private void endWhen(Still still, String reason) {
        ScreenStreamer st;
        MediaProjection p;
        synchronized (this) {
            if (!still.holds(projection, streamer, used)) {
                return;
            }
            st = streamer;
            p = projection;
            streamer = null;
            projection = null;
            used = false;
        }
        boolean was = st != null || p != null;
        if (st != null) {
            st.stop();
        }
        if (p != null) {
            try {
                p.stop();
            } catch (RuntimeException e) {
                // (already stopped)
            }
        }
        if (instance == this) {
            instance = null;
        }
        // (every end of something that ran is said: review 2, C4)
        if (was) {
            String why = reason != null ? reason : "service_stopped";
            L.i("screen capture ended (" + why + ")");
            announce("stopped", why);
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        end("service_stopped");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
