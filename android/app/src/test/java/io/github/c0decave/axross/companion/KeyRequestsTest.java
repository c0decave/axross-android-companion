package io.github.c0decave.axross.companion;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** A key frame waited for is asked again every 500 ms (review F2). */
public class KeyRequestsTest {
    @Test
    public void askedAgainEveryHalfSecondWhileWaited() {
        KeyRequests k = new KeyRequests();
        assertTrue("never asked: ask", k.due(1_000));
        k.asked(1_000);
        assertFalse(k.due(1_000));
        assertFalse(k.due(1_499));
        assertTrue(k.due(1_500));
        k.asked(1_600);
        assertFalse(k.due(2_000));
        assertTrue(k.due(2_100));
    }
}
