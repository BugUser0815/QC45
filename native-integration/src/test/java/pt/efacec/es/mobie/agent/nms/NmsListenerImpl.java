package pt.efacec.es.mobie.agent.nms;

import de.rothner.qc45.AutoChargeStopTest.Central;

/** Test double for the two EVCSD calls reached via reflection. */
public final class NmsListenerImpl {
    private final Central station;
    public NmsListenerImpl(Central station) { this.station = station; }
    public boolean remoteStartCharge(String unused, String tag, int connector) {
        station.remote = true;
        return true;
    }
    public boolean abortCharge(String connector, String transaction, String unused) {
        station.calls++;
        station.target = connector + "/" + transaction;
        return station.accept;
    }
}
