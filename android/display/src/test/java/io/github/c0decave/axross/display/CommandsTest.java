package io.github.c0decave.axross.display;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The lines from the computer (docs/ADB-DISPLAY.md, "Lines"). */
public class CommandsTest {
    @Test
    public void theFourWords() {
        assertEquals(Commands.OFF, Commands.parse("off"));
        assertEquals(Commands.ON, Commands.parse("on"));
        assertEquals(Commands.STATE, Commands.parse("state"));
        assertEquals(Commands.QUIT, Commands.parse("quit"));
        // (a CR from a Windows end, spaces)
        assertEquals(Commands.OFF, Commands.parse(" off\r"));
    }

    @Test
    public void anythingElseIsUnknown() {
        assertEquals(Commands.UNKNOWN, Commands.parse(null));
        assertEquals(Commands.UNKNOWN, Commands.parse(""));
        assertEquals(Commands.UNKNOWN, Commands.parse("OFF"));
        assertEquals(Commands.UNKNOWN, Commands.parse("off now"));
        assertEquals(Commands.UNKNOWN, Commands.parse(new String(new char[100]).replace('\0', 'x')));
    }
}
