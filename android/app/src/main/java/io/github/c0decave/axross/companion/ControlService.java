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
     * equals), its app, and the conversation around it ({@link
     * #conversation}: another chat in the same screen has another one even
     * where the compose box is the same view - unless both chats have the
     * same title). Kept here only; the computer gets a random token for it.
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
     * What a field's conversation is told apart by (buddy review 5, N5-L4):
     * {@code hash} (never sent, never kept as text) and how strong it is -
     * "title" (a chat title was found above the field), "window" (only the
     * window's or a pane's title) or "none".
     */
    static final class Conversation {
        final String hash;
        final String kind;

        Conversation(String hash, String kind) {
            this.hash = hash;
            this.kind = kind;
        }
    }

    /**
     * The conversation a field is in (buddy review 5, N5-L4; review 6,
     * N6-L3): the chat's title - the topmost text of the window's top fifth
     * above the field and over the field's own column (a two-pane layout's
     * list header beside it is not the chat's), its first line only (a
     * Compose header merges title and subtitle), from a node's text or,
     * for a header container that draws its text itself (Telegram), its
     * description up to the first ", " - found by place, not by a class
     * name, which androidx and Compose toolbars do not report. Texts that
     * are known not to be a title (a call bar, a timer, a date chip, a
     * pinned-message label, an app or tab name: {@code Messenger.notATitle})
     * are passed over - and when one of them tops the band, the title found
     * below it is not trusted ("window"). Also the window's and pane's
     * titles, the view-id path from the window's root to the field, and
     * the window. At most 400 nodes are looked at. Two chats with the same
     * title in a reused view still hash the same: accessibility shows
     * nothing else that tells them apart.
     */
    static Conversation conversation(AccessibilityNodeInfo field) {
        android.view.accessibility.AccessibilityWindowInfo w = field.getWindow();
        AccessibilityNodeInfo root = w == null ? null : w.getRoot();
        String windowTitle = w == null ? "" : io.github.c0decave.axross.companion.protocol.Messenger.normal(w.getTitle());
        String pane = "";
        String title = "";
        boolean doubt = false;
        if (root != null) {
            android.graphics.Rect wb = new android.graphics.Rect();
            root.getBoundsInScreen(wb);
            android.graphics.Rect fb = new android.graphics.Rect();
            field.getBoundsInScreen(fb);
            int band = wb.top + Math.max(1, wb.height() / 5);
            int slack = fb.width() / 4;
            int colLeft = fb.left - slack;
            int colRight = fb.right + slack;
            int bestTop = Integer.MAX_VALUE;
            int bestLeft = Integer.MAX_VALUE;
            int skippedTop = Integer.MAX_VALUE;
            java.util.ArrayDeque<AccessibilityNodeInfo> todo = new java.util.ArrayDeque<>();
            todo.add(root);
            int seen = 0;
            while (!todo.isEmpty() && seen < 400) {
                AccessibilityNodeInfo n = todo.poll();
                seen++;
                if (Build.VERSION.SDK_INT >= 28 && pane.isEmpty() && n.getPaneTitle() != null) {
                    pane = io.github.c0decave.axross.companion.protocol.Messenger.normal(n.getPaneTitle());
                }
                CharSequence t = n.getText();
                if (t == null && n.getChildCount() > 0 && n.getContentDescription() != null) {
                    // (a header container that draws its own text)
                    String d = n.getContentDescription().toString();
                    int comma = d.indexOf(", ");
                    t = comma > 0 ? d.substring(0, comma) : d;
                }
                if (t != null && !n.isEditable() && !n.isPassword() && n.isVisibleToUser()) {
                    android.graphics.Rect r = new android.graphics.Rect();
                    n.getBoundsInScreen(r);
                    int mid = (r.left + r.right) / 2;
                    if (!r.isEmpty() && r.top < band && r.bottom <= fb.top
                            && mid >= colLeft && mid <= colRight) {
                        String raw = t.toString();
                        int nl = raw.indexOf('\n');
                        String s = io.github.c0decave.axross.companion.protocol.Messenger.normal(
                                nl >= 0 ? raw.substring(0, nl) : raw);
                        if (s.isEmpty()) {
                            // (nothing)
                        } else if (io.github.c0decave.axross.companion.protocol.Messenger.notATitle(s)) {
                            skippedTop = Math.min(skippedTop, r.top);
                        } else if (r.top < bestTop || (r.top == bestTop && r.left < bestLeft)) {
                            title = s;
                            bestTop = r.top;
                            bestLeft = r.left;
                        }
                    }
                }
                for (int i = 0; i < n.getChildCount(); i++) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c != null) {
                        todo.add(c);
                    }
                }
            }
            doubt = !title.isEmpty() && skippedTop < bestTop;
        }
        StringBuilder path = new StringBuilder();
        AccessibilityNodeInfo p = field;
        for (int depth = 0; p != null && depth < 32; depth++) {
            String id = p.getViewIdResourceName();
            path.insert(0, (id == null ? "?" : id) + "/");
            p = p.getParent();
        }
        String kind = !title.isEmpty() && !doubt ? "title"
                : (!title.isEmpty() || !pane.isEmpty() || !windowTitle.isEmpty()) ? "window" : "none";
        String hash = io.github.c0decave.axross.companion.protocol.Messenger.name(
                windowTitle, pane, title, path.toString(), String.valueOf(field.getWindowId()));
        return new Conversation(hash, kind);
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
        Conversation conv = conversation(f);
        synchronized (targets) {
            targets.put(token, new Target(f, pkgOf(f), conv.hash));
            while (targets.size() > 16) {
                targets.remove(targets.keySet().iterator().next());
            }
        }
        return io.github.c0decave.axross.companion.protocol.Json.obj(
                "field", token,
                "package", pkgOf(f),
                "password", f.isPassword(),
                "multiline", f.isMultiLine(),
                "conversation", conv.kind);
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
                || !pkgOf(now).equals(t.pkg) || !conversation(now).hash.equals(t.context)) {
            throw new RequestException(ErrorCode.FOCUS_CHANGED,
                    "this is not the field (or the chat) the typing began in: nothing was typed or sent");
        }
        return now;
    }

    /**
     * input.check (buddy review 5, N5-M1): whether the bound field (and
     * chat) still has the focus - asked right before the computer sends an
     * editing key (Backspace, an arrow) by ADB; focus_changed otherwise.
     */
    void check(String token) throws RequestException {
        checkAllowed();
        same(token);
    }

    /**
     * input.key (buddy review 6, N6-L1/L2): an editing key {@code count}
     * times in the bound field, made here right after the check - in one
     * call, so no key can land in another field between the two. Backspace
     * and Delete take a character (or the selection) away by a set of the
     * text, the arrows, Home and End move the selection (Home/End: to the
     * field's start or end), up and down by a line. Never in a password
     * field (its text is not read): the computer sets that whole.
     */
    void key(String token, String key, int count) throws RequestException {
        checkAllowed();
        AccessibilityNodeInfo f = same(token);
        if (f.isPassword()) {
            throw RequestException.bad("field", "a password field's text is not read: it is set whole");
        }
        for (int i = 0; i < count; i++) {
            f.refresh();
            CharSequence cs = f.isShowingHintText() ? null : f.getText();
            String text = cs == null ? "" : cs.toString();
            int len = text.length();
            int a = f.getTextSelectionStart();
            int b = f.getTextSelectionEnd();
            if (a < 0 || b < 0) {
                a = len;
                b = len;
            }
            int lo = Math.max(0, Math.min(Math.min(a, b), len));
            int hi = Math.max(lo, Math.min(Math.max(a, b), len));
            switch (key) {
                case "backspace":
                    if (lo != hi) {
                        setText(f, text.substring(0, lo) + text.substring(hi), lo);
                    } else if (lo > 0) {
                        int start = text.offsetByCodePoints(lo, -1);
                        setText(f, text.substring(0, start) + text.substring(lo), start);
                    }
                    break;
                case "delete":
                    if (lo != hi) {
                        setText(f, text.substring(0, lo) + text.substring(hi), lo);
                    } else if (lo < len) {
                        int end = text.offsetByCodePoints(lo, 1);
                        setText(f, text.substring(0, lo) + text.substring(end), lo);
                    }
                    break;
                case "left":
                    select(f, lo != hi ? lo : (lo > 0 ? text.offsetByCodePoints(lo, -1) : 0));
                    break;
                case "right":
                    select(f, lo != hi ? hi : (hi < len ? text.offsetByCodePoints(hi, 1) : len));
                    break;
                case "home":
                    select(f, 0);
                    break;
                case "end":
                    select(f, len);
                    break;
                case "up":
                case "down": {
                    Bundle args = new Bundle();
                    args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT,
                            AccessibilityNodeInfo.MOVEMENT_GRANULARITY_LINE);
                    args.putBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, false);
                    f.performAction("up".equals(key)
                            ? AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
                            : AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY, args);
                    break;
                }
                default:
                    throw RequestException.bad("key", "no such key");
            }
        }
    }

    private static void setText(AccessibilityNodeInfo f, String value, int cursor) throws RequestException {
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        if (!f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            throw new RequestException(ErrorCode.GESTURE_FAILED, "the field did not take the edit");
        }
        select(f, cursor);
    }

    /** The cursor to {@code at} (a set of the text puts it at the end). */
    private static void select(AccessibilityNodeInfo f, int at) {
        Bundle args = new Bundle();
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, at);
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, at);
        f.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args);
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
            // at the cursor (over a selection), as typing on the phone goes
            // - not always at the end (buddy review 6, N6-L4); no cursor
            // known: at the end
            String was = now == null ? "" : now.toString();
            int len = was.length();
            int a = focus.getTextSelectionStart();
            int b = focus.getTextSelectionEnd();
            if (a < 0 || b < 0 || now == null) {
                a = len;
                b = len;
            }
            int lo = Math.max(0, Math.min(Math.min(a, b), len));
            int hi = Math.max(lo, Math.min(Math.max(a, b), len));
            setText(focus, was.substring(0, lo) + t.text + was.substring(hi), lo + t.text.length());
            return;
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        boolean done = focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        if (!done) {
            throw new RequestException(ErrorCode.GESTURE_FAILED, "the field did not take the text");
        }
    }
}
