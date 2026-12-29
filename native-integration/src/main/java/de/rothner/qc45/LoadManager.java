package de.rothner.qc45;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Native DC load manager driven directly by KSEM phase-current headroom.
 *
 * Type2/AC is operator-fixed in the original QC45 and is therefore not
 * controlled here. Any AC load, company load, PV, SMA/BYD support or other
 * site effect is automatically reflected in the KSEM currents. The DC target
 * is calculated from the most heavily loaded phase only.
 */
public final class LoadManager extends Thread {
    private static final int HEALTHY_READS_TO_RESUME = 5;
    static final double DAYTIME_PHASE_TARGET_A = 25.0d;
    static final int DC_HARD_MAX_KW = 35;

    static final String OPERATING_TIME_ZONE = "Europe/Berlin";
    private static final int DAYTIME_OPEN_MINUTE = 6 * 60 + 30;
    private static final int DAYTIME_CLOSE_MINUTE = 18 * 60;

    private final ChargingSessionIo station;
    private final GridCurrentIo meter;
    private final ChargingLimitCoordinator limits;
    private final double configuredTargetA;
    private final double commandCeilingA;
    private final double hysteresisA;
    private final double daytimeTargetA;
    private final FullPowerPeriod fullPowerPeriod;
    private final int minDcKw;
    private final int maxDcKw;
    private final int intervalMs;
    private final int rampUpKwPerLoop;
    private final int ccsStartMaxKw;
    private final CcsStartupProbe ccsStartup = new CcsStartupProbe();

    private volatile boolean running = true;
    private boolean meterHealthy;
    private int healthyReads;
    private int previousDcConnector;
    private int previousActualDcKw = -1;
    private long lastErrorLog;
    private int lastLoggedTargetKw = -1;
    private double lastLoggedPhaseTargetA = -1.0d;
    private boolean lastLoggedFullPower;
    private long lastTargetLogMs;
    private String lastMode;

    public LoadManager(ReflectionQC45 station, KsemClient meter,
                       ChargingLimitCoordinator limits,
                       double targetA, double commandCeilingA, double hysteresisA,
                       int minDcKw, int maxDcKw, int minAcKw, int maxAcKw,
                       int rampUpKwPerLoop, int intervalMs,
                       long demandStableMs, int demandReserveKw) {
        this((ChargingSessionIo) station, meter, limits,
            targetA, commandCeilingA, hysteresisA,
            minDcKw, maxDcKw, minAcKw, maxAcKw,
            rampUpKwPerLoop, intervalMs, demandStableMs, demandReserveKw);
    }

    public LoadManager(ReflectionQC45 station, KsemClient meter,
                       ChargingLimitCoordinator limits,
                       double targetA, double commandCeilingA, double hysteresisA,
                       int minDcKw, int maxDcKw, int minAcKw, int maxAcKw,
                       int rampUpKwPerLoop, int intervalMs,
                       long demandStableMs, int demandReserveKw, double daytimeTargetA) {
        this((ChargingSessionIo) station, (GridCurrentIo) meter, limits,
            targetA, commandCeilingA, hysteresisA,
            minDcKw, maxDcKw, minAcKw, maxAcKw,
            rampUpKwPerLoop, intervalMs, demandStableMs, demandReserveKw, daytimeTargetA);
    }

    LoadManager(ChargingSessionIo station, GridCurrentIo meter,
                ChargingLimitCoordinator limits,
                double targetA, double commandCeilingA, double hysteresisA,
                int minDcKw, int maxDcKw, int minAcKw, int maxAcKw,
                int rampUpKwPerLoop, int intervalMs,
                long demandStableMs, int demandReserveKw) {
        this(station, meter, limits, targetA, commandCeilingA, hysteresisA,
            minDcKw, maxDcKw, minAcKw, maxAcKw, rampUpKwPerLoop, intervalMs,
            demandStableMs, demandReserveKw, Math.min(DAYTIME_PHASE_TARGET_A, commandCeilingA));
    }

    LoadManager(ChargingSessionIo station, GridCurrentIo meter,
                ChargingLimitCoordinator limits,
                double targetA, double commandCeilingA, double hysteresisA,
                int minDcKw, int maxDcKw, int minAcKw, int maxAcKw,
                int rampUpKwPerLoop, int intervalMs,
                long demandStableMs, int demandReserveKw, double daytimeTargetA) {
        this(station, meter, limits, targetA, commandCeilingA, hysteresisA,
            minDcKw, maxDcKw, minAcKw, maxAcKw, rampUpKwPerLoop, intervalMs,
            demandStableMs, demandReserveKw, daytimeTargetA, FullPowerPeriod.NONE,
            CcsStartupProbe.MAX_START_KW);
    }

    LoadManager(ChargingSessionIo station, GridCurrentIo meter,
                ChargingLimitCoordinator limits,
                double targetA, double commandCeilingA, double hysteresisA,
                int minDcKw, int maxDcKw, int minAcKw, int maxAcKw,
                int rampUpKwPerLoop, int intervalMs,
                long demandStableMs, int demandReserveKw, double daytimeTargetA,
                FullPowerPeriod fullPowerPeriod, int ccsStartMaxKw) {
        super("QC45-LoadManager");
        setDaemon(true);
        if (station == null || meter == null || limits == null || fullPowerPeriod == null) {
            throw new IllegalArgumentException("station, meter, limits and operating profile are required");
        }
        if (targetA <= 0.0d || commandCeilingA <= 0.0d
                || hysteresisA < 0.0d || minDcKw <= 0 || minAcKw <= 0
                || maxDcKw < minDcKw || maxAcKw < minAcKw
                || rampUpKwPerLoop <= 0 || intervalMs <= 0
                || ccsStartMaxKw < CcsStartupProbe.START_KW || ccsStartMaxKw > CcsStartupProbe.MAX_START_KW) {
            throw new IllegalArgumentException("invalid load-manager limits or timing");
        }
        this.station = station;
        this.meter = meter;
        this.limits = limits;
        this.configuredTargetA = targetA;
        // Validate the same effective target that will be used by every loop.
        Integration.conservativeLoadManagerTargetA(targetA, commandCeilingA, hysteresisA);
        this.commandCeilingA = commandCeilingA;
        this.hysteresisA = hysteresisA;
        if (!SlsThermalModel.finite(daytimeTargetA) || daytimeTargetA <= 0.0d
                || daytimeTargetA > commandCeilingA) {
            throw new IllegalArgumentException("daytime target must fit the configured ceiling");
        }
        this.daytimeTargetA = daytimeTargetA;
        this.fullPowerPeriod = fullPowerPeriod;
        this.minDcKw = minDcKw;
        this.maxDcKw = Math.min(DC_HARD_MAX_KW, maxDcKw);
        this.intervalMs = intervalMs;
        this.rampUpKwPerLoop = rampUpKwPerLoop;
        this.ccsStartMaxKw = (int)Math.min(ccsStartMaxKw,
            (long)CcsStartupProbe.START_KW + rampUpKwPerLoop);
    }

    public void shutdown() {
        running = false;
        interrupt();
    }

    public void run() {
        System.out.println("[QC45] LoadManager started direct-KSEM DC control daytime="
            + one(daytimeTargetA) + "A Mo-Fr 06:30-18:00 "
            + OPERATING_TIME_ZONE + " offHours=" + one(Math.min(configuredTargetA, commandCeilingA))
            + "A fullPowerPeriod=" + fullPowerPeriod
            + " hardMax=" + maxDcKw + "kW interval=" + intervalMs
            + "ms prearm=" + minDcKw + "kW ccsStartMax=" + ccsStartMaxKw + "kW DC rampUp="
            + rampUpKwPerLoop + "kW/loop configuredTarget="
            + one(configuredTargetA) + "A hysteresis=" + one(hysteresisA)
            + "A; two-sample DC catch-up and pending-power reserve enabled");
        safeBlockMeter();

        while (running) {
            runCycle(System.currentTimeMillis());
            sleepLoop();
        }

        try {
            limits.setGridTargetsAndPrearm(0, false, 0, 0, minDcKw, 0, false);
        } catch (Throwable e) {
            System.err.println("[QC45] LoadManager stop Notladen failed: " + e);
        }
        System.out.println("[QC45] LoadManager stopped at DC Notladen=" + minDcKw + "kW");
    }

    void runCycle(long now) {
        long cycleStart = System.nanoTime();
        boolean fullPower = fullPowerPeriod.contains(now);
        double activePhaseTargetA = phaseTargetA(
            now, configuredTargetA, commandCeilingA, hysteresisA, daytimeTargetA, fullPower);
        try {
            KsemClient.Currents currents = meter.readCurrents();
            if (!validCurrent(currents.l1) || !validCurrent(currents.l2) || !validCurrent(currents.l3))
                throw new IllegalArgumentException("invalid KSEM phase current");
            markMeterReadHealthy();
            Active active = detectActive();

            // Close writes made by legacy EVCSD code before calculating a
            // new KSEM-derived target.
            limits.reconcile();

            ChargingLimitCoordinator.DcPermitState permit = limits.dcPermitState();
            int requestedDcMax = Math.min(maxDcKw, limits.requestedDcKw());
            boolean dcEligible = active.dcConnector > 0
                && permit != ChargingLimitCoordinator.DcPermitState.NONE
                && (active.dcConnector != 2 || limits.isCcsAvailable())
                && requestedDcMax >= minDcKw;

            boolean externalBlock = limits.hasBlockerOtherThan(
                ChargingLimitCoordinator.STARTUP,
                ChargingLimitCoordinator.LOAD_METER);
            if (!meterHealthy || externalBlock) {
                previousActualDcKw = -1;
                ccsStartup.interrupt();
                limits.setGridTargetsAndPrearm(active.dcConnector, active.ac,
                    active.dcConnector > 0 ? minDcKw : 0, 0,
                    active.dcConnector == 0 ? minDcKw : 0, 0, false);
                if (meterHealthy) releasePreparedMeterBlocks();
                previousDcConnector = active.dcConnector;
                return;
            }

            double criticalA = currents.max();
            if (active.dcConnector != 2) ccsStartup.interrupt();
            if (active.dcConnector == 0) {
                previousActualDcKw = -1;
                // Do not pre-arm the unused CHAdeMO/CCS outputs with the full
                // KSEM headroom. Only an identified active session can
                // qualify for the bounded CCS start step.
                int idleDcKw = permit == ChargingLimitCoordinator.DcPermitState.FRESH
                    && requestedDcMax >= minDcKw ? minDcKw : 0;
                int physicalIdleDcKw = idleDcKw > 0 ? idleDcKw : minDcKw;
                limits.setGridTargetsAndPrearm(0, active.ac,
                    0, 0, idleDcKw, 0, false);
                releasePreparedMeterBlocks();
                logTarget(currents, activePhaseTargetA,
                    physicalIdleDcKw, physicalIdleDcKw, 0, 0, "prearm", fullPower);
                previousDcConnector = 0;
                return;
            }

            String ccsId = active.dcConnector == 2 ? ccsIdentity() : null;
            boolean changed = ccsStartup.observeTransaction(ccsId, now)
                || active.dcConnector != previousDcConnector;
            int commandedDcKw = changed ? 0 : limits.effectiveDcKw();
            if (changed) previousActualDcKw = -1;
            // Read output before computing a new limit. The lower of two
            // consecutive samples gives KSEM time to include a newly drawn kW.
            int actualDcKw = dcEligible ? station.powerKw(active.dcConnector) : 0;
            int confirmedActualDcKw = previousActualDcKw < 0
                ? 0 : Math.min(previousActualDcKw, actualDcKw);
            int targetDcKw = dcEligible
                ? KsemDcAllocator.targetKw(commandedDcKw, confirmedActualDcKw,
                    criticalA, activePhaseTargetA, hysteresisA,
                    minDcKw, requestedDcMax, rampUpKwPerLoop)
                : 0;
            // Recheck the permit after native I/O, under the same lock as
            // publication. A concurrent evcc withdrawal always takes priority.
            synchronized (limits) {
                if (active.dcConnector == 2) {
                    boolean fresh = limits.dcPermitState() == ChargingLimitCoordinator.DcPermitState.FRESH;
                    ChargingLimitCoordinator.Snapshot state = limits.snapshot();
                    int availableKw = Math.min(requestedDcMax, state.requestedDcKw);
                    CcsStartupProbe.Reading reading = CcsRawTracerV2.startupReading();
                    long elapsedMs = (System.nanoTime() - cycleStart) / 1000000L;
                    boolean eligible = !active.bothDc && ccsId != null && dcEligible
                        && permit == ChargingLimitCoordinator.DcPermitState.FRESH && fresh
                        && minDcKw == CcsStartupProbe.START_KW
                        && availableKw >= CcsStartupProbe.STEP_KW && limits.isCcsAvailable()
                        && !state.blocked && !state.stageLimited && elapsedMs <= 1000L;
                    targetDcKw = ccsStartup.adjust(now + elapsedMs, eligible, reading,
                        commandedDcKw, actualDcKw, targetDcKw, activePhaseTargetA - criticalA,
                        Math.min(ccsStartMaxKw, availableKw), confirmedActualDcKw);
                    targetDcKw = Math.min(targetDcKw, availableKw);
                }
                limits.setGridTargetsAndPrearm(active.dcConnector, active.ac,
                    targetDcKw, 0, 0, 0, false);
            }
            releasePreparedMeterBlocks();
            previousDcConnector = active.dcConnector;

            previousActualDcKw = dcEligible ? actualDcKw : -1;
            logTarget(currents, activePhaseTargetA,
                commandedDcKw, targetDcKw > 0 ? targetDcKw : minDcKw,
                actualDcKw, confirmedActualDcKw, "active", fullPower);
        } catch (Throwable e) {
            markMeterOrControlFailure(now, e);
        }
    }

    private static boolean validCurrent(double amps) {
        return amps >= 0.0d && SlsThermalModel.finite(amps);
    }

    private void markMeterReadHealthy() {
        if (healthyReads < HEALTHY_READS_TO_RESUME) healthyReads++;
        if (!meterHealthy && healthyReads >= HEALTHY_READS_TO_RESUME) {
            meterHealthy = true;
            System.out.println("[QC45] LoadManager KSEM qualified: direct power calculation enabled");
        }
    }

    private void releasePreparedMeterBlocks() throws Exception {
        boolean releasing = limits.isBlockedBy(ChargingLimitCoordinator.LOAD_METER)
            || limits.isBlockedBy(ChargingLimitCoordinator.STARTUP);
        if (!releasing) return;
        limits.setBlocked(ChargingLimitCoordinator.LOAD_METER, false);
        limits.setBlocked(ChargingLimitCoordinator.STARTUP, false);
        System.out.println("[QC45] LoadManager fresh KSEM target prepared: charging release enabled");
    }

    private void markMeterOrControlFailure(long now, Throwable error) {
        meterHealthy = false;
        healthyReads = 0;
        previousActualDcKw = -1;
        ccsStartup.interrupt();
        safeBlockMeter();
        if (now - lastErrorLog >= 5000L) {
            System.err.println("[QC45] LoadManager failure -> DC physical Notladen="
                + minDcKw + "kW: " + error);
            lastErrorLog = now;
        }
    }

    private void safeBlockMeter() {
        try { limits.setBlocked(ChargingLimitCoordinator.LOAD_METER, true); }
        catch (Throwable e) {
            System.err.println("[QC45] LoadManager Notladen enforcement failed: " + e);
        }
    }

    private String ccsIdentity() {
        if (!(station instanceof ChargingSessionIdentityIo)) return null;
        try { return ((ChargingSessionIdentityIo)station).sessionIdentity(2); }
        catch (Exception unavailable) { return null; }
    }

    private Active detectActive() throws Exception {
        boolean c1 = station.sessionActive(1);
        boolean c2 = station.sessionActive(2);
        boolean ac = station.sessionActive(3);
        int dc = 0;
        if (c1 && c2) dc = station.powerKw(1) >= station.powerKw(2) ? 1 : 2;
        else if (c1) dc = 1;
        else if (c2) dc = 2;
        return new Active(dc, ac, c1 && c2);
    }

    private void logTarget(KsemClient.Currents currents, double phaseTargetA,
                           int releasedDcKw, int targetDcKw,
                           int actualDcKw, int confirmedDcKw, String mode, boolean fullPower) {
        long now = System.currentTimeMillis();
        if (mode.equals(lastMode) && targetDcKw == lastLoggedTargetKw
                && Math.abs(phaseTargetA - lastLoggedPhaseTargetA) < 0.000001d
                && fullPower == lastLoggedFullPower
                && now >= lastTargetLogMs
                && now - lastTargetLogMs < ("prearm".equals(mode) ? 60000L : 10000L)) return;
        System.out.println("[QC45] LoadManager KSEM-direct mode=" + mode
            + " L1=" + one(currents.l1) + "A L2=" + one(currents.l2)
            + "A L3=" + one(currents.l3) + "A max=" + one(currents.max())
            + "A phaseTarget=" + one(phaseTargetA)
            + "A releasedDC=" + releasedDcKw + "kW targetDC=" + targetDcKw
            + "kW actualDC=" + actualDcKw + "kW confirmedDC=" + confirmedDcKw
            + "kW pendingDC=" + Math.max(0, targetDcKw - confirmedDcKw)
            + "kW hardMax=" + maxDcKw + "kW" + (fullPower ? " fullPowerPeriod=active" : ""));
        lastLoggedTargetKw = targetDcKw;
        lastLoggedPhaseTargetA = phaseTargetA;
        lastLoggedFullPower = fullPower;
        lastTargetLogMs = now;
        lastMode = mode;
    }

    private void sleepLoop() {
        try { Thread.sleep(intervalMs); }
        catch (InterruptedException e) { if (!running) return; }
    }

    private static String one(double value) {
        return String.format(java.util.Locale.US, "%.1f", Double.valueOf(value));
    }

    static double phaseTargetA(long epochMillis, double configuredTargetA,
                               double commandCeilingA, double hysteresisA) {
        return phaseTargetA(epochMillis, configuredTargetA, commandCeilingA, hysteresisA,
            Math.min(DAYTIME_PHASE_TARGET_A, commandCeilingA));
    }

    static double phaseTargetA(long epochMillis, double configuredTargetA,
                               double commandCeilingA, double hysteresisA, double daytimeTargetA) {
        return phaseTargetA(epochMillis, configuredTargetA, commandCeilingA, hysteresisA, daytimeTargetA, false);
    }

    static double phaseTargetA(long epochMillis, double configuredTargetA, double commandCeilingA,
                               double hysteresisA, double daytimeTargetA, boolean fullPower) {
        double scheduledTarget = !fullPower && isDaytimeBuffer(epochMillis)
            ? daytimeTargetA : commandCeilingA;
        return Math.min(scheduledTarget, Integration.conservativeLoadManagerTargetA(
            configuredTargetA, commandCeilingA, hysteresisA));
    }

    static boolean isDaytimeBuffer(long epochMillis) {
        Calendar local = Calendar.getInstance(TimeZone.getTimeZone(OPERATING_TIME_ZONE));
        local.setTimeInMillis(epochMillis);
        int day = local.get(Calendar.DAY_OF_WEEK);
        int minuteOfDay = local.get(Calendar.HOUR_OF_DAY) * 60 + local.get(Calendar.MINUTE);
        boolean weekday = day >= Calendar.MONDAY && day <= Calendar.FRIDAY;
        return weekday
            && minuteOfDay >= DAYTIME_OPEN_MINUTE
            && minuteOfDay < DAYTIME_CLOSE_MINUTE;
    }

    // Compatibility aliases for older diagnostics/tests.
    static double operatingTargetA(long epochMillis, double configuredTargetA,
                                   double commandCeilingA, double hysteresisA) {
        return phaseTargetA(epochMillis, configuredTargetA, commandCeilingA, hysteresisA);
    }

    static boolean isBusinessHours(long epochMillis) {
        return isDaytimeBuffer(epochMillis);
    }

    private static final class Active {
        final int dcConnector;
        final boolean ac;
        final boolean bothDc;

        Active(int dcConnector, boolean ac, boolean bothDc) {
            this.dcConnector = dcConnector;
            this.ac = ac;
            this.bothDc = bothDc;
        }
    }
}
