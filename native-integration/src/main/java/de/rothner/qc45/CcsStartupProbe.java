package de.rothner.qc45;

/** One bounded start allowance per known CCS transaction. Owned by LoadManager. */
final class CcsStartupProbe {
    static final int START_KW = ChargingLimitCoordinator.NOTLADEN_KW;
    static final int STEP_KW = START_KW + 1;
    static final int MAX_START_KW = 10;
    private static final long ZERO_WINDOW_MS = 15000L;
    private static final long ZERO_RESPONSE_MS = 15000L;
    private static final long START_WINDOW_MS = 60000L;
    private static final long STABLE_MS = 5000L;
    private static final long RESPONSE_MS = 5000L;
    private static final long MAX_AGE_MS = 1500L;
    // Consecutive polls can straddle two different points of a ~1 s RX cycle.
    // Keep the frame age bound independent of this sampling jitter.
    private static final long MAX_SAMPLE_SPACING_MS = 2200L;

    /** Independent of the integer kW used to reserve KSEM headroom. */
    static final class Reading {
        final long at;
        final int amps;
        final int watts;
        final int seconds;
        final long lowSince;
        final long lastDrawAt;

        Reading(long at, int amps, int volts, int seconds, Reading previous) {
            this.at = at;
            this.amps = amps;
            this.watts = volts * amps;
            this.seconds = seconds;
            lastDrawAt = amps > 0 ? at
                : (previous == null || at < previous.at ? 0L : previous.lastDrawAt);
            // Track every valid frame, including brief current drops between
            // KSEM polls. A stale, interrupted or changing load starts over.
            if (watts < 2500 || watts >= 4000) lowSince = 0L;
            else if (previous != null && previous.amps == amps && previous.lowSince != 0L
                    && at >= previous.at && at - previous.at <= MAX_AGE_MS) {
                lowSince = previous.lowSince;
            } else lowSince = at;
        }
    }

    private String transaction;
    private long opened;
    private boolean used;
    private boolean powerSeen;
    private boolean zeroStart;
    private int trialKw;
    private int goalKw;
    private long lowSince;
    private long lastReading;
    private long trialSince;
    private long lastStepAt;
    private boolean firstResponse;

    boolean observeTransaction(String id, long now) {
        if (id == null || id.equals(transaction)) return false;
        interrupt();
        transaction = id;
        opened = now;
        used = false;
        powerSeen = false;
        return true;
    }

    // A communication gap or a cap cancels a trial. Neither can rearm it.
    void interrupt() {
        lowSince = lastReading = trialSince = lastStepAt = 0L;
        firstResponse = false;
    }

    int adjust(long now, boolean eligible, Reading reading, int commandKw, int actualKw,
               int normalKw, double headroomA, int startLimitKw, int confirmedKw,
               int rampUpKwPerLoop) {
        boolean trying = trialSince != 0L;
        if (actualKw > 0 || (reading != null && reading.lastDrawAt >= opened
                && reading.lastDrawAt != 0L)) powerSeen = true;
        // A normal ramp closes the startup window, even after a later reduction.
        if (!trying && (commandKw > START_KW || normalKw > START_KW)) used = true;
        if (used && !trying) return normalKw;

        // The entire initial command must fit below the current target. Never
        // use the hold band or assume that a previous vehicle's load is gone.
        int budgetKw = (int)Math.floor(Math.max(0.0d, headroomA)
            * KsemDcAllocator.DC_KW_PER_GRID_A);
        int expectedKw = trying ? trialKw : START_KW;
        if (!eligible || transaction == null || normalKw < expectedKw
                || commandKw != expectedKw
                || reading == null || reading.at < opened || reading.at > now
                || now - reading.at > MAX_AGE_MS
                || reading.at < lastReading
                || (lastReading != 0L && reading.at - lastReading > MAX_SAMPLE_SPACING_MS)) {
            return cancel(normalKw, "conditions");
        }

        int initialKw = Math.min(startLimitKw, budgetKw);
        boolean beforeFlow = !powerSeen && actualKw == 0 && reading.amps == 0
            && now >= opened && now - opened < ZERO_WINDOW_MS
            && reading.seconds * 1000L < ZERO_WINDOW_MS;
        if (trying) {
            if (now < trialSince || now - trialSince >= (zeroStart ? ZERO_RESPONSE_MS : RESPONSE_MS))
                return cancel(normalKw, "timeout");
            // Once current flows only the lower of two native readings,
            // corroborated by the current V3 frame, can offset pending power.
            int drawnKw = zeroStart ? Math.min(confirmedKw, reading.watts / 1000) : 0;
            if (budgetKw < trialKw - drawnKw
                    || (zeroStart && startLimitKw < trialKw)
                    || (zeroStart && powerSeen && reading.amps == 0 && actualKw == 0)
                    || (!zeroStart && (actualKw <= 0 || reading.watts <= 0))) {
                return cancel(normalKw, "reserve or response");
            }
            // The initial budget can only shrink. A smaller configured ramp
            // spreads this one allowance over several polls at zero current.
            if (zeroStart && beforeFlow) goalKw = Math.min(goalKw, initialKw);
            if (reading.at <= lastStepAt || reading.at == lastReading) return trialKw;
            lastReading = reading.at;
            if (zeroStart && beforeFlow && trialKw < goalKw) {
                trialKw += Math.min(goalKw - trialKw, rampUpKwPerLoop);
                lastStepAt = now; // Never extend the original response deadline.
                System.out.println("[QC45] CCS startup ramp before flow targetKw="
                    + trialKw + " goalKw=" + goalKw + " budgetKw=" + budgetKw);
                return trialKw;
            }
            boolean follows = actualKw >= trialKw - 1 && actualKw <= trialKw + 1
                && reading.watts >= (trialKw - 1) * 1000 && reading.watts <= (trialKw + 1) * 1000;
            if (firstResponse && follows) {
                interrupt();
                System.out.println("[QC45] CCS startup step confirmed actualW=" + reading.watts);
                return normalKw;
            }
            firstResponse = follows;
            return trialKw;
        }

        // A vehicle can remain at 0 A under the 5 kW pilot. Permit exactly
        // one start attempt before the first draw, only after the floor has been
        // applied and with a fresh, fault-free charging frame for this session.
        if (beforeFlow && initialKw > START_KW && reading.at > opened) {
            used = true;
            zeroStart = true;
            goalKw = initialKw;
            trialKw = START_KW + Math.min(goalKw - START_KW, rampUpKwPerLoop);
            trialSince = lastStepAt = now;
            lastReading = reading.at;
            System.out.println("[QC45] CCS startup step 5->" + trialKw
                + "kW before flow goalKw=" + goalKw + " budgetKw=" + budgetKw
                + " timeoutMs=" + ZERO_RESPONSE_MS);
            return trialKw;
        }

        if (budgetKw < STEP_KW || now < opened || now - opened >= START_WINDOW_MS
                || reading.seconds * 1000L >= START_WINDOW_MS || reading.lowSince == 0L
                || actualKw != reading.watts / 1000) {
            interrupt();
            return normalKw;
        }
        lowSince = lowSince == 0L ? reading.at : Math.max(lowSince, reading.lowSince);
        lastReading = reading.at;
        if (reading.at - lowSince < STABLE_MS) return normalKw;
        used = true;
        zeroStart = false;
        trialKw = STEP_KW;
        trialSince = lastStepAt = now;
        System.out.println("[QC45] CCS startup step 5->6kW actualW=" + reading.watts
            + " currentA=" + reading.amps + " timeoutMs=" + RESPONSE_MS);
        return STEP_KW;
    }

    private int cancel(int normalKw, String reason) {
        boolean trying = trialSince != 0L;
        interrupt();
        if (!trying) return normalKw;
        System.out.println("[QC45] CCS startup step cancelled reason=" + reason);
        return Math.min(normalKw, START_KW);
    }
}
