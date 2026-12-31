package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** clipboard.set_image's picture and the name it is served under. */
public class ClipImageTest {
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0};

    @Test
    public void thePartsBecomeThePicture() throws Exception {
        byte[] a = {(byte) 0x89, 'P', 'N', 'G'};
        byte[] b = {13, 10, 26, 10, 0};
        byte[] whole = ClipImage.join(new byte[][] {a, b}, "image/png");
        assertEquals(PNG.length, whole.length);
        assertEquals(10, whole[5]);
    }

    @Test(expected = RequestException.class)
    public void aPictureMustBeWhatItSays() throws Exception {
        ClipImage.join(new byte[][] {PNG}, "image/jpeg");
    }

    @Test
    public void names() {
        String n = ClipImage.name("0123456789abcdef0123456789abcdef", "image/png");
        assertEquals("0123456789abcdef0123456789abcdef.png", n);
        assertEquals("image/png", ClipImage.mimeOf(n));
        assertEquals("image/webp", ClipImage.mimeOf(n.replace("png", "webp")));
        for (String bad : new String[] {null, "", "..", "../x.png", "a.png", n + "/x", n.replace("png", "txt")}) {
            assertNull(String.valueOf(bad), ClipImage.mimeOf(bad));
        }
    }

    /** The picture the computer sent is read back by clipboard.get; nothing else of the companion's. */
    @Test
    public void onlyTheClipboardProviderOfTheCompanionIsOpened() {
        assertFalse(ClipSource.refused("io.github.c0decave.axross.companion.clipimage"));
        assertFalse(ClipSource.refused("io.github.c0decave.axross.companion.debug.clipimage"));
        assertTrue(ClipSource.refused("io.github.c0decave.axross.companion"));
        assertTrue(ClipSource.refused("io.github.c0decave.axross.companion.files.clipimage"));
    }
}
