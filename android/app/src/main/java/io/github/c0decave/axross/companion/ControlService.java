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
     * Revision 4: a field the computer types into, as input.focus found it -
     * the node itself (its window and source node: AccessibilityNodeInfo's
     * equals), its app, and the conversation around it (a hash of the
     * window's title and its toolbar or heading texts: another chat in the
     * same screen has another one even where the compose box is the same
     * view). Kept here only; the computer gets a random token for it.
     */
    private static final class Target {
        final AccessibilityNodeInfo node;
        final String pkg;
        final String context;

        Target(AccessibilityNodeInfo node, String pkg, String context) {
            this.node = node;
            this.pkg = pkg;
            this.context = context;
        }
    }

    private final java.util.LinkedHashMap<String, Target> targets = new java.util.LinkedHashMap<>();

    private static String pkgOf(AccessibilityNodeInfo n) {
        return n.getPackageName() == null ? "" : n.getPackageName().toString();
    }

    /**
     * The conversation a field is in, hashed (never sent, never kept as
     * text): the window's title and the texts of its toolbars and headings
     * (at most 400 nodes looked at).
     */
    static String context(AccessibilityNodeInfo field) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        android.view.accessibility.AccessibilityWindowInfo w = field.getWindow();
        AccessibilityNodeInfo root = w == null ? null : w.getRoot();
        if (w != null && w.getTitle() != null) {
            parts.add(w.getTitle().toString());
        }
        if (root != null) {
            java.util.ArrayDeque<AccessibilityNodeInfo[]> todo = new java.util.ArrayDeque<>();
            todo.add(new AccessibilityNodeInfo[] {root, null});
            int seen = 0;
            while (!todo.isEmpty() && seen < 400 && parts.size() < 6) {
                AccessibilityNodeInfo[] pair = todo.poll();
                AccessibilityNodeInfo n = pair[0];
                boolean inBar = pair[1] != null;
                seen++;
                CharSequence cls = n.getClassName();
                boolean bar = inBar || (cls != null && cls.toString().endsWith("Toolbar"));
                boolean heading = Build.VERSION.SDK_INT >= 28 && n.isHeading();
                if ((bar || heading) && n.getText() != null && !n.isEditable() && !n.isPassword()) {
                    parts.add(n.getText().toString());
                }
                for (int i = 0; i < n.getChildCount(); i++) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c != null) {
                        todo.add(new AccessibilityNodeInfo[] {c, bar ? c : null});
                    }
                }
            }
        }
        return io.github.c0decave.axross.companion.protocol.Messenger.name(parts.toArray(new String[0]));
    }

    /**
     * Revision 4 (input.focus): the focused input field - a token for it,
     * its app, whether it is a password or multi-line field - or "field":
     * null. Never its text.
     */
    java.util.Map<String, Object> focus() throws RequestException {
        checkAllowed();
        AccessibilityNodeInfo f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f == null || !f.isEditable()) {
            return io.github.c0decave.axross.companion.protocol.Json.obj("field", null);
        }
        String token = io.github.c0decave.axross.companion.protocol.Tokens.nonce().substring(0, 32);
        synchronized (targets) {
            targets.put(token, new Target(f, pkgOf(f), context(f)));
            while (targets.size() > 16) {
                targets.remove(targets.keySet().iterator().next());
            }
        }
        return io.github.c0decave.axross.companion.protocol.Json.obj(
                "field", token,
                "package", pkgOf(f),
                "password", f.isPassword(),
                "multiline", f.isMultiLine());
    }

    /**
     * The focused field, if it is still the one input.focus gave
     * {@code token} for: the same node, app and conversation. Otherwise
     * focus_changed - nothing is typed or sent into another field or chat.
     */
    private AccessibilityNodeInfo same(String token) throws RequestException {
        Target t;
        synchronized (targets) {
            t = targets.get(token);
        }
        AccessibilityNodeInfo now = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (t == null || now == null || !now.isEditable() || !now.equals(t.node)
                || !pkgOf(now).equals(t.pkg) || !context(now).equals(t.context)) {
            throw new RequestException(ErrorCode.FOCUS_CHANGED,
                    "this is not the field (or the chat) the typing began in: nothing was typed or sent");
        }
        return now;
    }

    /** Revision 4 (input.enter): the IME's action (send) in the bound field. */
    void enter(String token) throws RequestException {
        checkAllowed();
        AccessibilityNodeInfo f = same(token);
        if (Build.VERSION.SDK_INT < 30) {
            throw new RequestException(ErrorCode.NOT_IMPLEMENTED, "Enter needs Android 11");
        }
        if (!f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) {
            throw new RequestException(ErrorCode.GESTURE_FAILED, "the field did not take Enter");
        }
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
        AccessibilityNodeInfo focus;
        if (t.field != null) {
            // revision 4: only into the field (and chat) the typing began in
            focus = same(t.field);
        } else {
            focus = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focus == null || !focus.isEditable()) {
                throw new RequestException(ErrorCode.NO_FOCUS, "no editable field has the focus");
            }
        }
        CharSequence value = t.text;
        if (t.append) {
            if (focus.isPassword()) {
                // (a password field's text is never read)
                throw RequestException.bad("mode", "append is not possible in a password field");
            }
            CharSequence now = focus.isShowingHintText() ? null : focus.getText();
            // (read again right before the set: what the phone's user typed
            // meanwhile is kept, the window left is as short as it gets;
            // accessibility has no insert - J4-8)
            focus.refresh();
            CharSequence again = focus.isShowingHintText() ? null : focus.getText();
            if (again != null) {
                now = again;
            }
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
