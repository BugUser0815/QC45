package de.rothner.qc45;

/**
 * Read-only telemetry. No tag or observation here is used to authorize a charge.
 * A local Authorize is only a hint until the SAME token starts a transaction.
 * Never infer AutoCharge from a token's length or a global RemoteStart flag.
 */
final class SessionAccess {
    static final int RFID = 1, REMOTE = 2, AUTOCHARGE = 3, OCPP = 4;
    private static final long PENDING_MS = 60000L;

    static final class Entry {
        final int connector, method, tx;
        final String localId, idTag, evccId;
        final long startedAt;
        Entry(int connector, int method, int tx, String localId, String idTag, String evccId, long startedAt) {
            this.startedAt = startedAt;
            this.connector = connector;
            this.method = method;
            this.tx = tx;
            this.localId = localId;
            this.idTag = idTag;
            this.evccId = evccId;
        }
    }

    private static final class Hint {
        final String tag;
        final long at;
        Hint(String tag, long at) { this.tag = tag; this.at = at; }
        boolean matches(String token, long now) {
            return now >= at && now - at <= PENDING_MS && tag.equals(token);
        }
    }

    private final Hint[] remote = new Hint[4];
    private Hint local;
    private final Entry[] active = new Entry[4];
    private final long[] sequence = new long[4];
    private String previousCcsFlow;

    synchronized void authorized(String idTag, long now) { local = new Hint(idTag, now); }

    synchronized void remoteStart(int connector, String idTag, long now) {
        if (connector >= 1 && connector <= 3) remote[connector] = new Hint(idTag, now);
    }

    synchronized long begin(int connector) {
        if (connector < 1 || connector > 3) return -1;
        active[connector] = null;
        return ++sequence[connector];
    }

    synchronized void accepted(long request, int connector, int tx, String localId,
                               String idTag, long received, long startedAt, FleetAutoCharge.Vehicle vehicle,
                               boolean autoCharge) {
        if (connector < 1 || connector > 3 || tx < 0 || sequence[connector] != request) return;
        Hint start = remote[connector];
        remote[connector] = null;
        boolean card = local != null && local.matches(idTag, received);
        if (card) local = null;
        boolean fromBackend = start != null && start.matches(idTag, received);
        String evcc = null;
        if (connector == 2 && vehicle != null && !vehicle.flow.equals(previousCcsFlow)) {
            evcc = vehicle.evccId;
            previousCcsFlow = vehicle.flow;
        }
        int method = connector == 2 && autoCharge ? AUTOCHARGE
            : fromBackend ? REMOTE : card ? RFID : OCPP;
        active[connector] = new Entry(connector, method, tx, localId, idTag, evcc, startedAt);
    }

    synchronized void ended(int tx) {
        for (int c = 1; c <= 3; c++) {
            if (active[c] != null && active[c].tx == tx) active[c] = null;
        }
    }

    synchronized boolean authPending(long now) {
        return local != null && (now < local.at || now - local.at <= PENDING_MS);
    }

    synchronized Entry current(int connector) { return active[connector]; }

    Entry matched(int connector, Object nativeTransaction) {
        Entry e = current(connector);
        if (e == null || nativeTransaction == null) return null;
        try {
            // Same identity check as the four-hour timer. A missing or ambiguous
            // live identity must never expose an earlier driver's details.
            if (ReflectionQC45.timedStopTarget(nativeTransaction, e.tx, e.localId, e.startedAt) == null) return null;
            return current(connector) == e ? e : null;
        } catch (Exception unavailable) { return null; }
    }
}
