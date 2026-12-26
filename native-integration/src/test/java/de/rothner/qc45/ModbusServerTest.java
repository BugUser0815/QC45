package de.rothner.qc45;

import java.net.InetAddress;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class ModbusServerTest {
    public static final class TestCentral {
        static final Satellite ac = new Satellite(3);
        static final Satellite ccs = new Satellite(2);
        public static TestCentral getCurrentModule() { return new TestCentral(); }
        public Object[] getSatellites() { return new Object[] { ac, new Satellite(1), ccs }; }
    }

    public static final class Satellite {
        final int connector;
        Transaction transaction;
        Satellite(int connector) { this.connector = connector; }
        public int getSatelliteId() { return connector; }
        public int getCurrentPower() { return 0; }
        public int getMaxPower() { return 35; }
        public Transaction getActiveTransaction() { return transaction; }
        public String getUser() { return "old-card"; }
    }

    public static final class Transaction {
        final String card;
        String identity = "1234";
        Short reported;
        java.util.Calendar start;
        Transaction(String card) { this.card = card; }
        public Short getStartReported() { return reported; }
        public java.util.Calendar getStartTime() { return start; }
        void confirm(int tx, long time) {
            identity = String.valueOf(tx);
            reported = Short.valueOf((short)1);
            start = java.util.Calendar.getInstance();
            start.setTimeInMillis(time);
        }
        public String getClientId() { return card; }
        public String getUniqueId() { return identity; }
    }

    private static void assertIdentifier(ModbusServer server, int address, String value) throws Exception {
        byte[] response = server.read(3, new byte[] { 3, 0, (byte)address, 0, 17 });
        byte[] expected = new byte[36];
        expected[0] = 3;
        expected[1] = 34;
        expected[3] = (byte)value.length();
        System.arraycopy(value.getBytes("US-ASCII"), 0, expected, 4, value.length());
        assertArrayEquals(expected, response);
    }

    private static int word(byte[] response, int address) {
        int start = 2 + 2 * (address - 126);
        return (response[start] & 255) * 256 + (response[start + 1] & 255);
    }

    private static String text(byte[] response, int address) throws Exception {
        return new String(response, 4 + 2 * (address - 126), word(response, address), "US-ASCII");
    }

    @Test public void appBlockSeparatesCcsVehicleFromTwoAuthorizationsAndClearsAtStop() throws Exception {
        ReflectionQC45 station = new ReflectionQC45(TestCentral.class, Object.class);
        ModbusServer server = new ModbusServer(station,
            new ChargingLimitCoordinator(station, 5, 50, 5, 43), "127.0.0.1", 1502, "", 1);
        SessionAccess access = station.sessionAccess;
        TestCentral.ccs.transaction = new Transaction("localDC");
        TestCentral.ac.transaction = new Transaction("localAC");
        byte[] request = { 3, 0, 126, 0, 108 };
        try {
            access.remoteStart(2, "000Remote", 1000);
            access.accepted(access.begin(2), 2, 0x1234abcd, "1234", "000Remote", 2000, 2000,
                new FleetAutoCharge.Vehicle("flow1", "020011223344"), false);
            access.authorized("0004ABC", 2001);
            access.accepted(access.begin(3), 3, 5, "1234", "0004ABC", 2500, 2500, null, false);
            byte[] r = server.read(3, request);
            assertEquals(218, r.length);
            assertEquals(1, word(r, 186));
            assertEquals("020011223344", text(r, 187));
            assertEquals(SessionAccess.REMOTE, word(r, 194));
            assertEquals(0x1234, word(r, 195));
            assertEquals(0xabcd, word(r, 196));
            assertEquals("000Remote", text(r, 197));
            assertEquals(SessionAccess.RFID, word(r, 214));
            assertEquals("0004ABC", text(r, 217));
            assertEquals("localAC", text(r, 163));
            assertEquals("localDC", text(r, 146));
            access.ended(0x1234abcd);
            r = server.read(3, request);
            assertEquals(0, word(r, 187));
            assertEquals(0, word(r, 194));
            assertEquals("", text(r, 197));
            assertEquals("0004ABC", text(r, 217));
            TestCentral.ac.transaction = null;
            r = server.read(3, request);
            for (int i = 187; i <= 233; i++) assertEquals(0, word(r, i));
        } finally { TestCentral.ccs.transaction = null; TestCentral.ac.transaction = null; }
    }

    @Test public void efacecReplacesTheProvisionalNumberOnAutoChargeAndRfid() throws Exception {
        ReflectionQC45 station = new ReflectionQC45(TestCentral.class, Object.class);
        ModbusServer server = new ModbusServer(station,
            new ChargingLimitCoordinator(station, 5, 50, 5, 43), "127.0.0.1", 1502, "", 1);
        long start = 1767225600123L;
        SessionAccess access = station.sessionAccess;
        TestCentral.ccs.transaction = new Transaction("020011223344");
        TestCentral.ac.transaction = new Transaction("0004ABC");
        byte[] request = { 3, 0, 126, 0, 108 };
        try {
            access.accepted(access.begin(2), 2, 123456789, "1234", "020011223344", start+1000, start,
                new FleetAutoCharge.Vehicle("flow-A", "020011223344"), true);
            access.authorized("0004ABC", start+1500);
            access.accepted(access.begin(3), 3, 7654321, "1234", "0004ABC", start+2500, start+1500, null, false);
            TestCentral.ccs.transaction.confirm(123456789, start);
            TestCentral.ac.transaction.confirm(7654321, start+1500);
            byte[] r = server.read(3, request);
            assertEquals(SessionAccess.AUTOCHARGE, word(r, 194));
            assertEquals("020011223344", text(r, 187));
            assertEquals("020011223344", text(r, 197));
            assertEquals(SessionAccess.RFID, word(r, 214));
            assertEquals("0004ABC", text(r, 217));
            // An ID alone is insufficient, even with the same tag.
            TestCentral.ccs.transaction.confirm(123456789, start+1);
            r = server.read(3, request);
            for (int i = 187; i <= 213; i++) assertEquals(0, word(r, i));
            assertEquals(SessionAccess.RFID, word(r, 214));
            access.ended(7654321);
            assertEquals(0, word(server.read(3, request), 214));
        } finally { TestCentral.ccs.transaction = null; TestCentral.ac.transaction = null; }
    }

    @Test public void noCrossSessionOrUnverifiedIdentityEvenOnDelayedResponses() throws Exception {
        SessionAccess a = new SessionAccess();
        long stale = a.begin(2), next = a.begin(2);
        a.authorized("123", 10);
        a.accepted(next, 2, 100, "1234", "123", 70000, 70000, null, false);
        a.accepted(stale, 2, 99, "999", "old", 50, 50, null, false);
        a.ended(99);
        assertEquals(100, a.current(2).tx);
        assertEquals(SessionAccess.OCPP, a.current(2).method);
        assertEquals(null, a.matched(2, null));
        a.accepted(a.begin(2), 2, 101, "different", "new", 80000, 80000, null, false);
        assertEquals(null, a.matched(2, new Transaction("new")));
        a.accepted(a.begin(1), 1, 200, "1234", "020011223344", 81000, 81000,
            new FleetAutoCharge.Vehicle("flow", "020011223344"), false);
        assertEquals(SessionAccess.OCPP, a.current(1).method);
        assertEquals(null, a.current(1).evccId);
    }

    @Test
    public void type2IdentifierFollowsOnlyTheActiveAcTransactionEvenAtZeroPower() throws Exception {
        ReflectionQC45 station = new ReflectionQC45(TestCentral.class, Object.class);
        ChargingLimitCoordinator limits = new ChargingLimitCoordinator(station, 5, 50, 5, 43);
        ModbusServer server = new ModbusServer(station, limits, "127.0.0.1", 1502, "", 1);
        TestCentral.ccs.transaction = new Transaction("DC1234");
        TestCentral.ac.transaction = new Transaction("  0004ABC  ");
        try {
            assertIdentifier(server, 163, "0004ABC");
            assertIdentifier(server, 146, "DC1234");
            TestCentral.ac.transaction = null;
            assertIdentifier(server, 163, "");
            assertIdentifier(server, 146, "DC1234");
            TestCentral.ac.transaction = new Transaction(null);
            assertIdentifier(server, 163, "");
            TestCentral.ccs.transaction = null;
            TestCentral.ac.transaction = new Transaction("04FE782A");
            assertIdentifier(server, 163, "04FE782A");
            assertIdentifier(server, 146, "");
        } finally {
            TestCentral.ac.transaction = null;
            TestCentral.ccs.transaction = null;
        }
    }

    @Test
    public void exactAndCidrRulesMatchOnlyTheirNetwork() throws Exception {
        ModbusServer.ClientRule exact = ModbusServer.ClientRule.parse("10.0.0.179");
        assertTrue(exact.matches(InetAddress.getByName("10.0.0.179")));
        assertFalse(exact.matches(InetAddress.getByName("10.0.0.180")));

        ModbusServer.ClientRule network = ModbusServer.ClientRule.parse("10.0.0.0/24");
        assertTrue(network.matches(InetAddress.getByName("10.0.0.44")));
        assertFalse(network.matches(InetAddress.getByName("10.0.1.44")));
    }

    @Test(expected = IllegalArgumentException.class)
    public void hostnamesAreNotAcceptedAsAclRules() {
        ModbusServer.ClientRule.parse("evcc.local");
    }

    @Test(expected = IllegalArgumentException.class)
    public void wildcardAclIsRejected() {
        ModbusServer.ClientRule.parse("*");
    }

    @Test
    public void loadBalancingUiBlockIsVersionedContiguousAndOrdered() throws Exception {
        assertEquals(126, ModbusServer.UI_BALANCING_FIRST_REGISTER);
        assertEquals(20, ModbusServer.UI_BALANCING_REGISTER_COUNT);
        assertEquals(145, ModbusServer.UI_BALANCING_FIRST_REGISTER
            + ModbusServer.UI_BALANCING_REGISTER_COUNT - 1);
        assertEquals(1, ModbusServer.UI_BALANCING_VERSION);
        assertEquals(0, ModbusServer.UI_FLAG_DC_SESSION & ModbusServer.UI_FLAG_AC_SESSION);
        assertEquals(0, ModbusServer.UI_FLAG_BLOCKED & ModbusServer.UI_FLAG_DEMAND_TRANSFER);
        assertEquals(0, ModbusServer.UI_FLAG_CONFIGURATION & ModbusServer.UI_FLAG_STARTUP);
        assertEquals(0, ModbusServer.UI_FLAG_LIMIT_MISMATCH & ModbusServer.UI_FLAG_FAILBACK);
        assertEquals(0, ModbusServer.UI_FLAG_EVCC_DC & ModbusServer.UI_FLAG_EVCC_AC);
        assertEquals(0, ModbusServer.UI_FLAG_REMOTE_START & ModbusServer.UI_FLAG_EVCC_AC);

        ChargingLimitCoordinator limits = new ChargingLimitCoordinator(
            new ChargingLimitIo() {
                public int limitKw(int connector) { return 0; }
                public void setConnectorLimitKw(int connector, int kw) {}
                public void preArmConnectorLimitKw(int connector, int kw) {}
            }, 5, 50, 5, 43);
        limits.setCcsAvailable(true);
        limits.requestBudgets(50, 43);
        limits.setGridTargets(2, true, 17, 13, true);
        limits.setBlocked(ChargingLimitCoordinator.STARTUP, false);

        int[] block = ModbusServer.uiBalancingBlock(0x2aa, 2, 17,
            limits.snapshot(), 78, 754L, 70000L, 11, 302L, 80000L);
        assertEquals(20, block.length);
        assertEquals(1, block[0]);
        assertEquals(0x2aa, block[1]);
        assertEquals(2, block[2]);
        assertEquals(17, block[3]);
        assertEquals(50, block[4]);
        assertEquals(17, block[5]);
        assertEquals(50, block[6]);
        assertEquals(17, block[7]);
        assertEquals(78, block[8]);
        assertEquals(70000L, ((long)block[10] << 16) | block[11]);
        assertEquals(11, block[12]);
        assertEquals(43, block[13]);
        assertEquals(13, block[14]);
        assertEquals(43, block[15]);
        assertEquals(13, block[16]);
        assertEquals(80000L, ((long)block[18] << 16) | block[19]);
    }
}
