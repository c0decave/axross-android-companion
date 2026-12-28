package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * The consent rules the app's glue applies, run with fakes (review of M2, round 2, G4): what a source grep cannot
 * check - the condition, the order, the reasons.
 */
public class ConsentRulesTest {
    /** The log of calls, in order. */
    private final List<String> log = new ArrayList<>();

    private ConsentRules.Switch sw(final boolean on) {
        return new ConsentRules.Switch() {
            @Override
            public boolean relayOn() {
                return on;
            }

            @Override
            public void relayOff(String why) {
                log.add("off:" + why);
            }
        };
    }

    private final ConsentRules.Sessions sessions = new ConsentRules.Sessions() {
        @Override
        public void closeSealed(String why) {
            log.add("close:" + why);
        }
    };

    @Test
    public void forgettingTurnsTheSwitchOffFirstWithForgottenThenClosesTheSealedSessions() {
        ConsentRules.afterForget(sw(true), sessions);
        assertEquals("[off:forgotten, close:forgotten]", log.toString());
    }

    @Test
    public void forgettingWithTheSwitchOffTouchesNoSwitchButStillClosesTheSessions() {
        ConsentRules.afterForget(sw(false), sessions);
        assertEquals("[close:forgotten]", log.toString());
    }

    @Test
    public void onlyTheRelaySwitchTurnedOffEndsTheRelays() {
        assertEquals("switched_off", ConsentRules.relayEndFor("relay", false, null));
        assertEquals("forgotten", ConsentRules.relayEndFor("relay", false, "forgotten"));
        assertNull(ConsentRules.relayEndFor("relay", true, null));
        assertNull(ConsentRules.relayEndFor("screen", false, null));
        assertNull(ConsentRules.relayEndFor("clipboard", false, "forgotten"));
    }

    @Test
    public void theNoticesActionsStopWithStoppedByUserAndRepostWhenSwipedAway() {
        final List<String> calls = new ArrayList<>();
        ConsentRules.Relays relays = new ConsentRules.Relays() {
            @Override
            public void stop(String why) {
                calls.add("stop:" + why);
            }
        };
        Runnable repost = new Runnable() {
            @Override
            public void run() {
                calls.add("repost");
            }
        };
        ConsentRules.onNoticeAction(ConsentRules.ACTION_STOP, relays, repost);
        ConsentRules.onNoticeAction(ConsentRules.ACTION_DISMISSED, relays, repost);
        ConsentRules.onNoticeAction("something.else", relays, repost);
        ConsentRules.onNoticeAction(null, relays, repost);
        assertEquals("[stop:stopped_by_user, repost]", calls.toString());
    }

    @Test
    public void theNoticeIsShownOnlyWhenTheAppAndTheChannelAllowIt() {
        // (the truth table of review 1's F3)
        assertTrue("app on, no such channel", ConsentRules.connectionShown(true, null));
        assertTrue("app on, channel low", ConsentRules.connectionShown(true, 2));
        assertTrue("app on, channel default", ConsentRules.connectionShown(true, 3));
        assertFalse("app on, channel blocked", ConsentRules.connectionShown(true, ConsentRules.IMPORTANCE_NONE));
        assertFalse("app blocked", ConsentRules.connectionShown(false, null));
        assertFalse("app blocked, channel on", ConsentRules.connectionShown(false, 3));
    }
}
