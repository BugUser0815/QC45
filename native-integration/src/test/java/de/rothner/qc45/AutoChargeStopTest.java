package de.rothner.qc45;

import java.net.InetAddress;
import java.util.Arrays;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AutoChargeStopTest implements FleetAutoCharge.Station,
        FleetAutoCharge.Backend, FleetAutoCharge.Clock {
    private static final String TAG = "02AABBCCDDEE";
    private static final long START = 1767225600123L;
    private static final byte[] QUERY = {65, 1, 0};
    private static final byte[] SENT = {65, 1, 2};
    private final ReflectionQC45 station = new ReflectionQC45(Central.class, Object.class);
    private final FleetAutoCharge policy = new FleetAutoCharge(this, this, this, 3000, 15000);
    private final ModbusServer server = new ModbusServer(station,
        new ChargingLimitCoordinator(station, 5, 50, 5, 43), "0.0.0.0", 1502, "", 4);
    private final Central central = new Central();
    private InetAddress local;
    private long time;

    public static final class Central {
        static Central active;
        public boolean remote, accept = true;
        public int calls;
        public String target;
        final Outlet ccs = new Outlet(2), ac = new Outlet(3);
        public static Central getCurrentModule() { return active; }
        public Object[] getSatellites() { return new Object[] { ac, new Outlet(1), ccs }; }
        public boolean isRemoteStarted() { return remote; }
        public void setRemoteStarted(boolean value) { remote = value; }
    }

    public static final class Outlet {
        final int connector;
        ModbusServerTest.Transaction tx;
        Outlet(int id) { connector = id; }
        public int getSatelliteId() { return connector; }
        public boolean isCCSCharge() { return connector == 2; }
        public Outlet getSatelliteInfoDB() { return this; }
        public String getStationId() { return "sat" + connector; }
        public ModbusServerTest.Transaction getActiveTransaction() { return tx; }
        public int getCurrentPower() { return 0; }
        public int getMaxPower() { return connector == 3 ? 22 : 50; }
    }

    public String authorize(String tag) { return "{\"idTagInfo\":{\"status\":\"Accepted\"}}"; }
    public long monotonicMillis() { return time; }
    public long wallMillis() { return START + time; }
    public void start(String tag) throws Exception { station.startAutoCharge(tag); }
    public boolean available() { return central.ccs.tx == null; }
    public void stopIfOwned(String tag) { fail("Unexpected watchdog stop"); }

    @Before public void setup() throws Exception {
        Central.active = central;
        local = InetAddress.getByName("127.0.0.1");
        server.enableAutoChargeStop(policy);
        policy.observe(this, "0123456789abcdef0123456789abcdef", TAG);
        policy.authorizeCurrent();
        central.ccs.tx = new ModbusServerTest.Transaction(TAG);
        central.ccs.tx.confirm(77, START);
        central.ac.tx = new ModbusServerTest.Transaction("AC");
    }

    private void begin(boolean auto) {
        SessionAccess access = station.sessionAccess;
        access.accepted(access.begin(2), 2, 77, "1234", TAG, START, START, policy.vehicle(), auto);
    }

    private byte[] call(byte[] payload) throws Exception {
        return server.process(payload, 1, local, local);
    }

    private byte[] confirmRequest() throws Exception {
        policy.transactionStarted(2, TAG, 77, true);
        begin(true);
        byte[] ticket = call(QUERY);
        assertEquals(19, ticket.length);
        assertArrayEquals(ticket, call(QUERY));
        ticket[2] = 3;
        return ticket;
    }

    @Test public void onlyOwnedCcsStopsEvenAtZeroKwWithParallelRemoteAc() throws Exception {
        station.remoteStart("AC", 3);
        byte[] command = confirmRequest();
        byte[] screen = call(new byte[] {3, 0, 126, 0, 20});
        assertEquals(2, screen[7]); // active CCS
        assertEquals(3, screen[5] & 3); // DC and AC sessions
        time += 60000; // PLC observation expired, ownership of the transaction did not
        assertArrayEquals(SENT, call(command));
        assertEquals("sat2/77", central.target);
        assertTrue(station.isRemoteSession(3));
        assertTrue(central.remote);
        assertEquals(77, station.sessionAccess.current(2).tx); // wait for real StopTransaction
        assertArrayEquals(SENT, call(QUERY));
        assertArrayEquals(QUERY, call(command));
        assertEquals(1, central.calls);
        station.sessionAccess.ended(77);
        assertArrayEquals(QUERY, call(QUERY));
    }

    @Test public void appRfidUnconfirmedAndUnknownSessionsDoNotOfferStop() throws Exception {
        begin(true);
        assertArrayEquals(QUERY, call(QUERY));
        policy.transactionStarted(2, TAG, 77, true);
        begin(false);
        assertArrayEquals(QUERY, call(QUERY));
        station.sessionAccess.authorized(TAG, START);
        begin(false);
        assertArrayEquals(QUERY, call(QUERY));
        station.sessionAccess.remoteStart(2, TAG, START);
        begin(false);
        assertArrayEquals(QUERY, call(QUERY));
        begin(true);
        station.remoteStart(TAG, 2); // even an app using the same vehicle identifier
        assertArrayEquals(QUERY, call(QUERY));
        assertEquals(0, central.calls);
    }

    @Test public void neverCarryConfirmationAcrossTransactionsOrReusedNumbers() throws Exception {
        byte[] old = confirmRequest();
        begin(true);
        assertArrayEquals(QUERY, call(old));
        assertFalse(Arrays.equals(old, confirmRequest()));
        central.ccs.tx.confirm(77, START + 1);
        assertArrayEquals(QUERY, call(QUERY));
        central.ccs.tx = new ModbusServerTest.Transaction("DIFFERENT");
        central.ccs.tx.confirm(77, START);
        assertArrayEquals(QUERY, call(QUERY));
        central.ccs.tx = null;
        assertArrayEquals(QUERY, call(QUERY));
        assertEquals(0, central.calls);
    }

    @Test public void staleOfferOrShutdownRevokesTicket() throws Exception {
        byte[] current = confirmRequest();
        AutoChargeStop stop = new AutoChargeStop(station, policy);
        byte[] old = stop.exchange(QUERY, 1L);
        old[2] = 3;
        assertArrayEquals(QUERY, stop.exchange(old, 2500000002L));
        policy.shutdown();
        assertArrayEquals(QUERY, call(current));
        assertEquals(0, central.calls);
    }

    @Test public void lossOfOwnershipRevokesTicket() throws Exception {
        byte[] old = confirmRequest();
        policy.transactionEnded(77);
        assertArrayEquals(QUERY, call(old));
        assertEquals(0, central.calls);
    }

    @Test public void rejectionConsumesTicketAndRequiresNewConfirmation() throws Exception {
        byte[] command = confirmRequest();
        central.accept = false;
        try { call(command); fail(); }
        catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("abortCharge")); }
        assertArrayEquals(QUERY, call(command));
        assertEquals(1, central.calls);
        assertEquals(19, call(QUERY).length);
        assertArrayEquals(QUERY, call(command));
    }

    @Test public void noLanAccessWrongUnitTruncatedPacketsOrAlteredTicket() throws Exception {
        byte[] command = confirmRequest();
        InetAddress lan = InetAddress.getByName("192.0.2.1");
        reject(QUERY, 1, lan, local);
        reject(command, 1, lan, local);
        reject(command, 1, local, lan);
        reject(command, 2, local, local);
        reject(Arrays.copyOf(command, 18), 1, local, local);
        reject(new byte[] {65, 2, 0}, 1, local, local);
        reject(call(QUERY), 1, local, local);
        command[5] ^= 1;
        assertArrayEquals(QUERY, call(command));
        assertEquals(0, central.calls);
    }

    private void reject(byte[] request, int unit, InetAddress peer, InetAddress address) throws Exception {
        try { server.process(request, unit, peer, address); fail("Unexpected access"); }
        catch (Exception denied) { assertEquals("ModbusException", denied.getClass().getSimpleName()); }
    }
}
