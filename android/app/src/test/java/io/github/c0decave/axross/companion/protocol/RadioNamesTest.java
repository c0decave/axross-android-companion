package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Revision 5: telephony.info's names and values. */
public class RadioNamesTest {
    @Test
    public void networkTypes() {
        assertEquals("lte", RadioNames.networkType(13));
        assertEquals("nr", RadioNames.networkType(20));
        assertEquals("gsm", RadioNames.networkType(16));
        assertEquals("iwlan", RadioNames.networkType(18));
        assertEquals("unknown", RadioNames.networkType(0));
        assertEquals("unknown", RadioNames.networkType(-1));
        assertEquals("unknown", RadioNames.networkType(99));
    }

    @Test
    public void simStates() {
        assertEquals("ready", RadioNames.simState(5));
        assertEquals("absent", RadioNames.simState(1));
        assertEquals("unknown", RadioNames.simState(0));
        assertEquals("unknown", RadioNames.simState(42));
    }

    /** UNAVAILABLE and values out of range are null; the rest a Long. */
    @Test
    public void values() {
        assertNull(RadioNames.value(Integer.MAX_VALUE, -140, -44));
        assertNull(RadioNames.value(-200, -140, -44));
        assertNull(RadioNames.value(0, -140, -44));
        assertEquals(-96L, RadioNames.value(-96, -140, -44));
        assertTrue(RadioNames.value(-44, -140, -44) instanceof Long);
    }

    @Test
    public void theRevisionAndCapability() {
        assertEquals(5, Protocol.REVISION);
        assertTrue(Protocol.CAPABILITIES.contains("telephony.info"));
    }
}
