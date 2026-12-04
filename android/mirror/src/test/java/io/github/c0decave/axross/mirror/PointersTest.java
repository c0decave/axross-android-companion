package io.github.c0decave.axross.mirror;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The pointer table: MotionEvent actions for one and several fingers. */
public class PointersTest {
    private static int pointerAction(int action, int index) {
        return action | (index << Pointers.ACTION_POINTER_INDEX_SHIFT);
    }

    @Test
    public void motionEventsNumbers() {
        // (android.view.MotionEvent's values)
        assertEquals(0, Pointers.ACTION_DOWN);
        assertEquals(1, Pointers.ACTION_UP);
        assertEquals(2, Pointers.ACTION_MOVE);
        assertEquals(3, Pointers.ACTION_CANCEL);
        assertEquals(5, Pointers.ACTION_POINTER_DOWN);
        assertEquals(6, Pointers.ACTION_POINTER_UP);
        assertEquals(8, Pointers.ACTION_POINTER_INDEX_SHIFT);
    }

    @Test
    public void oneFinger() {
        Pointers p = new Pointers();
        Pointers.Event down = p.apply(Control.TOUCH_DOWN, 0, 10, 20, 1f);
        assertEquals(Pointers.ACTION_DOWN, down.action);
        assertTrue(down.first);
        assertEquals(1, down.count);
        assertArrayEquals(new int[] {0}, down.ids);
        Pointers.Event move = p.apply(Control.TOUCH_MOVE, 0, 15, 25, 0.5f);
        assertEquals(Pointers.ACTION_MOVE, move.action);
        assertFalse(move.first);
        assertEquals(15f, move.xs[0], 0f);
        assertEquals(25f, move.ys[0], 0f);
        assertEquals(0.5f, move.pressures[0], 0f);
        Pointers.Event up = p.apply(Control.TOUCH_UP, 0, 16, 26, 0f);
        assertEquals(Pointers.ACTION_UP, up.action);
        assertEquals(16f, up.xs[0], 0f);
        assertEquals(0, p.count());
        // nothing down: moves, ups and a cancel do nothing
        assertNull(p.apply(Control.TOUCH_MOVE, 0, 1, 1, 1f));
        assertNull(p.apply(Control.TOUCH_UP, 0, 1, 1, 1f));
        assertNull(p.apply(Control.TOUCH_CANCEL, 0, 1, 1, 1f));
    }

    @Test
    public void severalFingers() {
        Pointers p = new Pointers();
        assertEquals(Pointers.ACTION_DOWN, p.apply(Control.TOUCH_DOWN, 3, 1, 1, 1f).action);
        Pointers.Event second = p.apply(Control.TOUCH_DOWN, 7, 2, 2, 1f);
        assertEquals(pointerAction(Pointers.ACTION_POINTER_DOWN, 1), second.action);
        assertArrayEquals(new int[] {3, 7}, second.ids);
        Pointers.Event third = p.apply(Control.TOUCH_DOWN, 0, 3, 3, 1f);
        assertEquals(pointerAction(Pointers.ACTION_POINTER_DOWN, 2), third.action);
        assertEquals(3, third.count);
        // a move carries every finger
        Pointers.Event move = p.apply(Control.TOUCH_MOVE, 7, 9, 9, 1f);
        assertEquals(Pointers.ACTION_MOVE, move.action);
        assertEquals(3, move.count);
        assertEquals(9f, move.xs[1], 0f);
        assertEquals(1f, move.xs[0], 0f);
        // the middle finger goes up: its index, and it is still in that event
        Pointers.Event up = p.apply(Control.TOUCH_UP, 7, 10, 10, 0f);
        assertEquals(pointerAction(Pointers.ACTION_POINTER_UP, 1), up.action);
        assertArrayEquals(new int[] {3, 7, 0}, up.ids);
        assertEquals(10f, up.xs[1], 0f);
        assertEquals(2, p.count());
        Pointers.Event after = p.apply(Control.TOUCH_MOVE, 0, 4, 4, 1f);
        assertArrayEquals(new int[] {3, 0}, after.ids);
        // the first one up: POINTER_UP index 0; the last: UP
        assertEquals(pointerAction(Pointers.ACTION_POINTER_UP, 0), p.apply(Control.TOUCH_UP, 3, 1, 1, 0f).action);
        assertEquals(Pointers.ACTION_UP, p.apply(Control.TOUCH_UP, 0, 4, 4, 0f).action);
        assertEquals(0, p.count());
    }

    @Test
    public void cancelEndsAll() {
        Pointers p = new Pointers();
        p.apply(Control.TOUCH_DOWN, 1, 1, 1, 1f);
        p.apply(Control.TOUCH_DOWN, 2, 2, 2, 1f);
        Pointers.Event c = p.apply(Control.TOUCH_CANCEL, 5, 0, 0, 0f);
        assertEquals(Pointers.ACTION_CANCEL, c.action);
        assertEquals(2, c.count);
        assertEquals(0, p.count());
        assertTrue(p.apply(Control.TOUCH_DOWN, 2, 2, 2, 1f).first);
    }

    @Test
    public void aSecondDownOfTheSameFingerIsAMove() {
        Pointers p = new Pointers();
        p.apply(Control.TOUCH_DOWN, 4, 1, 1, 1f);
        Pointers.Event again = p.apply(Control.TOUCH_DOWN, 4, 5, 5, 1f);
        assertEquals(Pointers.ACTION_MOVE, again.action);
        assertEquals(1, again.count);
        assertEquals(5f, again.xs[0], 0f);
    }

    @Test
    public void tenFingers() {
        Pointers p = new Pointers();
        for (int id = 0; id < Control.MAX_POINTERS; id++) {
            Pointers.Event e = p.apply(Control.TOUCH_DOWN, id, id, id, 1f);
            assertEquals(id + 1, e.count);
        }
        assertEquals(10, p.count());
    }
}
