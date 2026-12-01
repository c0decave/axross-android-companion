package io.github.c0decave.axross.companion.protocol;

import java.util.List;

/**
 * Which text on a chat screen is the chat's title (buddy reviews 5-7):
 * plain Java over a flat list of the window's nodes, so it is tested
 * without a phone; ControlService turns the accessibility tree into that
 * list.
 *
 * <p>The title is the topmost text of the window's top fifth, above the
 * field and over the field's own column (a two-pane layout's list header
 * beside it does not count), its first line only. Texts known not to be a
 * title ({@link Messenger#notATitle}) are passed over, and a title found
 * below one of them is not trusted. A container's content description is
 * only a fallback, when no text node gave a title, and never from a
 * clickable or focusable node, a button or an image, or a navigation label
 * ("Navigate up", "Back", ...): WhatsApp's Up button is such a container,
 * and would otherwise be every chat's "title" (buddy review 7, N7-L3). A
 * title from a description is cut at its first ", " (a subtitle after it)
 * and never strong: its kind is "window".
 */
public final class TitleRule {
    private TitleRule() {
    }

    /** One node as the rule sees it. */
    public static final class Node {
        final String text;
        final String description;
        final String className;
        final int childCount;
        final boolean clickable;
        final boolean focusable;
        final boolean editable;
        final boolean password;
        final boolean visible;
        final int left;
        final int top;
        final int right;
        final int bottom;

        public Node(String text, String description, String className, int childCount,
                boolean clickable, boolean focusable, boolean editable, boolean password, boolean visible,
                int left, int top, int right, int bottom) {
            this.text = text;
            this.description = description;
            this.className = className == null ? "" : className;
            this.childCount = childCount;
            this.clickable = clickable;
            this.focusable = focusable;
            this.editable = editable;
            this.password = password;
            this.visible = visible;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
    }

    /** The title found ("" none) and how far it is trusted. */
    public static final class Pick {
        public final String title;
        /** "title" (a text node's, trusted), "window" (a description's, or under a non-title), "" (none). */
        public final String kind;

        Pick(String title, String kind) {
            this.title = title;
            this.kind = kind;
        }
    }

    /** No title found. */
    public static final Pick NONE = new Pick("", "");

    private static String firstLine(String s) {
        int nl = s.indexOf('\n');
        return nl >= 0 ? s.substring(0, nl) : s;
    }

    /** A description's node that can't be a title's container. */
    static boolean noTitleContainer(Node n) {
        String c = n.className;
        return n.clickable || n.focusable || n.childCount == 0
                || c.endsWith("ImageButton") || c.endsWith("ImageView") || c.endsWith("Button");
    }

    public static Pick pick(List<Node> nodes, int windowTop, int windowHeight,
            int fieldLeft, int fieldTop, int fieldRight) {
        int band = windowTop + Math.max(1, windowHeight / 5);
        int slack = (fieldRight - fieldLeft) / 4;
        int colLeft = fieldLeft - slack;
        int colRight = fieldRight + slack;
        String text = "";
        int textTop = Integer.MAX_VALUE;
        int textLeft = Integer.MAX_VALUE;
        String desc = "";
        int descTop = Integer.MAX_VALUE;
        int descLeft = Integer.MAX_VALUE;
        int skippedTop = Integer.MAX_VALUE;
        for (Node n : nodes) {
            if (!n.visible || n.editable || n.password || n.right <= n.left || n.bottom <= n.top) {
                continue;
            }
            int mid = (n.left + n.right) / 2;
            if (n.top >= band || n.bottom > fieldTop || mid < colLeft || mid > colRight) {
                continue;
            }
            if (n.text != null) {
                String s = Messenger.normal(firstLine(n.text));
                if (s.isEmpty()) {
                    continue;
                }
                if (Messenger.notATitle(s)) {
                    skippedTop = Math.min(skippedTop, n.top);
                } else if (n.top < textTop || (n.top == textTop && n.left < textLeft)) {
                    text = s;
                    textTop = n.top;
                    textLeft = n.left;
                }
            } else if (n.description != null && !noTitleContainer(n)) {
                String d = firstLine(n.description);
                int comma = d.indexOf(", ");
                String s = Messenger.normal(comma > 0 ? d.substring(0, comma) : d);
                if (s.isEmpty() || Messenger.notATitle(s)) {
                    continue;
                }
                if (n.top < descTop || (n.top == descTop && n.left < descLeft)) {
                    desc = s;
                    descTop = n.top;
                    descLeft = n.left;
                }
            }
        }
        if (!text.isEmpty()) {
            return new Pick(text, skippedTop < textTop ? "window" : "title");
        }
        if (!desc.isEmpty()) {
            return new Pick(desc, "window");
        }
        return NONE;
    }
}
