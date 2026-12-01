package io.github.c0decave.axross.companion;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Path;
import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import io.github.c0decave.axross.companion.protocol.ErrorCode;
import io.github.c0decave.axross.companion.protocol.Remote;
import io.github.c0decave.axross.companion.protocol.RequestException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Input from the computer (revision 3): taps, long presses, swipes, the
 * global actions (back, home, ...) and text into the focused field, through
 * an AccessibilityService. The phone's user enables it in Settings →
 * Accessibility - the companion never does, and axross never writes that
 * setting over ADB. On top of that the "control" switch in the app must be
 * on; while both are, an ongoing notification says so, with "Turn off".
 *
 * It listens to no events and reads no screen content for anyone: the only
 * node it looks at is the focused input field, to write into it (a password
 * field is written, never read).
 */
public final class ControlService extends AccessibilityService {
    private static volatile ControlService instance;

    /** The connected service, or null (not enabled in Settings). */
    static ControlService get() {
        return instance;
    }

    /** The switch changed: the notification follows. */
    static void optInChanged() {
        ControlService s = instance;
        if (s != null) {
            s.note();
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        L.i("control service connected");
        note();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // (none asked for)
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        gone();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        gone();
        super.onDestroy();
    }

    private void gone() {
        if (instance == this) {
            instance = null;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            nm.cancel(Notes.ID_CONTROL);
        }
    }

    /** "Remote control is on" while the switch is on (and the service enabled). */
    private void note() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        if (!OptIns.on(this, OptIns.CONTROL)) {
            nm.cancel(Notes.ID_CONTROL);
            return;
        }
        PendingIntent off = PendingIntent.getBroadcast(this, 11, OptOutReceiver.intent(this, OptIns.CONTROL),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, Notes.CHANNEL_CONNECTION)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.note_control_title))
                .setContentText(getString(R.string.note_control_text))
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(Notes.openApp(this))
                .addAction(new Notification.Action.Builder(null, getString(R.string.turn_off), off).build())
                .build();
        try {
            nm.notify(Notes.ID_CONTROL, n);
        } catch (SecurityException e) {
            L.w("the control notification could not be shown", e);
        }
    }

    /** Checks the switch; throws what the client is told otherwise. */
    void checkAllowed() throws RequestException {
        if (!OptIns.on(this, OptIns.CONTROL)) {
            throw new RequestException(ErrorCode.OPT_IN_REQUIRED, "remote control is off on the phone",
                    io.github.c0decave.axross.companion.protocol.Json.obj("optin", OptIns.CONTROL));
        }
    }

    /**
     * A tap, long press or swipe in display pixels; answered when Android
     * has played it (or cancelled it).
     */
    void gesture(Remote.Gesture g) throws RequestException, InterruptedException {
        checkAllowed();
        Path path = new Path();
        Remote.Point first = g.points.get(0);
        path.moveTo(first.x, first.y);
        for (int i = 1; i < g.points.size(); i++) {
            Remote.Point p = g.points.get(i);
            path.lineTo(p.x, p.y);
        }
        long duration = Math.max(1, Math.min(g.durationMs, GestureDescription.getMaxGestureDuration()));
        GestureDescription gd = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, duration))
                .build();
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean();
        boolean dispatched = dispatchGesture(gd, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription d) {
                ok.set(true);
                done.countDown();
            }

            @Override
            public void onCancelled(GestureDescription d) {
                done.countDown();
            }
        }, null);
        if (!dispatched || !done.await(duration + 3000, TimeUnit.MILLISECONDS) || !ok.get()) {
            throw new RequestException(ErrorCode.GESTURE_FAILED, "Android did not play the gesture");
        }
    }

    void global(String action) throws RequestException {
        checkAllowed();
        int a;
        switch (action) {
            case "back":
                a = GLOBAL_ACTION_BACK;
                break;
            case "home":
                a = GLOBAL_ACTION_HOME;
                break;
            case "recents":
                a = GLOBAL_ACTION_RECENTS;
                break;
            case "notifications":
                a = GLOBAL_ACTION_NOTIFICATIONS;
                break;
            case "quick_settings":
                a = GLOBAL_ACTION_QUICK_SETTINGS;
                break;
            case "power_dialog":
                a = GLOBAL_ACTION_POWER_DIALOG;
                break;
            case "lock_screen":
            case "screenshot":
                if (Build.VERSION.SDK_INT < 28) {
                    throw new RequestException(ErrorCode.NOT_IMPLEMENTED, "needs Android 9");
                }
                a = "lock_screen".equals(action) ? GLOBAL_ACTION_LOCK_SCREEN : GLOBAL_ACTION_TAKE_SCREENSHOT;
                break;
            default:
                throw RequestException.bad("action", "no such action");
        }
        if (!performGlobalAction(a)) {
            throw new RequestException(ErrorCode.GESTURE_FAILED, "Android did not do the action");
        }
    }

    /**
     * Revision 4: a field's name for the computer - its window, app, view
     * id, class and input type, hashed; never its text.
     */
    static String fieldName(AccessibilityNodeInfo n) {
        return io.github.c0decave.axross.companion.protocol.Messenger.name(
                String.valueOf(n.getWindowId()),
                n.getPackageName() == null ? "" : n.getPackageName().toString(),
                n.getViewIdResourceName(),
                n.getClassName() == null ? "" : n.getClassName().toString(),
                String.valueOf(n.getInputType()));
    }

    /**
     * Revision 4 (input.focus): the focused input field - its name, app,
     * whether it is a password or multi-line field - or "field": null.
     * Never its text.
     */
    java.util.Map<String, Object> focus() throws RequestException {
        checkAllowed();
        AccessibilityNodeInfo f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f == null || !f.isEditable()) {
            return io.github.c0decave.axross.companion.protocol.Json.obj("field", null);
        }
        return io.github.c0decave.axross.companion.protocol.Json.obj(
                "field", fieldName(f),
                "package", f.getPackageName() == null ? "" : f.getPackageName().toString(),
                "password", f.isPassword(),
                "multiline", f.isMultiLine());
    }

    /** Revision 4 (window.foreground): the app whose window is active, or "". */
    String foreground() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) {
            return "";
        }
        return root.getPackageName().toString();
    }

    /** Text into the focused editable field: set, or appended. */
    void text(Remote.TextInput t) throws RequestException {
        checkAllowed();
        AccessibilityNodeInfo focus = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focus == null || !focus.isEditable()) {
            throw new RequestException(ErrorCode.NO_FOCUS, "no editable field has the focus");
        }
        // revision 4: text meant for one field never lands in another
        // (the user tapped elsewhere, a dialog came up meanwhile)
        if (t.field != null && !t.field.equals(fieldName(focus))) {
            throw new RequestException(ErrorCode.FOCUS_CHANGED, "another field has the focus now: nothing was typed");
        }
        CharSequence value = t.text;
        if (t.append) {
            if (focus.isPassword()) {
                // (a password field's text is never read)
                throw RequestException.bad("mode", "append is not possible in a password field");
            }
            CharSequence now = focus.isShowingHintText() ? null : focus.getText();
            value = (now == null ? "" : now.toString()) + t.text;
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        boolean done = focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        if (!done) {
            throw new RequestException(ErrorCode.GESTURE_FAILED, "the field did not take the text");
        }
    }
}
