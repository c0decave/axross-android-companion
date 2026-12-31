package io.github.c0decave.axross.clipboard;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The lines on stdin and stdout (docs/ADB-CLIPBOARD.md, "Lines"). */
public class WireTest {
    @Test
    public void commands() {
        assertEquals(Wire.GET, Wire.parse("get").kind);
        assertEquals(-1, Wire.parse("get").reveal);
        assertEquals(1234, Wire.parse("get reveal 1234").reveal);
        assertEquals(Wire.SET_TEXT, Wire.parse("settext 5").kind);
        assertEquals(5, Wire.parse("settext 5").length);
        assertEquals(false, Wire.parse("settext 5").secret);
        assertEquals(true, Wire.parse("settext-secret 5").secret);
        assertEquals(Wire.WATCH, Wire.parse("watch on").kind);
        assertEquals(true, Wire.parse("watch on").on);
        assertEquals(false, Wire.parse("watch off").on);
        assertEquals(Wire.QUIT, Wire.parse("quit").kind);
    }

    @Test
    public void whatIsNotACommand() {
        for (String bad : new String[] {null, "", "Get", "get reveal", "get reveal -1", "get reveal x",
                "settext", "settext -1", "settext 400001", "settext 99999999999", "watch", "watch yes",
                "get  reveal 1"}) {
            assertEquals(String.valueOf(bad), Wire.BAD, Wire.parse(bad).kind);
        }
        assertEquals(400_000, Wire.parse("settext 400000").length);
    }

    @Test
    public void answers() {
        assertEquals("@C CLIP 7 none", Wire.clip(7, "none"));
        assertEquals("@C CLIP 7 text - 3", Wire.text(7, "-", 3));
        assertEquals("@C CLIP 0 image image/png 8", Wire.image(0, "image/png", 8));
        assertEquals("@C CLIP 7 toobig text", Wire.clip(7, "toobig text"));
    }
}
