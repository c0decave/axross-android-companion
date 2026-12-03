package io.github.c0decave.axross.companion.protocol;

/**
 * "Show me this switch" from the shell (docs/PROTOCOL.md, section 11,
 * "Opening a switch for the user"): {@code am start -n
 * <package>/io.github.c0decave.axross.companion.ShellStartActivity --es
 * show_optin control} opens the app's screen scrolled to that switch and
 * marks it, so that the phone's user can turn it on with one tap. It only
 * shows: nothing here, in ShellStartActivity or in MainActivity's marking
 * changes a switch - the user's tap does (the capability {@code
 * optins.show}).
 *
 * <p>Only the shell can ask: ShellStartActivity (and ScreenCaptureActivity,
 * for "screen") are guarded by DUMP. MainActivity, which any app may
 * start, still takes nothing from its intent: the switch to mark is handed
 * over in the app's own memory ({@link #offer}, {@link #take}), for
 * {@link #TTL_MS} only, once.
 */
public final class ShowOptIn {
    /** The string extra of ShellStartActivity. */
    public static final String EXTRA = "show_optin";
    /** An offer not taken by MainActivity within this long is dropped. */
    public static final long TTL_MS = 10_000;

    private String pending;
    private long offeredAt;

    /** What ShellStartActivity does with its intent. */
    public static final class Plan {
        /** Start the service (with the token, when there is one). */
        public final boolean startService;
        /** Open the app's screen at this switch (null: don't open it). */
        public final String show;

        Plan(boolean startService, String show) {
            this.startService = startService;
            this.show = show;
        }
    }

    /**
     * ShellStartActivity's intent: {@code token} its "token" extra (null:
     * none), {@code hasShow} whether it has the "show_optin" extra at all,
     * {@code show} that extra's value. Without "show_optin" it is the start
     * it always was (the service, with the token if any). With it, it
     * opens the switch - and starts the service only when a token came
     * too: showing a switch starts nothing else. A name that is not a
     * switch shows nothing.
     */
    public static Plan plan(String token, boolean hasShow, Object show) {
        if (!hasShow) {
            return new Plan(true, null);
        }
        return new Plan(token != null, parse(show));
    }

    /**
     * The switch an extra names, or null: only the exact name of one of
     * {@link Protocol#OPTINS} (not the mirror's app list, not another key
     * of the app's preferences, not a different case).
     */
    public static String parse(Object extra) {
        if (!(extra instanceof String)) {
            return null;
        }
        String s = (String) extra;
        for (String name : Protocol.OPTINS) {
            if (name.equals(s)) {
                return name;
            }
        }
        return null;
    }

    /** ShellStartActivity (the shell's) offers a switch to mark, at {@code nowMs}. */
    public synchronized void offer(String name, long nowMs) {
        String n = parse(name);
        if (n == null) {
            return;
        }
        pending = n;
        offeredAt = nowMs;
    }

    /**
     * MainActivity takes the switch to mark, once: null when none was
     * offered, it was taken already, or it is older than {@link #TTL_MS}
     * (or from a clock that went back).
     */
    public synchronized String take(long nowMs) {
        String n = pending;
        pending = null;
        if (n == null || nowMs < offeredAt || nowMs - offeredAt > TTL_MS) {
            return null;
        }
        return n;
    }
}
