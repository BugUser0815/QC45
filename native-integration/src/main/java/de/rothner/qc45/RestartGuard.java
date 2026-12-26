package de.rothner.qc45;

import java.io.IOException;
import java.util.UUID;

/**
 * One admission gate for every restart source and every charge start path.
 * Never hold this monitor while calling the firmware, OCPP or SSH. A start
 * invalidates the sampled idle period, even when it races a reservation.
 */
final class RestartGuard {
    enum Target { STATION, CCS }
    interface Probe { boolean idle() throws Exception; }
    interface Clock { long millis(); }
    interface Command {
        void prepare(Target target) throws Exception;
        void execute(Target target) throws Exception;
        void close();
    }
    interface Accepted { void send() throws IOException; }

    private final Clock clock;
    private final Probe probe;
    private final Command command;
    private int inFlight;
    private long generation, lastSample, idleSince, holdUntil;
    private boolean sampled, reserved, stopped;
    private String epoch;

    RestartGuard(Probe probe, Clock clock, Command command) {
        this.probe = probe;
        this.clock = clock;
        this.command = command;
        holdUntil = clock.millis();
    }

    private void invalidate() {
        generation++;
        epoch = null;
        sampled = false;
    }

    synchronized boolean beginStart() {
        invalidate();
        if (stopped || reserved || clock.millis() < holdUntil) return false;
        inFlight++;
        return true;
    }

    // Never refuse a StopTransaction. Protect the final billing exchange
    // even after the bridge has already removed its transaction mapping.
    synchronized void beginStop() {
        invalidate();
        inFlight++;
    }

    synchronized void endActivity() {
        inFlight--;
        invalidate();
    }

    synchronized void shutdown() {
        stopped = true;
        invalidate();
    }

    private boolean idle() {
        try { return probe.idle(); }
        catch (Exception unknown) { return false; }
    }

    void sample() {
        long version, before;
        synchronized (this) {
            before = clock.millis();
            if (reserved || inFlight != 0 || stopped || before < holdUntil) return;
            version = generation;
        }
        boolean ok = idle();
        synchronized (this) {
            if (version != generation || reserved) return;
            long now = clock.millis();
            if (!ok || now - before > 1000) { invalidate(); return; }
            if (!sampled || now - lastSample > 2000) {
                invalidate();
                idleSince = now;
            }
            sampled = true;
            lastSample = now;
            if (epoch == null && now - idleSince >= 10000)
                epoch = UUID.randomUUID().toString().replace("-", "");
        }
    }

    synchronized String ready() {
        return !reserved && sampled && clock.millis() - lastSample <= 2000 ? epoch : null;
    }

    private boolean check(long version, long since) {
        if (!idle()) return false;
        synchronized (this) {
            return version == generation && !stopped && clock.millis() - since < 5000;
        }
    }

    boolean request(Target target, String expected, Accepted reply) throws IOException {
        final long version, since;
        synchronized (this) {
            if (target == null || expected == null || !expected.equals(ready())) return false;
            reserved = true;
            invalidate();
            version = generation;
            since = clock.millis();
        }
        boolean dispatched = false;
        try {
            if (!check(version, since)) return false;
            try { command.prepare(target); }
            catch (Exception failure) {
                System.err.println("[QC45] restart preparation failed for " + target);
                return false;
            }
            if (!check(version, since)) return false;
            if (reply != null) reply.send();
            // The acknowledgement can block. Never rely on the pre-ACK check.
            if (!check(version, since)) return false;
            dispatched = true;
            command.execute(target);
            return true;
        } catch (IOException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IOException("Restart command failed for " + target, failure);
        } finally {
            try { command.close(); }
            finally {
                synchronized (this) {
                    if (dispatched) holdUntil = clock.millis() + 60000L;
                    reserved = false;
                    invalidate();
                }
            }
        }
    }
}
