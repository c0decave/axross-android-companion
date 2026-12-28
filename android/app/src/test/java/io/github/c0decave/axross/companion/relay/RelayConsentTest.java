package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Secure;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.After;
import org.junit.Test;

/**
 * The relay's consent, after the review of milestone 2 (docs/PROTOCOL.md, section 14): a session sealed before
 * the pairing was forgotten gets no relay; forgetting ends every sealed session, relays included, with the reason
 * {@code forgotten}; notifications blocked refuse the relay and end a running one; every way the phone ends a
 * relay has its own reason, which the computer sees (in the RST's text and in {@code session.closing}).
 */
public class RelayConsentTest {
    private SealedRig rig;

    @After
    public void close() {
        if (rig != null) {
            rig.close();
        }
    }

    private SealedRig rig() throws Exception {
        rig = new SealedRig("user");
        return rig;
    }

    private static Callable<Boolean> cond(final java.util.function.BooleanSupplier b) {
        return new Callable<Boolean>() {
            @Override
            public Boolean call() {
                return b.getAsBoolean();
            }
        };
    }

    // -- F1: the pairing this session was sealed with ----------------------------------------------------

    @Test
    public void aSessionSealedBeforeTheForgetGetsNoRelay() throws Exception {
        SealedRig r = rig();
        SealedRig.Client c = r.connect().sealed();
        r.forgetPairing();
        Map<String, Object> a = c.enableRelay();
        assertEquals(Json.write(a), "denied", c.errorCode(a));
        assertEquals(0, r.hub.sessions());
    }

    @Test
    public void aSessionSealedWithAnotherKeyThanThePinnedGetsNoRelay() throws Exception {
        SealedRig r = rig();
        SealedRig.Client c = r.connect().sealed();
        // (the pairing was forgotten and another computer paired: its key is the pinned one now)
        r.pinned[0] = new String[] {"p256", Secure.hex(SealedRig.p256().getPublic().getEncoded())};
        assertEquals("denied", c.errorCode(c.enableRelay()));
        assertEquals(0, r.hub.sessions());
    }

    @Test
    public void aRunningRelayRefusesANewOpenOnceThePairingIsGone() throws Exception {
        SealedRig r = rig();
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        c.open();
        SealedRig.await("open", cond(() -> c.computerLog.has("opened 1")));
        int connects = r.adbd.connects.get();
        r.forgetPairing();
        MemPipe second = c.open();
        SealedRig.await("refused", cond(second::aborted));
        assertEquals("adbd is not even probed", connects, r.adbd.connects.get());
    }

    @Test
    public void forgettingEndsEverySealedSessionAndTheRelaysWithForgotten() throws Exception {
        SealedRig r = rig();
        SealedRig.Client relay = r.connect().sealed();
        SealedRig.Client other = r.connect().sealed();
        SealedRig.Client unsealed = r.connect();
        unsealed.handshake();
        assertEquals(Boolean.TRUE, relay.enableRelay().get("ok"));
        relay.open();
        SealedRig.await("open", cond(() -> relay.computerLog.has("opened 1")));
        r.forgetPairing();
        RelayHub.pairingForgotten(r.hub, r.sessions);
        // (the relay: RST(shutdown, "forgotten") for the stream, then session.closing relay_forgotten)
        SealedRig.await("the stream's RST", cond(() -> relay.rstTexts.contains(Rst.SHUTDOWN + ":forgotten")));
        SealedRig.await("the relay's closing", cond(() -> "relay_forgotten".equals(relay.closingReason())));
        SealedRig.await("no relay left", cond(() -> r.hub.sessions() == 0));
        // (a sealed session that was no relay: closed at once, with the same reason)
        SealedRig.await("the other sealed session's closing", cond(() -> "forgotten".equals(other.closingReason())));
        SealedRig.await("the other session is over", cond(() -> other.readerEnded));
        // (a session that is not sealed is no computer's: a pairing may be running in it)
        assertTrue(unsealed.session.isOpen());
    }

    // -- G1: a session that ends between the pin check and the registration leaves nothing behind -------------

    @Test
    public void aSessionClosedInsideThePinCheckLeavesNoGhostRelay() throws Exception {
        final SealedRig r = rig();
        final SealedRig.Client c = r.connect().sealed();
        r.afterPinRead = new Runnable() {
            @Override
            public void run() {
                c.session.close("probe", false);
            }
        };
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    c.enableRelay();
                } catch (Exception ignored) {
                    // (the session is gone: no answer)
                }
            }
        });
        t.setDaemon(true);
        t.start();
        t.join(10_000);
        assertEquals("no entry for a session that is gone", 0, r.hub.sessions());
        assertTrue(!c.session.isRelay());
        // (and the slots are all there: two relays, then busy)
        assertEquals(Boolean.TRUE, r.connect().sealed().enableRelay().get("ok"));
        assertEquals(Boolean.TRUE, r.connect().sealed().enableRelay().get("ok"));
        SealedRig.Client third = r.connect().sealed();
        assertEquals("busy", third.errorCode(third.enableRelay()));
        assertEquals(2, r.hub.sessions());
    }

    @Test
    public void aFailingNotificationsCheckIsAnAnswerNotAnException() throws Exception {
        SealedRig r = rig();
        SealedRig.Client c = r.connect().sealed();
        r.notificationsThrow = true;
        Map<String, Object> a = c.enableRelay();
        assertEquals(Json.write(a), "unavailable", c.errorCode(a));
        assertEquals("notifications_off", c.errorData(a).get("reason"));
        assertEquals(0, r.hub.sessions());
        assertTrue(c.session.isOpen());
        r.notificationsThrow = false;
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
    }

    // -- G8: the contract's words, read from the fixtures buddy reads -------------------------------------

    @SuppressWarnings("unchecked")
    private static Map<String, Object> endReasons() throws Exception {
        return (Map<String, Object>) RelayFrameTest.fixture().get("end_reasons");
    }

    @SuppressWarnings("unchecked")
    @Test
    public void aSealedSessionThatIsNoRelayClosesWithTheBareReasonOfTheFixture() throws Exception {
        Map<String, Object> nonRelay = (Map<String, Object>) endReasons().get("closing_non_relay");
        String bare = (String) ((java.util.List<Object>) nonRelay.get("closing")).get(0);
        assertEquals("forgotten", bare);
        assertEquals(bare, nonRelay.get("treat_as"));
        SealedRig r = rig();
        SealedRig.Client other = r.connect().sealed();
        r.forgetPairing();
        RelayHub.pairingForgotten(r.hub, r.sessions);
        SealedRig.await("the closing", cond(() -> bare.equals(other.closingReason())));
    }

    @SuppressWarnings("unchecked")
    @Test
    public void rstPolicyRefusesOnlyThatOpenAndNeverEndsTheRelay() throws Exception {
        Map<String, Object> policy = (Map<String, Object>) endReasons().get("rst_policy");
        assertEquals(4L, policy.get("code"));
        assertEquals(Boolean.FALSE, policy.get("ends_session"));
        // (two different causes, the same refusal: the computer cannot tell them apart, and the relay lives on)
        SealedRig r = rig();
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        r.switchOn.set(false);
        SealedRig.await("refused (switch)", cond(c.open()::aborted));
        r.switchOn.set(true);
        r.forgetPairing();
        SealedRig.await("refused (pairing)", cond(c.open()::aborted));
        java.util.List<String> policyTexts = new java.util.ArrayList<>();
        for (String t : new java.util.ArrayList<>(c.rstTexts)) {
            if (t.startsWith(Rst.POLICY + ":")) {
                policyTexts.add(t);
            }
        }
        assertEquals(policyTexts.toString(), 2, policyTexts.size());
        assertEquals("the same words for both causes: the text does not tell", policyTexts.get(0), policyTexts.get(1));
        assertTrue(c.session.isOpen());
        assertEquals(1, r.hub.sessions());
        assertEquals(null, c.closingReason());
    }

    @SuppressWarnings("unchecked")
    @Test
    public void theBackoffOfTheFixtureIsTheDocumentedSchedule() throws Exception {
        Map<String, Object> b = (Map<String, Object>) endReasons().get("fgs_timeout_backoff");
        assertEquals(Arrays.asList(30L, 120L, 600L), b.get("delays_s"));
        assertEquals(3L, b.get("max_tries"));
        assertEquals(Boolean.FALSE, b.get("user_command_delayed"));
    }

    // -- F3: the notice must be visible --------------------------------------------------------------------

    @Test
    public void withNotificationsOffRelayEnableIsUnavailableWithAReasonToShow() throws Exception {
        SealedRig r = rig();
        r.notificationsOn.set(false);
        SealedRig.Client c = r.connect().sealed();
        Map<String, Object> a = c.enableRelay();
        assertEquals(Json.write(a), "unavailable", c.errorCode(a));
        assertEquals("notifications_off", c.errorData(a).get("reason"));
        @SuppressWarnings("unchecked")
        String message = (String) ((Map<String, Object>) a.get("error")).get("message");
        assertTrue(message, message.contains("notifications are off on the phone; the relay needs its notice and Stop button"));
        assertEquals(0, r.hub.sessions());
        // (the user turns them on: the same session may ask again)
        r.notificationsOn.set(true);
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
    }

    @Test
    public void theSwitchComesBeforeTheNotificationsAndTheNotificationsBeforeTheLimit() throws Exception {
        SealedRig r = rig();
        SealedRig.Client a = r.connect().sealed();
        SealedRig.Client b = r.connect().sealed();
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, a.enableRelay().get("ok"));
        assertEquals(Boolean.TRUE, b.enableRelay().get("ok"));
        r.notificationsOn.set(false);
        assertEquals("notifications_off", c.errorData(c.enableRelay()).get("reason"));
        r.switchOn.set(false);
        assertEquals("opt_in_required", c.errorCode(c.enableRelay()));
    }

    @Test
    public void notificationsBlockedWhileARelayRunsEndItWithItsOwnReason() throws Exception {
        SealedRig r = rig();
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        c.open();
        SealedRig.await("open", cond(() -> c.computerLog.has("opened 1")));
        int connects = r.adbd.connects.get();
        r.notificationsOn.set(false);
        // (an OPEN is refused at once, adbd is not even probed; the relay then ends)
        MemPipe refused = c.open();
        SealedRig.await("refused", cond(refused::aborted));
        assertEquals("adbd is not probed for a refused OPEN", connects, r.adbd.connects.get());
        SealedRig.await("the stream's RST", cond(() -> c.rstTexts.contains(Rst.SHUTDOWN + ":notifications_off")));
        SealedRig.await("the closing event", cond(() -> "relay_notifications_off".equals(c.closingReason())));
        SealedRig.await("no relay left", cond(() -> r.hub.sessions() == 0));
    }

    // -- F4: every end has its own reason ------------------------------------------------------------------

    @Test
    public void everyWayTheRelayEndsHasItsOwnReasonForTheComputer() throws Exception {
        for (String why : Arrays.asList(RelayEnd.STOPPED_BY_USER, RelayEnd.SWITCHED_OFF, RelayEnd.FORGOTTEN,
                RelayEnd.FGS_TIMEOUT, RelayEnd.NOTIFICATIONS_OFF, RelayEnd.SHUTDOWN)) {
            rig = new SealedRig("user");
            SealedRig.Client c = rig.connect().sealed();
            assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
            c.open();
            SealedRig.await("open", cond(() -> c.computerLog.has("opened 1")));
            rig.hub.stopAll(why);
            SealedRig.await(why + ": the RST", cond(() -> c.rstTexts.contains(Rst.SHUTDOWN + ":" + why)));
            SealedRig.await(why + ": the closing", cond(() -> ("relay_" + why).equals(c.closingReason())));
            rig.close();
        }
        rig = null;
    }

    @Test
    public void anUnknownReasonIsTheGenericShutdown() throws Exception {
        assertEquals("shutdown", RelayEnd.of("service_stopping"));
        assertEquals("shutdown", RelayEnd.of(null));
        assertEquals("shutdown", RelayEnd.of("pairing_forgotten"));
        assertEquals("forgotten", RelayEnd.of("forgotten"));
        assertNotNull(RelayEnd.of("x"));
    }

    // -- the review's probe: the same session counts once ----------------------------------------------------

    @Test
    public void maxTwoCountsTheSameSessionOnce() throws Exception {
        SealedRig r = rig();
        SealedRig.Client a = r.connect().sealed();
        assertEquals(Boolean.TRUE, a.enableRelay().get("ok"));
        assertEquals(1, r.hub.sessions());
        assertTrue(a.session.pinCurrent());
    }

    // -- the fingerprint as the screens show it ---------------------------------------------------------------

    @Test
    public void theFingerprintIsGroupedInFours() {
        assertEquals("3f2a 91bc 07de", Secure.group("3f2a91bc07de"));
        assertEquals("3f2a 91bc 07", Secure.group("3f2a91bc07"));
        assertEquals("", Secure.group(""));
        byte[] key = new byte[65];
        assertEquals(Secure.group(Secure.fingerprint(key)), Secure.fingerprintGrouped(key));
        assertEquals(14, Secure.fingerprintGrouped(key).length());
    }
}
