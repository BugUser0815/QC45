package de.rothner.qc45;

/** One bounded 5 -> 6 kW trial per known CCS transaction. Owned by LoadManager. */
final class CcsStartupProbe {
    static final int START_KW = ChargingLimitCoordinator.NOTLADEN_KW;
    static final int STEP_KW = START_KW + 1;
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

        Reading(long at, int amps, int volts, int seconds, Reading previous) {
            this.at = at;
            this.amps = amps;
            this.watts = volts * amps;
            this.seconds = seconds;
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
    private long lowSince;
    private long lastReading;
    private long trialSince;
    private boolean firstResponse;

    boolean observeTransaction(String id, long now) {
        if (id == null || id.equals(transaction)) return false;
        interrupt();
        transaction = id;
        opened = now;
        used = false;
        return true;
    }

    // A communication gap or a cap cancels a trial. Neither can rearm it.
    void interrupt() {
        lowSince = lastReading = trialSince = 0L;
        firstResponse = false;
    }

    int adjust(long now, boolean eligible, Reading reading, int commandKw, int actualKw,
               int normalKw, double headroomA) {
        boolean trying = trialSince != 0L;
        // A normal ramp closes the startup window, even after a later reduction.
        if (!trying && (commandKw > START_KW || normalKw > START_KW)) used = true;
        if (used && !trying) return normalKw;

        // Reserve the entire 6 kW with no credit for the measured low output.
        // Do not spend the allocator's hysteresis band on an increase.
        int expectedKw = trying ? STEP_KW : START_KW;
        if (!eligible || transaction == null || normalKw < expectedKw
                || commandKw != expectedKw
                || !(headroomA * KsemDcAllocator.DC_KW_PER_GRID_A >= STEP_KW)
                || reading == null || reading.at < opened || reading.at > now
                || now - reading.at > MAX_AGE_MS
                || reading.at < lastReading || actualKw <= 0 || reading.watts <= 0
                || (lastReading != 0L && reading.at - lastReading > MAX_SAMPLE_SPACING_MS)) {
            return cancel(normalKw, "conditions");
        }

        if (trying) {
            if (now < trialSince || now - trialSince >= RESPONSE_MS)
                return cancel(normalKw, "timeout");
            if (reading.at <= trialSince || reading.at == lastReading) return STEP_KW;
            lastReading = reading.at;
            boolean follows = actualKw >= STEP_KW - 1 && actualKw <= STEP_KW + 1
                && reading.watts >= 5000 && reading.watts <= 7000;
            if (firstResponse && follows) {
                interrupt();
                System.out.println("[QC45] CCS startup step confirmed actualW=" + reading.watts);
                return normalKw;
            }
            firstResponse = follows;
            return STEP_KW;
        }

        if (now < opened || now - opened >= START_WINDOW_MS
                || reading.seconds * 1000L >= START_WINDOW_MS || reading.lowSince == 0L
                || actualKw != reading.watts / 1000) {
            interrupt();
            return normalKw;
        }
        lowSince = lowSince == 0L ? reading.at : Math.max(lowSince, reading.lowSince);
        lastReading = reading.at;
        if (reading.at - lowSince < STABLE_MS) return normalKw;
        used = true;
        trialSince = now;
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
