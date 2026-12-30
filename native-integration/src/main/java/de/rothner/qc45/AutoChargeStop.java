package de.rothner.qc45;

import java.security.SecureRandom;
import java.util.Arrays;

/** Loopback UI only. Never accept a connector, tag or transaction number from the client. */
final class AutoChargeStop {
    static final byte FUNCTION = 65;
    private static final byte VERSION = 1, QUERY = 0, OFFER = 1, REQUESTED = 2, CONFIRM = 3;
    private static final long FRESH_NS = 2500000000L;
    private final ReflectionQC45 station;
    private final FleetAutoCharge policy;
    private final SecureRandom random = new SecureRandom();
    private SessionAccess.Entry offered, requested;
    private final byte[] ticket = new byte[19];
    private long refreshed;

    AutoChargeStop(ReflectionQC45 station, FleetAutoCharge policy) {
        this.station = station;
        this.policy = policy;
    }

    static boolean valid(byte[] pdu) {
        return pdu.length >= 3 && pdu[0] == FUNCTION && pdu[1] == VERSION
            && ((pdu[2] == QUERY && pdu.length == 3) || (pdu[2] == CONFIRM && pdu.length == 19));
    }

    // Keep an offer alive only while the UI is polling the same live session.
    // Consume it before abortCharge, even if the native call or its reply fails.
    synchronized byte[] exchange(byte[] pdu, long now) throws Exception {
        SessionAccess.Entry live = station.liveCcsSession();
        if (live != requested) requested = null;
        if (requested != null)
            return pdu[2] == QUERY ? new byte[] { FUNCTION, VERSION, REQUESTED } : unavailable();
        if (!policy.owns(live) || !station.canStopAutoCharge(live)) {
            offered = null;
            return unavailable();
        }
        if (live != offered || now - refreshed < 0 || now - refreshed > FRESH_NS) offered = null;
        if (pdu[2] == QUERY) {
            if (offered == null) {
                random.nextBytes(ticket);
                ticket[0] = FUNCTION;
                ticket[1] = VERSION;
                ticket[2] = OFFER;
                offered = live;
            }
            refreshed = now;
            return ticket.clone();
        }
        if (offered == null) return unavailable();
        byte[] expected = ticket.clone();
        expected[2] = CONFIRM;
        if (!Arrays.equals(expected, pdu)) return unavailable();
        offered = null;
        station.stopConfirmedAutoCharge(live);
        requested = live;
        return new byte[] { FUNCTION, VERSION, REQUESTED };
    }

    private static byte[] unavailable() { return new byte[] { FUNCTION, VERSION, 0 }; }
}
