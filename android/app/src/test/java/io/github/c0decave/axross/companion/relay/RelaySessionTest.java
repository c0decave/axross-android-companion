package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import io.github.c0decave.axross.companion.protocol.Frame;
import io.github.c0decave.axross.companion.protocol.Json;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.After;
import org.junit.Test;

/**
 * The relay inside a real Session (docs/PROTOCOL.md, section 14): relay.enable and kind 0x10 on a sealed
 * session, the capability, the limit of two relay sessions, the switch, Stop, the build types, and what the
 * computer sees when the carrier or the phone's side goes away. The phone's end is the real Session and
 * RelayHub; the computer's end is a client that does what buddy does ({@link SealedRig}).
 */
public class RelaySessionTest {
    private SealedRig rig;

    @After
    public void close() {
        if (rig != null) {
            rig.close();
        }
    }

    private SealedRig rig(String buildType) throws Exception {
        rig = new SealedRig(buildType);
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

    // -- the capability --------------------------------------------------------------------------

    @Test
    public void helloOffersRelayOnlyWhileTheSwitchIsOn() throws Exception {
        SealedRig r = rig("user");
        r.switchOn.set(false);
        SealedRig.Client off = r.connect();
        off.handshake();
        assertFalse(off.capabilities().toString(), off.capabilities().contains("relay"));
        assertTrue("the exchange's own capability is there", off.capabilities().contains("auth.key"));
        r.switchOn.set(true);
        SealedRig.Client on = r.connect();
        on.handshake();
        assertTrue(on.capabilities().toString(), on.capabilities().contains("relay"));
    }

    @Test
    public void aHandlerWithoutARelayOffersNoCapabilityAndKnowsNoSuchMethod() throws Exception {
        rig = new SealedRig("user", false);
        SealedRig.Client c = rig.connect().sealed();
        assertFalse(c.capabilities().contains("relay"));
        assertEquals("unknown_method", c.errorCode(c.call("relay.enable", Json.obj("ver", 1L))));
    }

    // -- relay.enable, in the order section 14 gives ---------------------------------------------------

    @Test
    public void onASessionThatIsNotSealedItIsDeniedWhetherOrNotAComputerIsPinned() throws Exception {
        SealedRig r = rig("user");
        // pinned (the rig pins the computer's key), not sealed
        SealedRig.Client c = r.connect();
        c.handshake();
        assertEquals("denied", plainEnableCode(c));
        assertEquals(0, r.hub.sessions());
        // nothing pinned, not sealed
        r.pinned[0] = null;
        SealedRig.Client d = r.connect();
        d.handshake();
        assertEquals("denied", plainEnableCode(d));
        assertEquals(0, r.hub.sessions());
    }

    private String plainEnableCode(SealedRig.Client c) throws Exception {
        return c.plainCall("relay.enable", Json.obj("ver", 1L));
    }

    @Test
    public void withTheSwitchOffTheAnswerIsOptInRequiredAndNamesTheSwitch() throws Exception {
        SealedRig r = rig("user");
        r.switchOn.set(false);
        SealedRig.Client c = r.connect().sealed();
        Map<String, Object> a = c.enableRelay();
        assertEquals("opt_in_required", c.errorCode(a));
        assertEquals("relay", c.errorData(a).get("optin"));
        assertEquals(0, r.hub.sessions());
        // (turned on by the phone's user: the same session may ask again)
        r.switchOn.set(true);
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        assertEquals(1, r.hub.sessions());
    }

    @Test
    public void anEngBuildIsRefusedAndUserdebugAndUserAreNot() throws Exception {
        SealedRig eng = rig("eng");
        SealedRig.Client c = eng.connect().sealed();
        Map<String, Object> a = c.enableRelay();
        assertEquals("unavailable", c.errorCode(a));
        assertEquals("adbd_not_secure", c.errorData(a).get("reason"));
        assertEquals(0, eng.hub.sessions());
        eng.close();
        for (String type : new String[] {"userdebug", "user"}) {
            rig = new SealedRig(type);
            SealedRig.Client ok = rig.connect().sealed();
            Map<String, Object> r = ok.enableRelay();
            assertEquals(type + ": " + Json.write(r), Boolean.TRUE, r.get("ok"));
            assertEquals(1, rig.hub.sessions());
            rig.close();
        }
        rig = null;
    }

    @Test
    public void theAgreementIsAnsweredAndASecondEnableOnTheSameSessionIsBusy() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        Map<String, Object> a = c.enableRelay();
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) a.get("result");
        assertEquals(true, result.get("ok"));
        assertEquals(1L, result.get("ver"));
        assertEquals((long) RelayLimits.MAX_STREAMS, result.get("max_streams"));
        assertEquals(64L * 1024, result.get("window"));
        Map<String, Object> again = c.call("relay.enable", Json.obj("ver", 1L));
        assertEquals("busy", c.errorCode(again));
        assertEquals("already_enabled", c.errorData(again).get("reason"));
        assertEquals(1, r.hub.sessions());
        assertEquals("bad_request", c.errorCode(rigSecond().call("relay.enable", Json.obj("ver", 2L))));
    }

    private SealedRig.Client rigSecond() throws Exception {
        return rig.connect().sealed();
    }

    @Test
    public void aRelaySessionServesNothingButPingAndRelay() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        // (before relay.enable the session is an ordinary one)
        assertEquals(Boolean.TRUE, c.call("threads.list", Json.obj()).get("ok"));
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        assertEquals("denied", c.errorCode(c.call("threads.list", Json.obj())));
        assertEquals("denied", c.errorCode(c.call("subscribe", Json.obj("events", java.util.Arrays.asList("message.received")))));
        assertEquals(Boolean.TRUE, c.call("ping", Json.obj()).get("ok"));
        // (the relay is unharmed)
        MemPipe local = c.open();
        local.feed(new byte[] {1, 2, 3});
        SealedRig.await("echo", cond(() -> local.writtenCount() >= 44 + 3));
    }

    // -- at most two relay sessions for the paired computer ---------------------------------------------

    @Test
    public void aThirdRelaySessionIsBusyUntilOneEnds() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client a = r.connect().sealed();
        SealedRig.Client b = r.connect().sealed();
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, a.enableRelay().get("ok"));
        assertEquals(Boolean.TRUE, b.enableRelay().get("ok"));
        Map<String, Object> third = c.enableRelay();
        assertEquals("busy", c.errorCode(third));
        assertEquals("relay_sessions", c.errorData(third).get("reason"));
        assertEquals(2, r.hub.sessions());
        // (a session that is not a relay does not count, and one that ends frees its place)
        a.close();
        SealedRig.await("the first relay session ended", cond(() -> r.hub.sessions() == 1));
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        assertEquals(2, r.hub.sessions());
    }

    // -- data through the real session -----------------------------------------------------------------

    @Test
    public void bytesCrossTheSealedSessionBothWaysAndTheListenerHearsOfIt() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        MemPipe local = c.open();
        byte[] up = Link.pattern(7, 30_000);
        local.feed(up);
        // (the fake adbd answers the first bytes it gets with its AUTH request (44 bytes), and echoes what it gets)
        SealedRig.await("the answer and the echo", cond(() -> local.writtenCount() >= 44 + up.length));
        byte[] back = local.written();
        assertArrayEquals(up, java.util.Arrays.copyOfRange(back, 44, back.length));
        SealedRig.await("one stream is open", cond(() -> r.lastSessions == 1 && r.lastStreams == 1));
        assertTrue("traffic counts the data both ways", r.hub.snapshot()[2] >= 2L * up.length);
        assertTrue(r.changes.get() > 0);
    }

    // -- Stop ------------------------------------------------------------------------------------------

    @Test
    public void stopEndsEveryStreamWithShutdownAndTheSessionsWithAReason() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        MemPipe one = c.open();
        MemPipe two = c.open();
        SealedRig.await("both streams open", cond(() -> c.computerLog.has("opened 1") && c.computerLog.has("opened 2")));
        r.hub.stopAll("test");
        // (the computer is told why: RST(shutdown) for each stream, then the session's closing event)
        SealedRig.await("both streams reset with shutdown", cond(
                () -> c.computerLog.has("closed 1 " + Rst.SHUTDOWN + " peer") && c.computerLog.has("closed 2 " + Rst.SHUTDOWN + " peer")));
        SealedRig.await("the closing event", cond(() -> c.eventWithReason("session.closing", "relay_shutdown")));
        SealedRig.await("the relay session is gone", cond(() -> r.hub.sessions() == 0));
        // (and toward adbd: reset, never a clean end)
        SealedRig.await("adbd's side reset", cond(() -> {
            int aborted = 0;
            for (SealedRig.FakeAdbd.AdbdPipe p : r.adbd.all()) {
                if (p.aborted()) {
                    aborted++;
                }
            }
            return aborted >= 2;
        }));
        assertTrue(one.aborted() || one.closed());
        assertTrue(two.aborted() || two.closed());
    }

    @Test
    public void turningTheSwitchOffRefusesANewConnectionAtOnce() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        MemPipe first = c.open();
        SealedRig.await("open", cond(() -> c.computerLog.has("opened 1")));
        int connects = r.adbd.connects.get();
        r.switchOn.set(false);
        MemPipe second = c.open();
        // (RST(policy) toward the computer's pipe; adbd is not even probed)
        SealedRig.await("refused", cond(() -> second.aborted()));
        assertEquals(connects, r.adbd.connects.get());
        assertFalse("the first stream goes on until the app stops the relay", first.aborted());
    }

    // -- the carrier or the phone's side goes away --------------------------------------------------------

    @Test
    public void whenTheCarrierEndsEveryStreamIsResetTowardAdbdAndTheSessionIsForgotten() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        c.open();
        SealedRig.await("open", cond(() -> c.computerLog.has("opened 1")));
        c.close();
        SealedRig.await("the relay session is gone", cond(() -> r.hub.sessions() == 0));
        SealedRig.await("adbd's side reset", cond(() -> {
            for (SealedRig.FakeAdbd.AdbdPipe p : r.adbd.all()) {
                if (p.aborted()) {
                    return true;
                }
            }
            return false;
        }));
    }

    @Test
    public void whenThePhoneSideEndsTheComputerSeesTheEndAtOnceNotAHang() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        MemPipe local = c.open();
        SealedRig.await("open", cond(() -> c.computerLog.has("opened 1")));
        // (the process dies: its sockets close without a word - here the session's transport)
        c.session.close(null, false);
        SealedRig.await("the computer's relay ended", cond(() -> c.readerEnded));
        SealedRig.await("the computer's mux ended", cond(() -> c.computerLog.has("session transport_ended")));
        SealedRig.await("the computer's local pipe was reset", cond(() -> local.aborted()));
    }

    @Test
    public void aRelayFrameOnASessionThatDidNotEnableEndsItAsAProtocolError() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        // a PING in a relay frame, with no relay.enable
        c.sendSealed(Frame.relay(RelayFrame.ping(42L)));
        SealedRig.await("the session ended", cond(() -> c.readerEnded));
        assertEquals(0, r.hub.sessions());
    }

    @Test
    public void aBrokenRelayFrameEndsTheSessionAndEveryStream() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        c.open();
        SealedRig.await("open", cond(() -> c.computerLog.has("opened 1")));
        // DATA for a stream that does not exist
        c.sendSealed(Frame.relay(new byte[] {RelayFrame.DATA, 0, 9, 1}));
        SealedRig.await("the session ended", cond(() -> c.readerEnded));
        SealedRig.await("the relay is gone", cond(() -> r.hub.sessions() == 0));
    }

    @Test
    public void relayFramesAfterTheSessionEndedAreNotSent() throws Exception {
        SealedRig r = rig("user");
        SealedRig.Client c = r.connect().sealed();
        assertEquals(Boolean.TRUE, c.enableRelay().get("ok"));
        c.session.close("test", false);
        assertFalse(c.session.sendRelay(RelayFrame.pong(42L)));
    }
}
