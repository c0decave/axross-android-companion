package io.github.c0decave.axross.companion.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/**
 * The shell's {@code --es show_optin <switch>} on ShellStartActivity
 * (docs/PROTOCOL.md, section 11): it opens the app's screen at that switch,
 * marked - and changes nothing. The user's tap turns a switch on.
 */
public class ShowOptInTest {
    private static final long T0 = 1_000_000L;
    private static final String TOKEN = "abababababababababababababababababababababababababababababababab";

    @Test
    public void theExtraOpensTheScreenAtTheSwitchAndStartsNothingElse() {
        ShowOptIn.Plan p = ShowOptIn.plan(null, true, "control");
        assertEquals("control", p.show);
        // (showing a switch starts no service: only a token does)
        assertFalse(p.startService);
        p = ShowOptIn.plan(TOKEN, true, "screen");
        assertEquals("screen", p.show);
        assertTrue(p.startService);
        for (String name : Protocol.OPTINS) {
            assertEquals(name, ShowOptIn.plan(null, true, name).show);
        }
        assertTrue(Protocol.CAPABILITIES.contains("optins.show"));
    }

    @Test
    public void withoutTheExtraTheStartIsAsBefore() {
        ShowOptIn.Plan p = ShowOptIn.plan(null, false, null);
        assertTrue(p.startService);
        assertNull(p.show);
        p = ShowOptIn.plan(TOKEN, false, null);
        assertTrue(p.startService);
        assertNull(p.show);
    }

    @Test
    public void onlyTheExactNameOfASwitchIsShown() {
        // (the mirror's app list is a key of the same preferences, not a switch)
        for (Object bad : new Object[] {"mirrored", "CONTROL", "control ", " control", "", "control\u0000",
                "optins", "screen,control", null, 1, Boolean.TRUE}) {
            ShowOptIn.Plan p = ShowOptIn.plan(null, true, bad);
            assertNull(String.valueOf(bad), p.show);
            assertFalse(String.valueOf(bad), p.startService);
            assertNull(String.valueOf(bad), ShowOptIn.parse(bad));
        }
    }

    @Test
    public void theMarkIsHandedOverOnceAndOnlyForAWhile() {
        ShowOptIn s = new ShowOptIn();
        assertNull(s.take(T0));
        s.offer("control", T0);
        assertEquals("control", s.take(T0 + 50));
        // once
        assertNull(s.take(T0 + 60));
        // too late
        s.offer("screen", T0);
        assertNull(s.take(T0 + ShowOptIn.TTL_MS + 1));
        // a clock that went back
        s.offer("screen", T0);
        assertNull(s.take(T0 - 1));
        // the newest offer wins; a name that is no switch is not offered
        s.offer("screen", T0);
        s.offer("clipboard", T0 + 1);
        s.offer("mirrored", T0 + 2);
        assertEquals("clipboard", s.take(T0 + 3));
    }

    // --- changes nothing: the sources, read ---

    private static File sources() {
        return new File(Wire.protocolDir().getParentFile(),
                "android/app/src/main/java/io/github/c0decave/axross/companion");
    }

    private static String read(String name) throws Exception {
        return new String(Files.readAllBytes(new File(sources(), name).toPath()), StandardCharsets.UTF_8);
    }

    /** What turns a switch on or off, or writes the app's preferences. */
    private static final String[] CHANGES = {
        "OptIns.set", "setChecked", "toggle(", "performClick", "callOnClick", "getSharedPreferences",
        ".edit()", "setMirrored", "Settings.Secure", "Settings.System",
    };

    private static void changesNothing(String where, String code) {
        for (String c : CHANGES) {
            assertFalse(where + " calls " + c, code.contains(c));
        }
    }

    @Test
    public void showingASwitchChangesNothing() throws Exception {
        changesNothing("ShellStartActivity", read("ShellStartActivity.java"));
        changesNothing("ShowOptIn", new String(Files.readAllBytes(new File(sources(),
                "protocol/ShowOptIn.java").toPath()), StandardCharsets.UTF_8));
        String main = read("MainActivity.java");
        int begin = main.indexOf("// show-optin: begin");
        int end = main.indexOf("// show-optin: end");
        assertTrue("MainActivity's show-optin part", begin > 0 && end > begin);
        String part = main.substring(begin, end);
        // (it scrolls to the switch and marks it - and that is all)
        assertTrue(part.contains("smoothScrollTo"));
        assertTrue(part.contains("R.string.optin_asked"));
        changesNothing("MainActivity's marking", part.replace("no setChecked, no click, no OptIns call", ""));
        // the mark comes from the shell's activity, in memory - not from the intent
        assertTrue(main.contains("SHOW.take("));
        assertFalse(main.contains("getIntent()"));
        assertFalse(main.contains("getStringExtra"));
        String shell = read("ShellStartActivity.java");
        assertTrue(shell.contains("MainActivity.SHOW.offer("));
        assertTrue(shell.contains("new Intent(this, MainActivity.class)"));
        String capture = read("ScreenCaptureActivity.java");
        assertFalse(capture.contains("OptIns.set"));
    }

    /**
     * Nothing but the user's tap on a switch turns one on: OptIns.set is
     * called from MainActivity's switch listeners (a change by the user,
     * not by refresh()) and, to turn off only, from the notifications'
     * "Turn off" - nowhere else.
     */
    @Test
    public void onlyTheUsersTapTurnsASwitchOn() throws Exception {
        File[] files = sources().listFiles((d, n) -> n.endsWith(".java"));
        List<String> callers = new ArrayList<>();
        for (File f : files) {
            String code = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (code.contains("OptIns.set(")) {
                callers.add(f.getName());
            }
        }
        callers.sort(null);
        assertEquals(Arrays.asList("MainActivity.java", "OptOutReceiver.java"), callers);
        String[] main = read("MainActivity.java").split("\n");
        int n = 0;
        for (int i = 0; i < main.length; i++) {
            if (main[i].contains("OptIns.set(")) {
                n++;
                assertTrue("line " + (i + 1), main[i - 1].contains("if (!refreshing)"));
                assertTrue("line " + (i + 1), main[i - 2].contains("setOnCheckedChangeListener"));
            }
        }
        assertTrue(n >= 4);
        for (String line : read("OptOutReceiver.java").split("\n")) {
            if (line.contains("OptIns.set(")) {
                assertTrue(line, line.contains(", false)"));
            }
        }
    }
}
