package io.github.c0decave.axross.display;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The guard restores at the pipe's end exactly when the display was left off. */
public class GuardStateTest {
    @Test
    public void nothingSaidNothingRestored() {
        assertFalse(new GuardState().restoreAtEnd());
    }

    @Test
    public void offThenEndRestores() {
        GuardState g = new GuardState();
        g.feed('1');
        assertTrue(g.restoreAtEnd());
    }

    @Test
    public void onAgainThenEndLeavesIt() {
        GuardState g = new GuardState();
        g.feed('1');
        g.feed('0');
        assertFalse(g.restoreAtEnd());
        g.feed('1');
        g.feed('1');
        assertTrue(g.restoreAtEnd());
    }

    @Test
    public void otherBytesChangeNothing() {
        GuardState g = new GuardState();
        g.feed('1');
        g.feed('\n');
        g.feed(-1);
        g.feed('x');
        assertTrue(g.restoreAtEnd());
    }
}
