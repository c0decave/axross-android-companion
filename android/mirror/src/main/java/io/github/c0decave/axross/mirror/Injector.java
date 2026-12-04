package io.github.c0decave.axross.mirror;

import android.hardware.input.InputManager;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.lang.reflect.Method;

/**
 * Input as the shell may inject it: through the hidden InputManager
 * (InputManagerGlobal on Android 14+), {@code injectInputEvent(event, 0)}
 * (asynchronous), on display 0 - or, for an app on a display of the
 * session's own, on that display: each event gets its id through the
 * hidden {@code InputEvent.setDisplayId} (Android 10+). Reached by
 * reflection; when it cannot be reached the helper offers no input (HELLO's
 * caps say so).
 */
final class Injector {
    /** InputManager.INJECT_INPUT_EVENT_MODE_ASYNC */
    private static final int MODE_ASYNC = 0;

    private final Object manager;
    private final Method inject;
    /** The display the events go to (0: the main one; -1: not made yet - nothing goes). */
    private volatile int displayId;
    /** InputEvent.setDisplayId, for a display of the session's own. */
    private final Method setDisplayId;
    private final Pointers pointers = new Pointers();
    private long touchDownTime;
    private long keyDownTime;
    private KeyCharacterMap charMap;

    private Injector(Object manager, Method inject, int displayId, Method setDisplayId) {
        this.manager = manager;
        this.inject = inject;
        this.displayId = displayId;
        this.setDisplayId = setDisplayId;
    }

    /**
     * The injector for the main display, or ({@code ownDisplay}) for the
     * session's own display once {@link #setDisplay} names it; null when
     * neither InputManagerGlobal nor InputManager has the method - or, for
     * an own display, InputEvent has no setDisplayId (before Android 10).
     */
    static Injector create(boolean ownDisplay) {
        Method setDisplayId = null;
        int displayId = ownDisplay ? -1 : 0;
        if (ownDisplay) {
            try {
                setDisplayId = InputEvent.class.getMethod("setDisplayId", int.class);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                Main.warn("input display", e);
                return null;
            }
        }
        try {
            Class<?> global = Class.forName("android.hardware.input.InputManagerGlobal");
            Object m = global.getMethod("getInstance").invoke(null);
            Method inject = global.getMethod("injectInputEvent", InputEvent.class, int.class);
            if (m != null) {
                return new Injector(m, inject, displayId, setDisplayId);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // (before Android 14: InputManager)
        }
        try {
            Object m = InputManager.class.getMethod("getInstance").invoke(null);
            Method inject = InputManager.class.getMethod("injectInputEvent", InputEvent.class, int.class);
            if (m != null) {
                return new Injector(m, inject, displayId, setDisplayId);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("input manager", e);
        }
        return null;
    }

    /** The session's own display, once it is made. */
    void setDisplay(int id) {
        if (setDisplayId != null) {
            displayId = id;
        }
    }

    private boolean inject(InputEvent event) {
        try {
            int d = displayId;
            if (d < 0) {
                return false;
            }
            if (setDisplayId != null) {
                setDisplayId.invoke(event, d);
            }
            Object r = inject.invoke(manager, event, MODE_ASYNC);
            return r instanceof Boolean && (Boolean) r;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /**
     * A TOUCH, its coordinates in pixels of the display as it is now.
     *
     * @return false when Android refused it
     */
    boolean touch(int action, int pointer, float x, float y, float pressure) {
        Pointers.Event e = pointers.apply(action, pointer, x, y, pressure);
        if (e == null) {
            return true;
        }
        long now = SystemClock.uptimeMillis();
        if (e.first) {
            touchDownTime = now;
        }
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[e.count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[e.count];
        for (int i = 0; i < e.count; i++) {
            MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
            p.id = e.ids[i];
            p.toolType = MotionEvent.TOOL_TYPE_FINGER;
            props[i] = p;
            MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
            c.x = e.xs[i];
            c.y = e.ys[i];
            c.pressure = e.pressures[i];
            c.size = 1f;
            coords[i] = c;
        }
        MotionEvent event = MotionEvent.obtain(touchDownTime, now, e.action, e.count, props, coords, 0, 0, 1f, 1f,
                0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            return inject(event);
        } finally {
            event.recycle();
        }
    }

    /** A KEY (action 0 down, 1 up). */
    boolean key(int action, int keycode, int repeat, int metaState) {
        long now = SystemClock.uptimeMillis();
        if (action == Control.KEY_DOWN) {
            if (repeat == 0) {
                keyDownTime = now;
            }
        }
        KeyEvent event = new KeyEvent(keyDownTime == 0 ? now : keyDownTime, now,
                action == Control.KEY_DOWN ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, keycode, repeat, metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        return inject(event);
    }

    /**
     * TEXT: each character typed with the virtual keyboard's key events.
     *
     * @return the characters that have none (skipped), or -1 when Android
     *     refused an event
     */
    int text(String text) {
        if (charMap == null) {
            charMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        }
        int skipped = 0;
        boolean refused = false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            char[] chars = Character.toChars(cp);
            i += chars.length;
            KeyEvent[] events = charMap.getEvents(chars);
            if (events == null) {
                skipped++;
                continue;
            }
            for (KeyEvent k : events) {
                KeyEvent e = KeyEvent.changeTimeRepeat(k, SystemClock.uptimeMillis(), 0);
                e.setSource(InputDevice.SOURCE_KEYBOARD);
                if (!inject(e)) {
                    refused = true;
                }
            }
        }
        return refused ? -1 : skipped;
    }

    /** A SCROLL at (x, y) in pixels; the amounts as Android's (value / 128). */
    boolean scroll(float x, float y, float h, float v) {
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
        p.id = 0;
        p.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
        c.x = x;
        c.y = y;
        c.setAxisValue(MotionEvent.AXIS_HSCROLL, h);
        c.setAxisValue(MotionEvent.AXIS_VSCROLL, v);
        MotionEvent event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
                new MotionEvent.PointerProperties[] {p}, new MotionEvent.PointerCoords[] {c}, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_MOUSE, 0);
        try {
            return inject(event);
        } finally {
            event.recycle();
        }
    }
}
