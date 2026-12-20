package de.rothner.qc45;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class OcppSessionLimitTest {
    private static final long START = 1767225600000L;
    private static final String TIMESTAMP = "2026-01-01T01:00:00+01:00";
    private static final long END = START + 14400000L;
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final Station station = new Station();

    private OcppSessionLimit limit() {
        return new OcppSessionLimit(station, new File(temp.getRoot(), "session.limits"));
    }

    @Test public void onlyExplicitOptInEnablesStationLimit() throws Exception {
        File map = new File(temp.getRoot(), "transactions.properties");
        assertNull(OcppSessionLimit.configured(station, map));
        File config = temp.newFile("qc45-session-limit.properties");
        try (java.io.FileWriter writer = new java.io.FileWriter(config)) {
            writer.write("ocpp.stopAfter4h=false\n");
        }
        assertNull(OcppSessionLimit.configured(station, map));
        try (java.io.FileWriter writer = new java.io.FileWriter(config)) {
            writer.write("ocpp.stopAfter4h=true\n");
        }
        OcppSessionLimit enabled = OcppSessionLimit.configured(station, map);
        assertNotNull(enabled);
        enabled.started(2, 77, TIMESTAMP, START, "local-2");
        assertTrue(new File(map.getPath() + ".limits").isFile());
        assertFalse(map.exists());
    }

    @Test public void allConnectorsUseStationStartAndIncludeIdleTime() {
        OcppSessionLimit limit = limit();
        for (int c = 1; c <= 3; c++) {
            limit.started(c, c + 10, TIMESTAMP, START + 5000L, "local-" + c);
        }
        limit.check(END - 1L);
        assertTrue(station.stops.isEmpty());
        limit.check(END);
        limit.check(END + 1000L);
        assertEquals(3, station.stops.size());
        for (int c = 1; c <= 3; c++) {
            assertEquals(c + ":" + (c + 10) + ":local-" + c, station.stops.get(c - 1));
        }
    }

    @Test public void resumeAfterRestartAndCancelRealStop() {
        OcppSessionLimit first = limit();
        first.started(1, 41, TIMESTAMP, START, "initial");
        first.started(2, 42, TIMESTAMP, START, null);
        first.shutdown();
        OcppSessionLimit second = limit();
        second.ended(42);
        second.check(END + 1000L);
        assertEquals(1, station.stops.size());
        assertEquals("1:41:initial", station.stops.get(0));
        second.ended(41);
        second.shutdown();
        limit().check(END + 60000L);
        assertEquals(1, station.stops.size());
    }

    @Test public void supersededAndDuplicateEventsDoNotShiftDeadlines() {
        OcppSessionLimit limit = limit();
        limit.started(3, 10, TIMESTAMP, START, "one");
        limit.started(3, 11, "", START + 120000L, "two");
        limit.started(3, 10, TIMESTAMP, START, "one");
        limit.ended(10);
        limit.started(3, 11, "", START + 180000L, "two");
        limit.check(END);
        assertTrue(station.stops.isEmpty());
        limit.check(END + 120000L);
        assertEquals("3:11:two", station.stops.get(0));
    }

    @Test public void invalidStartsAndShutdownNeverRequestStops() {
        OcppSessionLimit limit = limit();
        limit.started(0, 3, TIMESTAMP, START, "a");
        limit.started(4, 3, TIMESTAMP, START, "a");
        limit.started(2, -1, TIMESTAMP, START, "a");
        limit.check(END);
        limit.started(2, 45, TIMESTAMP, START, "b");
        limit.shutdown();
        limit.check(END);
        assertTrue(station.stops.isEmpty());
    }

    @Test public void boundedRetriesDoNotBlockOtherConnectors() {
        OcppSessionLimit limit = limit();
        station.failFirst = true;
        limit.started(1, 33, TIMESTAMP, START, "x");
        limit.started(2, 34, TIMESTAMP, START, "y");
        limit.check(END);
        limit.ended(34);
        limit.check(END + 29999L);
        assertEquals(2, station.stops.size());
        for (int i = 1; i <= 5; i++) limit.check(END + 30000L * i);
        assertEquals(4, station.stops.size());
    }

    @Test public void timestampFallbackUsesOriginalReceiptTime() {
        assertEquals(START, OcppSessionLimit.startTime("no timestamp", START));
        assertEquals(START, OcppSessionLimit.startTime("2026-01-01T00:01:00Z", START));
        assertEquals(START, OcppSessionLimit.startTime("2026-01-01T00:00:00", START));
        assertEquals(START + 123L, OcppSessionLimit.startTime(
            "2026-01-01T00:00:00.123Z", START + 10000L));
    }

    @Test public void liveIdentityRequiredBeforeNativeAbort() throws Exception {
        Tx live = new Tx("live", 45);
        assertEquals("live", ReflectionQC45.timedStopTarget(live, 45, "live"));
        assertEquals("live", ReflectionQC45.timedStopTarget(live, 45, null));
        assertNull(ReflectionQC45.timedStopTarget(live, 45, "earlier"));
        assertNull(ReflectionQC45.timedStopTarget(live, 44, "live"));
        assertNull(ReflectionQC45.timedStopTarget(live, 44, null));
        assertNull(ReflectionQC45.timedStopTarget(new Tx("44", 45), 44, null));
        assertNull(ReflectionQC45.timedStopTarget(new Tx("0", 45), 45, null));
        assertNull(ReflectionQC45.timedStopTarget(null, 45, "live"));
        assertNull(ReflectionQC45.timedStopTarget(live, -1, "live"));
    }

    @Test public void localIdentityIsSufficientWhenFirmwareHasNoBackendGetter() throws Exception {
        Object tx = new Object() {
            public String getUniqueId() { return "known"; }
        };
        assertEquals("known", ReflectionQC45.timedStopTarget(tx, 5, "known"));
        assertNull(ReflectionQC45.timedStopTarget(tx, 5, "old"));
        assertNull(ReflectionQC45.timedStopTarget(tx, 5, null));
    }

    public static final class Tx {
        private final String local;
        private final int tx;
        Tx(String local, int tx) { this.local = local; this.tx = tx; }
        public String getUniqueId() { return local; }
        public int getCentralSystemTransactionId() { return tx; }
    }

    private static final class Station implements OcppSessionLimit.Station {
        boolean failFirst;
        final List<String> stops = new ArrayList<String>();
        public String sessionIdentity(int c) { return "local-" + c; }
        public void stopExpiredSession(int c, int tx, String id) throws Exception {
            stops.add(c + ":" + tx + ":" + id);
            if (c == 1 && failFirst) throw new IOException("native stop rejected");
        }
    }
}
