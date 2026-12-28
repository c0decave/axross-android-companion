package io.github.c0decave.axross.companion.relay;

import io.github.c0decave.axross.companion.protocol.ErrorCode;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.Params;
import io.github.c0decave.axross.companion.protocol.RequestException;

/**
 * Every answer of {@code relay.enable}, in the order the document gives (docs/PROTOCOL.md, section 14,
 * "relay.enable"): one pure decision over the request and what the session and the phone are, so that the
 * fixtures (protocol/fixtures/relay.json, "enable") and the companion's handler read the same rule.
 */
public final class RelayEnable {
    /** Relay sessions of one paired computer at once (a reconnect overlaps the old one's last moments). */
    public static final int MAX_PER_COMPUTER = 2;

    /** What the decision depends on besides the request. */
    public static final class State {
        public boolean authenticated = true;
        public boolean sealed = true;
        /** This session did relay.enable already. */
        public boolean relayEnabled;
        /** The phone's switch "relay" (the phone's user's). */
        public boolean switchOn = true;
        /** The phone's adbd is believed to ask for authentication (Build.TYPE: an app cannot read ro.adb.secure). */
        public boolean adbdSecure = true;
        /** The other relay sessions of the same paired computer that are open now. */
        public int otherRelaySessions;
    }

    private RelayEnable() {
    }

    /** What the phone can tell of adbd from an app: only the build type (best effort, see the document). */
    public static boolean adbdLooksSecure(String buildType) {
        return !"eng".equals(buildType) && !"userdebug".equals(buildType);
    }

    /**
     * The agreement, or the error: not authenticated ({@code handshake_required}); the parameters
     * ({@code bad_request}); not sealed ({@code denied}); already enabled on this session ({@code busy},
     * reason {@code already_enabled}); the switch off ({@code opt_in_required}, optin {@code relay});
     * adbd without authentication ({@code unavailable}, reason {@code adbd_not_secure}); too many relay
     * sessions of this computer ({@code busy}, reason {@code relay_sessions}).
     */
    public static RelayConfig check(Params params, State s) throws RequestException {
        if (!s.authenticated) {
            throw new RequestException(ErrorCode.HANDSHAKE_REQUIRED, "hello and auth first");
        }
        RelayConfig config = RelayConfig.fromRequest(params);
        if (!s.sealed) {
            throw new RequestException(ErrorCode.DENIED, "the relay needs a sealed session");
        }
        if (s.relayEnabled) {
            throw new RequestException(ErrorCode.BUSY, "this session is a relay already", Json.obj("reason", "already_enabled"));
        }
        if (!s.switchOn) {
            throw new RequestException(ErrorCode.OPT_IN_REQUIRED, "the phone's switch for the adb relay is off",
                    Json.obj("optin", "relay"));
        }
        if (!s.adbdSecure) {
            throw new RequestException(ErrorCode.UNAVAILABLE, "adbd on this phone may not ask for authentication",
                    Json.obj("reason", "adbd_not_secure"));
        }
        if (s.otherRelaySessions >= MAX_PER_COMPUTER) {
            throw new RequestException(ErrorCode.BUSY, "too many relay sessions", Json.obj("reason", "relay_sessions"));
        }
        return config;
    }
}
