package io.github.c0decave.axross.mirror;

/**
 * The fingers on the screen (TOUCH messages), as Android's MotionEvents
 * want them: ACTION_DOWN for the first pointer, ACTION_POINTER_DOWN /
 * ACTION_POINTER_UP (with the pointer's index) for the others,
 * ACTION_UP for the last, ACTION_MOVE with every pointer, ACTION_CANCEL.
 * Plain Java: the action numbers are MotionEvent's own (the Android side
 * builds the event from an {@link Event}). Not thread-safe (one reader).
 */
public final class Pointers {
    // (MotionEvent's values)
    public static final int ACTION_DOWN = 0;
    public static final int ACTION_UP = 1;
    public static final int ACTION_MOVE = 2;
    public static final int ACTION_CANCEL = 3;
    public static final int ACTION_POINTER_DOWN = 5;
    public static final int ACTION_POINTER_UP = 6;
    public static final int ACTION_POINTER_INDEX_SHIFT = 8;

    /** One MotionEvent's content. */
    public static final class Event {
        /** The action with the pointer's index (ACTION_POINTER_*). */
        public final int action;
        /** The pointers, in the order they went down. */
        public final int count;
        public final int[] ids;
        public final float[] xs;
        public final float[] ys;
        /** 0..1 */
        public final float[] pressures;
        /** A new gesture: its down time is now. */
        public final boolean first;

        Event(int action, int count, int[] ids, float[] xs, float[] ys, float[] pressures, boolean first) {
            this.action = action;
            this.count = count;
            this.ids = ids;
            this.xs = xs;
            this.ys = ys;
            this.pressures = pressures;
            this.first = first;
        }
    }

    private final int[] ids = new int[Control.MAX_POINTERS];
    private final float[] xs = new float[Control.MAX_POINTERS];
    private final float[] ys = new float[Control.MAX_POINTERS];
    private final float[] pressures = new float[Control.MAX_POINTERS];
    private int count;

    /** How many fingers are down. */
    public int count() {
        return count;
    }

    private int indexOf(int id) {
        for (int i = 0; i < count; i++) {
            if (ids[i] == id) {
                return i;
            }
        }
        return -1;
    }

    private Event snapshot(int action, boolean first) {
        int[] i = new int[count];
        float[] x = new float[count];
        float[] y = new float[count];
        float[] p = new float[count];
        System.arraycopy(ids, 0, i, 0, count);
        System.arraycopy(xs, 0, x, 0, count);
        System.arraycopy(ys, 0, y, 0, count);
        System.arraycopy(pressures, 0, p, 0, count);
        return new Event(action, count, i, x, y, p, first);
    }

    /**
     * One TOUCH (the action of {@link Control}: 0 down, 1 up, 2 move,
     * 3 cancel) at (x, y) in display pixels.
     *
     * @return the event to inject, or null (a move or up of a pointer that
     *     is not down, a cancel with none down: nothing to do)
     */
    public Event apply(int touchAction, int id, float x, float y, float pressure) {
        int index = indexOf(id);
        switch (touchAction) {
            case Control.TOUCH_DOWN: {
                if (index >= 0) {
                    // (down again: it moved)
                    set(index, x, y, pressure);
                    return snapshot(ACTION_MOVE, false);
                }
                index = count++;
                ids[index] = id;
                set(index, x, y, pressure);
                if (count == 1) {
                    return snapshot(ACTION_DOWN, true);
                }
                return snapshot(ACTION_POINTER_DOWN | (index << ACTION_POINTER_INDEX_SHIFT), false);
            }
            case Control.TOUCH_MOVE:
                if (index < 0) {
                    return null;
                }
                set(index, x, y, pressure);
                return snapshot(ACTION_MOVE, false);
            case Control.TOUCH_UP: {
                if (index < 0) {
                    return null;
                }
                set(index, x, y, pressure);
                Event e = count == 1
                        ? snapshot(ACTION_UP, false)
                        : snapshot(ACTION_POINTER_UP | (index << ACTION_POINTER_INDEX_SHIFT), false);
                remove(index);
                return e;
            }
            case Control.TOUCH_CANCEL: {
                if (count == 0) {
                    return null;
                }
                Event e = snapshot(ACTION_CANCEL, false);
                count = 0;
                return e;
            }
            default:
                throw new IllegalArgumentException("touch action");
        }
    }

    private void set(int index, float x, float y, float pressure) {
        xs[index] = x;
        ys[index] = y;
        pressures[index] = pressure;
    }

    private void remove(int index) {
        for (int i = index; i < count - 1; i++) {
            ids[i] = ids[i + 1];
            xs[i] = xs[i + 1];
            ys[i] = ys[i + 1];
            pressures[i] = pressures[i + 1];
        }
        count--;
    }
}
