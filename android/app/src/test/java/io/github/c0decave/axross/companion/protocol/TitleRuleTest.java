package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/** Buddy reviews 6-7: which text is a chat's title, and how far it is trusted. */
public class TitleRuleTest {
    // a 1080 x 2400 window; the compose field at the bottom, nearly full width
    private static final int TOP = 0;
    private static final int HEIGHT = 2400;
    private static final int FIELD_LEFT = 40;
    private static final int FIELD_TOP = 2200;
    private static final int FIELD_RIGHT = 900;

    private static TitleRule.Node text(String t, int left, int top, int right, int bottom) {
        return new TitleRule.Node(t, null, "android.widget.TextView", 0, false, false, false, false, true,
                left, top, right, bottom);
    }

    private static TitleRule.Node container(String desc, boolean clickable, String cls, int children,
            int left, int top, int right, int bottom) {
        return new TitleRule.Node(null, desc, cls, children, clickable, clickable, false, false, true,
                left, top, right, bottom);
    }

    private static TitleRule.Pick pick(TitleRule.Node... nodes) {
        return TitleRule.pick(new ArrayList<>(Arrays.asList(nodes)), TOP, HEIGHT, FIELD_LEFT, FIELD_TOP, FIELD_RIGHT);
    }

    /** WhatsApp-like: the Up button is a container (arrow + avatar) "Navigate up", taller than the name. */
    private static List<TitleRule.Node> whatsApp(String name, boolean upClickable, boolean nameShown) {
        List<TitleRule.Node> n = new ArrayList<>();
        n.add(container("Navigate up", upClickable, "android.widget.LinearLayout", 2, 0, 60, 180, 200));
        if (nameShown) {
            n.add(text(name, 200, 80, 600, 140));
            n.add(text("online", 200, 140, 600, 180));
        }
        n.add(container("Video call", true, "android.widget.FrameLayout", 1, 700, 60, 820, 200));
        return n;
    }

    private static TitleRule.Pick pick(List<TitleRule.Node> nodes) {
        return TitleRule.pick(nodes, TOP, HEIGHT, FIELD_LEFT, FIELD_TOP, FIELD_RIGHT);
    }

    @Test
    public void theUpButtonIsNeverEveryChatsStrongTitle() {
        for (boolean clickable : new boolean[] {true, false}) {
            // the name shown: it is the title, the Up container never
            TitleRule.Pick anna = pick(whatsApp("Anna", clickable, true));
            TitleRule.Pick ben = pick(whatsApp("Ben", clickable, true));
            assertEquals("Anna", anna.title);
            assertEquals("title", anna.kind);
            assertNotEquals(anna.title, ben.title);
            // no name as text: the Up container's label is no title, and
            // nothing strong is claimed
            TitleRule.Pick a = pick(whatsApp("Anna", clickable, false));
            TitleRule.Pick b = pick(whatsApp("Ben", clickable, false));
            assertNotEquals("title", a.kind);
            assertNotEquals("title", b.kind);
            assertNotEquals("Navigate up", a.title);
        }
    }

    @Test
    public void aDescriptionIsOnlyAWeakFallback() {
        // Telegram-like: the header draws its text; its description "Anna, online"
        TitleRule.Pick p = pick(container("Anna, online", false, "android.widget.FrameLayout", 2, 150, 60, 700, 200));
        assertEquals("Anna", p.title);
        assertEquals("window", p.kind);
        // a text title wins over a description, and is strong
        p = pick(container("Anna, online", false, "android.widget.FrameLayout", 2, 150, 40, 700, 200),
                text("Anna", 200, 80, 600, 140));
        assertEquals("Anna", p.title);
        assertEquals("title", p.kind);
    }

    @Test
    public void buttonsImagesAndNavigationLabelsAreNoTitle() {
        for (String cls : new String[] {"android.widget.ImageButton", "android.widget.ImageView", "android.widget.Button"}) {
            assertEquals("", pick(container("Anna", false, cls, 1, 150, 60, 700, 200)).title);
        }
        assertEquals("", pick(container("Anna", true, "android.widget.FrameLayout", 1, 150, 60, 700, 200)).title);
        assertEquals("", pick(container("Anna", false, "android.widget.FrameLayout", 0, 150, 60, 700, 200)).title);
        for (String nav : new String[] {"Navigate up", "Back", "Zurück", "Nach oben", "More options", "Weitere Optionen"}) {
            assertEquals(nav, "", pick(container(nav, false, "android.widget.LinearLayout", 2, 0, 60, 180, 200)).title);
            assertEquals(nav, "", pick(text(nav, 0, 60, 180, 200)).title);
        }
    }

    @Test
    public void theColumnTheBandAndNonTitles() {
        // a two-pane list header beside the chat (left of the field's column)
        TitleRule.Pick p = TitleRule.pick(Arrays.asList(
                text("Chats List", 0, 40, 300, 100),
                text("Anna", 800, 60, 1100, 120)),
                TOP, HEIGHT, 700, FIELD_TOP, 1600);
        assertEquals("Anna", p.title);
        // a call bar above the title: the title is not trusted
        p = pick(text("Tap to return to call", 0, 0, 1080, 50), text("Anna", 200, 80, 600, 140));
        assertEquals("Anna", p.title);
        assertEquals("window", p.kind);
        // below the band, or below the field: no title
        assertEquals("", pick(text("Anna", 200, 700, 600, 760)).title);
        // a merged header: its first line
        assertEquals("Anna", pick(text("Anna\ntyping…", 200, 80, 600, 180)).title);
    }
}
