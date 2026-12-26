package de.rothner.qc45;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

/** No real processes, production paths or network connections in these tests. */
public class RestartGuardTest implements RestartGuard.Clock, RestartGuard.Probe, RestartGuard.Command {
    long time;
    boolean idle = true, unknown, delay, change, race;
    String events = "";
    RestartGuard guard = new RestartGuard(this, this, this);
    public long millis() { return time; }
    public boolean idle() throws Exception {
        if (unknown) throw new IOException("missing status");
        return idle;
    }
    public void prepare(RestartGuard.Target target) {
        if (delay) time += 5001;
        if (change) idle = false;
        if (race) assertFalse(guard.beginStart());
    }
    public void execute(RestartGuard.Target target) { events += target.name(); }
    public void close() {}
    String settle() {
        for (int i = 0; i <= 10; i++) { time += 1000; guard.sample(); }
        return guard.ready();
    }
    boolean request(String epoch) throws Exception {
        return guard.request(RestartGuard.Target.STATION, epoch, null);
    }

    @Test public void stableFreshIdleAndOneShotRequired() throws Exception {
        guard.sample();
        assertNull(guard.ready());
        String first = settle();
        assertNotNull(first);
        time += 2001;
        assertFalse(request(first));
        String next = settle();
        assertFalse(request(first));
        assertTrue(request(next));
        assertFalse(request(next));
        assertFalse(guard.beginStart());
        assertEquals("STATION", events);
    }

    @Test public void idleCannotBeInferredFromAnErrorOrAnOldSample() throws Exception {
        String e = settle();
        unknown = true;
        assertFalse(request(e));
        assertNull(settle());
        unknown = false;
        assertFalse(request(e));
        e = settle();
        idle = false;
        assertFalse(request(e));
        assertEquals("", events);
    }

    @Test public void startInFlightOrRacingPreparationVetoesBothTargets() throws Exception {
        for (RestartGuard.Target target : RestartGuard.Target.values()) {
            String e = settle();
            assertTrue(guard.beginStart());
            assertFalse(guard.request(target, e, null));
            assertNull(settle());
            guard.endActivity();
            race = true;
            assertFalse(guard.request(target, settle(), null));
            race = false;
            delay = true;
            assertFalse(guard.request(target, settle(), null));
            delay = false;
            change = true;
            assertFalse(guard.request(target, settle(), null));
            change = false;
            idle = true;
        }
        assertEquals("", events);
    }

    @Test public void finalCheckAfterAckAndFailedAckCancelExecution() throws Exception {
        assertFalse(guard.request(RestartGuard.Target.STATION, settle(), new RestartGuard.Accepted() {
            public void send() { idle = false; }
        }));
        idle = true;
        try {
            guard.request(RestartGuard.Target.STATION, settle(), new RestartGuard.Accepted() {
                public void send() throws IOException { throw new IOException("lost"); }
            });
            fail();
        } catch (IOException expected) {}
        String e = settle();
        guard.shutdown();
        assertFalse(request(e));
        assertEquals("", events);
    }

    public enum State { IDLE, CHARGING, SUSPENDED }
    public static class Status { public State functional = State.IDLE; }
    public static class Module {
        int id, power;
        Object transaction;
        Status status = new Status();
        boolean waiting;
        String user = "";
        Module(int id) { this.id = id; }
        public int getSatelliteId() { return id; }
        public Object getActiveTransaction() { return transaction; }
        public int getCurrentPower() { return power; }
        public boolean isWaitingForCharge() { return waiting; }
        public String getSessionUser() { return user; }
        public Status retrieveNormalStatus() { return status; }
    }
    public static class Central {
        static Central instance;
        Object[] modules = {new Module(1), new Module(2), new Module(3)};
        Status status = new Status();
        boolean remote;
        public static Central getCurrentModule() { return instance; }
        public Object[] getSatellites() { return modules; }
        public boolean isRemoteStarted() { return remote; }
        public Status getStatus() { return status; }
    }
    ReflectionQC45 station = new ReflectionQC45(Central.class, Central.class);

    @Test public void everyConnectorIncludingPausedAtZeroWattsBlocksRestart() throws Exception {
        Central c = Central.instance = new Central();
        assertTrue(station.idleForRestart());
        for (Object module : c.modules) {
            Module m = (Module) module;
            m.transaction = new Object();
            assertFalse(station.idleForRestart());
            m.transaction = null;
            m.power = 1;
            assertFalse(station.idleForRestart());
            m.power = -1;
            assertFalse(station.idleForRestart());
            m.power = 0;
            m.status.functional = State.SUSPENDED;
            assertFalse(station.idleForRestart());
            m.status.functional = State.IDLE;
            m.waiting = true;
            assertFalse(station.idleForRestart());
            m.waiting = false;
            m.user = "starting";
            assertFalse(station.idleForRestart());
            m.user = "";
        }
        assertTrue(station.idleForRestart());
        c.remote = true;
        assertFalse(station.idleForRestart());
        c.remote = false;
        c.status.functional = null;
        assertFalse(station.idleForRestart());
        c.status.functional = State.IDLE;
        c.modules[1] = c.modules[0];
        assertFalse(station.idleForRestart());
        c.modules[1] = null;
        assertFalse(station.idleForRestart());
        c.modules = new Module[0];
        assertFalse(station.idleForRestart());
    }

    @Test public void soapAuthorizationAndBillingAreGuardedUntilCompletion() throws Exception {
        final String[] forwarded = {""};
        Ocpp15BridgeServer.Upstream upstream = new Ocpp15BridgeServer.Upstream() {
            public String call(String action, String payload, int timeoutMs) {
                forwarded[0] += action;
                assertNull(settle());
                return "{\"idTagInfo\":{\"status\":\"Accepted\"}}";
            }
            public void rememberTransaction(int id, int connector) {}
            public void forgetTransaction(int id) {}
        };
        Ocpp15BridgeServer soap = new Ocpp15BridgeServer("127.0.0.1", 9000, "/test", 60, 1000,
            upstream, station, new ChargingLimitCoordinator(station, 1, 45, 1, 22));
        soap.restartGuard = guard;
        settle();
        soap.dispatch("authorize", "<req><idTag>TEST</idTag></req>");
        assertFalse(soap.idleForRestart());
        soap.dispatch("stopTransaction", "<req><transactionId>1</transactionId></req>");
        assertEquals("AuthorizeStopTransaction", forwarded[0]);
        assertNull(guard.ready());
        assertTrue(request(settle()));
        assertTrue(soap.dispatch("authorize", "<req/>").contains("Invalid"));
        assertTrue(soap.dispatch("startTransaction", "<req/>").contains("Invalid"));
        assertEquals("AuthorizeStopTransaction", forwarded[0]);
        soap.dispatch("stopTransaction", "<req><transactionId>2</transactionId></req>");
        assertEquals("AuthorizeStopTransactionStopTransaction", forwarded[0]);
    }

    @Test public void strictOcppResetAndResponseOrdering() throws Exception {
        Path dir = Files.createTempDirectory("ocpp-reset-test");
        String path = dir.resolve("transactions").toString();
        OcppBridgeClient client = new OcppBridgeClient(station, "wss://test.invalid", "", "", "", false, path);
        client.restartGuard = guard;
        String soft = "[2,\"one\",\"Reset\",{\"type\":\"Soft\"}]";
        String hard = "[2,\"two\",\"Reset\",{\"type\":\"Hard\"}]";
        RestartGuard.Accepted ack = new RestartGuard.Accepted() {
            public void send() { events += "ack"; }
        };
        settle();
        assertFalse(client.reset(soft.replace("Soft", "soft"), ack));
        assertFalse(client.reset(soft.replace("}", ",\"type\":\"Hard\"}"), ack));
        assertFalse(client.reset(soft + "[]", ack));
        OcppBridgeClient unsafe = new OcppBridgeClient(station, "wss://test.invalid", "", "", "", true, path);
        unsafe.restartGuard = guard;
        assertFalse(unsafe.reset(hard, ack));
        assertTrue(client.reset(soft, ack));
        assertEquals("ackSTATION", events);
        time += 61000;
        settle();
        assertFalse(client.reset(soft, ack));
        assertTrue(client.reset(hard, ack));
        assertEquals("ackSTATIONackSTATION", events);
        time += 61000;
        settle();
        idle = false;
        assertFalse(client.reset(hard.replace("two", "three"), ack));
        assertEquals("ackSTATIONackSTATION", events);
        client.rememberTransaction(11, 3);
        assertFalse(client.idleForRestart());
        client.forgetTransaction(11);
        assertTrue(client.idleForRestart());
        Files.deleteIfExists(Paths.get(path));
        Files.delete(dir);
    }

    @Test public void mailboxOnlyAcceptsCurrentGrantForSelectedController() throws Exception {
        Path dir = Files.createTempDirectory("restart-test");
        RestartService service = new RestartService(guard, dir);
        String grant = settle();
        String id = "0123456789abcdef0123456789abcdef";
        Path request = dir.resolve("request");
        for (String line : Arrays.asList("reboot", "STATION " + id + " " + id, "CCS " + grant + " " + id)) {
            Files.write(request, line.getBytes(StandardCharsets.US_ASCII));
            service.poll();
            assertFalse(Files.exists(request));
        }
        assertEquals("CCS", events);
        assertEquals(id + " SENT", Files.readAllLines(dir.resolve("result"), StandardCharsets.US_ASCII).get(0));
        time += 61000;
        settle();
        Files.write(request, ("STATION " + grant + " " + id).getBytes(StandardCharsets.US_ASCII));
        service.poll();
        assertEquals("CCS", events);
        Files.deleteIfExists(dir.resolve("ready"));
        Files.deleteIfExists(dir.resolve("result"));
        Files.delete(dir);
    }
}
