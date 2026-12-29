package de.rothner.qc45;

import java.io.IOException;
import java.util.Calendar;
import java.util.Properties;
import java.util.TimeZone;

import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Exercises complete polling cycles through the coordinator and hardware boundary. */
public final class LoadManagerControlTest {
    @After public void clearCcsReading() {
        CcsRawTracerV2.observeValidatedStatus(new byte[14], System.currentTimeMillis());
    }

    @Test
    public void lowCcsPlateauGetsOneBoundedStepThenReturnsToFive() throws Exception {
        Fixture f = ccsFixture();
        f.ccs(364, 46); // short startup excursion
        f.ccs(361, 0);
        f.ccs(361, 4);
        for (int i = 0; i < 5; i++) {
            f.ccs(361 + i % 2, 8);
            assertEquals(5, f.command());
        }
        for (int i = 0; i < 5; i++) {
            f.ccs(362, 8);
            assertEquals(6, f.command());
        }
        for (int i = 0; i < 80; i++) {
            f.ccs(362, 8);
            assertEquals(5, f.command());
        }
        assertEquals(0, f.station.acWrites);
    }

    @Test
    public void twoFreshResponsesReleaseTheNormalRampRespectingEvcc() throws Exception {
        Fixture f = probing();
        f.limits.requestDcBudget(9);
        f.ccs(362, 16);
        assertEquals(6, f.command());
        f.ccs(362, 8);
        f.ccs(362, 16);
        assertEquals(6, f.command());
        f.ccs(362, 16);
        assertEquals(9, f.command());
        f.limits.requestDcBudget(5);
        f.ccs(362, 8);
        f.limits.requestDcBudget(35);
        assertStaysAtFive(f, 10);
    }

    @Test
    public void normalRampThenReductionNeverEnablesAStartupTrial() throws Exception {
        Fixture f = ccsFixture();
        f.ccs(362, 12);
        f.ccs(362, 12);
        assertEquals(10, f.command());
        f.limits.requestDcBudget(5);
        f.ccs(362, 8);
        f.limits.requestDcBudget(35);
        assertStaysAtFive(f, 12);
    }

    @Test
    public void fullStepNeedsHeadroomOnTheHighestPhaseAndNoProtectionCap() throws Exception {
        Fixture f = ccsFixture();
        f.meter.criticalA = 24.1d; // less than 6 kW without crediting low output
        assertStaysAtFive(f, 8);
        f.meter.criticalA = 8.9d;
        f.limits.setStageCaps(5, 43);
        assertStaysAtFive(f, 8);
        f.limits.releaseStageCapsAtCurrentTargets();
        assertStaysAtFive(f, 5);
        f.ccs(362, 8);
        assertEquals(6, f.command());
        f.meter.criticalA = 25.0d;
        f.ccs(362, 8);
        assertEquals(5, f.command());
        f.meter.criticalA = 8.0d;
        assertStaysAtFive(f, 10);
    }

    @Test
    public void noStepWithoutFreshPermitOrValidStationAndTransaction() throws Exception {
        Fixture f = ccsFixture();
        f.station.id = null;
        assertStaysAtFive(f, 8);
        f.station.id = "new";
        f.limits.requestDcBudget(5);
        assertStaysAtFive(f, 9);
        f.limits.requestDcBudget(35);
        f.limits.setCcsAvailable(false);
        assertStaysAtFive(f, 8);
        f.limits.setCcsAvailable(true);
        f.limits.expireDcRequestIfStale(System.currentTimeMillis()
            + ChargingLimitCoordinator.DC_REQUEST_TIMEOUT_MS + 1L);
        assertStaysAtFive(f, 8);
    }

    @Test
    public void interruptedTrialDoesNotRearmUntilTransactionChanges() throws Exception {
        Fixture f = probing();
        f.meter.fail = true;
        f.ccs(362, 8);
        assertEquals(5, f.command());
        f.meter.fail = false;
        assertStaysAtFive(f, 15);
        f.station.id = "second";
        assertStaysAtFive(f, 6);
        f.ccs(362, 8);
        assertEquals(6, f.command());
        f.station.id = "third"; // no inactive poll in between
        f.ccs(362, 16);
        assertEquals(5, f.command());
        f.ccs(362, 16);
        assertEquals(10, f.command());
    }

    @Test
    public void timeoutStopAndBlockTakePriorityOverTrial() throws Exception {
        Fixture f = probing();
        f.limits.requestDcBudget(0);
        f.ccs(362, 8);
        assertEquals(0, f.limits.effectiveDcKw());
        assertEquals(5, f.command());
        f = probing();
        f.limits.expireDcRequestIfStale(System.currentTimeMillis()
            + ChargingLimitCoordinator.DC_REQUEST_TIMEOUT_MS + 1L);
        f.ccs(362, 8);
        assertEquals(5, f.command());
        f = probing();
        f.limits.setBlocked(ChargingLimitCoordinator.FAILBACK, true);
        f.ccs(362, 8);
        assertEquals(0, f.limits.effectiveDcKw());
        assertEquals(5, f.command());
    }

    @Test
    public void staleFaultedOrInconsistentCcsDataCannotUnlockPower() throws Exception {
        Fixture f = ccsFixture();
        f.ccs(362, 8);
        for (int i = 0; i < 10; i++) {
            f.manager.runCycle(f.now += 1000L); // same old raw frame
            assertEquals(5, f.command());
        }
        for (int i = 0; i < 10; i++) {
            f.ccs(362, 8, 2, 1);
            assertEquals(5, f.command());
        }
        for (int i = 0; i < 10; i++) {
            f.ccs(362, 8, 3, 0);
            assertEquals(5, f.command());
        }
        f = probing();
        f.manager.runCycle(f.now += 2000L);
        assertEquals(5, f.command());
        assertStaysAtFive(f, 8);
    }

    @Test
    public void aBriefZeroBetweenMeterPollsRestartsTheWait() throws Exception {
        Fixture f = ccsFixture();
        assertStaysAtFive(f, 6);
        CcsRawTracerV2.observeValidatedStatus(new byte[14], f.now + 500L);
        assertStaysAtFive(f, 5);
        f.ccs(362, 8);
        assertEquals(6, f.command());
        f.ccs(362, 0);
        assertEquals(5, f.command());
        assertStaysAtFive(f, 10);
    }

    @Test
    public void independentFrameAndPollClocksDoNotPrematurelyEndTrial() throws Exception {
        Fixture f = probing();
        // The intermediate frame is not polled. Both polled readings are fresh.
        f.ccsReading(362, 8, 0, f.now + 510L);
        f.now += 530L;
        f.ccs(362, 8);
        assertEquals(6, f.command());
        f.ccs(362, 8);
        assertEquals(6, f.command());
        f.ccs(362, 8, 2, 1);
        assertEquals(5, f.command());
    }

    @Test
    public void lowPowerAtBothDcConnectorsCannotEnableATrial() throws Exception {
        Fixture f = ccsFixture();
        f.station.active[1] = true;
        f.station.power[1] = 1;
        assertStaysAtFive(f, 10);
        assertEquals(5, f.station.limit[1]);
    }

    @Test
    public void zeroStartExpiresOnceAndNeverAppliesToChademo() throws Exception {
        Fixture f = ccsFixture();
        for (int i = 0; i < 62; i++) {
            if (i == 16) f.now += 100L; // beyond deadline despite real I/O jitter
            f.ccs(362, 0);
            assertEquals(i >= 1 && i <= 15 ? 10 : 5, f.command());
        }
        assertStaysAtFive(f, 10);
        f = ccsFixture();
        f.station.active[1] = true;
        f.station.power[1] = 2;
        f.station.active[2] = false;
        for (int i = 0; i < 10; i++) {
            f.ccs(362, 8);
            assertEquals(5, f.station.limit[1]);
        }
    }

    @Test
    public void noStartStepAfterBriefDrawBetweenPollsOrLateControllerTime() throws Exception {
        Fixture f = ccsFixture();
        f.ccs(0, 0);
        f.ccsReading(360, 12, 0, f.now + 400L);
        f.ccs(360, 0);
        assertEquals(5, f.command());
        f.station.id = "new";
        f.ccs(0, 0);
        byte[] frame = new byte[14];
        frame[0] = 0x63;
        frame[1] = 0x70;
        frame[5] = 30;
        CcsRawTracerV2.observeValidatedStatus(frame, f.now += 1000L);
        f.manager.runCycle(f.now);
        assertEquals(5, f.command());
    }

    @Test
    public void interruptedFlowDoesNotKeepTheStartAllowance() throws Exception {
        Fixture f = ccsFixture();
        f.ccs(0, 0);
        f.ccs(0, 0);
        assertEquals(10, f.command());
        f.ccs(360, 27);
        f.ccs(360, 0);
        assertEquals(5, f.command());
        f.ccs(360, 0);
        assertEquals(5, f.command());
    }

    @Test
    public void ccsStartUsesOnlyWholeKwBelowTheBusiestPhaseTarget() throws Exception {
        for (int i = 0; i <= 350; i++) {
            double amps = i / 10.0d;
            Fixture f = ccsFixture();
            f.meter.criticalA = amps;
            f.ccs(0, 0);
            assertEquals(5, f.command());
            f.ccs(0, 0);
            int budget = (int)Math.floor((34.0d - amps) * 0.60d);
            assertEquals("L2=" + amps, Math.max(5, Math.min(10, budget)), f.command());
            if (f.command() > 5)
                assertTrue(amps + f.command() / 0.60d <= 34.000001d);
            assertEquals(5, f.station.limit[1]);
            assertEquals(0, f.station.acWrites);
        }
    }

    @Test
    public void freshHigherEvccRequestCanArriveAfterAuthorization() throws Exception {
        Fixture f = ccsFixture();
        f.limits.requestDcBudget(5);
        f.ccs(0, 0);
        f.ccs(360, 0);
        assertEquals(5, f.command());
        f.limits.requestDcBudget(8);
        f.ccs(360, 0);
        assertEquals(8, f.command());
        f.limits.requestDcBudget(35);
        f.ccs(360, 0);
        assertEquals(8, f.command());
        f.ccs(360, 22);
        assertEquals(8, f.command());
        f.ccs(360, 22);
        assertEquals(13, f.command());
    }

    @Test
    public void beforeFlowHonoursRampAndConfigIncludingOptOut() throws Exception {
        for (int[] limits : new int[][] {{5, 5, 5}, {5, 7, 7}, {1, 10, 6}, {5, 10, 10}}) {
            Fixture f = new Fixture(limits[0], 34.0d, FullPowerPeriod.NONE, limits[1]);
            f.station.id = "ccs";
            f.station.active[2] = true;
            f.ccs(0, 0);
            f.ccs(0, 0);
            assertEquals(limits[2], f.command());
        }
    }

    @Test
    public void oneKwRampReachesEachStartBudgetWithoutExceedingIt() throws Exception {
        for (int i = 0; i <= 350; i++) {
            double amps = i / 10.0d;
            Fixture f = ccsFixture(1);
            f.meter.criticalA = amps;
            int budget = (int)Math.floor((34.0d - amps) * 0.60d);
            for (int cycle = 0; cycle <= 6; cycle++) {
                f.ccs(360, 0);
                int expected = Math.min(5 + cycle, Math.max(5, Math.min(10, budget)));
                assertEquals("L2=" + amps + " cycle=" + cycle, expected, f.command());
            }
        }
    }

    @Test
    public void smallerStepsDoNotRestartTheResponseDeadlineOrReuseFrames() throws Exception {
        Fixture f = ccsFixture(1);
        f.ccs(0, 0);
        f.ccs(0, 0);
        assertEquals(6, f.command());
        f.manager.runCycle(f.now + 400L);
        assertEquals(6, f.command());
        for (int seconds = 1; seconds <= 14; seconds++) {
            f.ccs(0, 0);
            assertEquals(Math.min(10, 6 + seconds), f.command());
        }
        f.now += 100L;
        f.ccs(0, 0);
        assertEquals(5, f.command());
        assertStaysAtFive(f, 10);
    }

    @Test
    public void startRampStopsAtFirstCurrentUntilTwoMatchingResponses() throws Exception {
        Fixture f = ccsFixture(1);
        f.ccs(360, 0);
        f.ccs(360, 0);
        f.ccs(360, 0);
        assertEquals(7, f.command());
        f.ccs(360, 8);
        f.ccs(360, 8);
        assertEquals(7, f.command());
        f.ccs(360, 19);
        assertEquals(7, f.command());
        f.ccs(360, 19);
        assertEquals(8, f.command());
    }

    @Test
    public void futureStepsCanOnlyLoseBudgetAndCancelIfCurrentStepNoLongerFits() throws Exception {
        for (boolean meter : new boolean[] {false, true}) {
            Fixture f = ccsFixture(1);
            f.ccs(0, 0);
            f.ccs(0, 0);
            assertEquals(6, f.command());
            if (meter) f.meter.criticalA = 21.0d;
            else f.limits.requestDcBudget(7);
            f.ccs(0, 0);
            assertEquals(7, f.command());
            f.meter.criticalA = 4;
            f.limits.requestDcBudget(35);
            f.ccs(0, 0);
            assertEquals(7, f.command());
            if (meter) f.meter.criticalA = 23.0d;
            else f.limits.requestDcBudget(6);
            f.ccs(0, 0);
            assertEquals(5, f.command());
            f.meter.criticalA = 4;
            f.limits.requestDcBudget(35);
            f.ccs(0, 0);
            assertEquals(5, f.command());
        }
    }

    @Test
    public void noFurtherStartIncreaseOutsideFirstFifteenSeconds() throws Exception {
        Fixture f = ccsFixture(1);
        f.limits.requestDcBudget(5);
        for (int i = 0; i < 14; i++) f.ccs(0, 0);
        f.limits.requestDcBudget(35);
        f.ccs(0, 0);
        assertEquals(6, f.command());
        f.ccs(0, 0);
        assertEquals(6, f.command());
    }

    @Test
    public void zeroStartRespectsDaytimeAndConfiguredHolidayPeriod() throws Exception {
        Calendar local = Calendar.getInstance(TimeZone.getTimeZone("Europe/Berlin"));
        local.clear();
        local.set(2027, Calendar.JANUARY, 6, 12, 0);
        Properties config = new Properties();
        config.setProperty("loadmanager.fullPowerFrom", "2027-01-06");
        config.setProperty("loadmanager.fullPowerUntil", "2027-01-06");
        for (int i = 0; i < 2; i++) {
            Fixture f = new Fixture(5, 25.0d, FullPowerPeriod.load(config));
            f.station.id = "ccs";
            f.station.active[2] = true;
            f.meter.criticalA = 13.0d;
            f.now = local.getTimeInMillis();
            f.ccs(360, 0);
            f.ccs(360, 0);
            assertEquals(i == 0 ? 10 : 7, f.command());
            local.add(Calendar.DAY_OF_MONTH, 1);
        }
    }

    @Test
    public void zeroStartNeedsFreshPostTransactionFramesAndNoPreviousDraw() throws Exception {
        Fixture f = ccsFixture();
        f.ccs(0, 0);
        f.manager.runCycle(f.now += 1000L); // same frame that opened the transaction
        assertEquals(5, f.command());
        f.manager.runCycle(f.now += 1000L);
        assertEquals(5, f.command());
        f.ccs(360, 0, 0, 1);
        assertEquals(5, f.command());
        f.ccs(360, 1);
        f.ccs(360, 0);
        assertEquals(5, f.command());
        f.station.id = "next";
        f.ccs(360, 0);
        assertEquals(5, f.command());
        f.ccs(360, 0);
        assertEquals(10, f.command());
        f.station.id = null;
        f.ccs(360, 0);
        assertEquals(5, f.command());
        f.station.id = "next";
        f.ccs(360, 0);
        assertEquals(5, f.command());
    }

    @Test
    public void zeroStartCancelsOnAnyLossOfReserveOrTelemetry() throws Exception {
        for (int fault = 0; fault <= 8; fault++) {
            Fixture f = ccsFixture();
            f.ccs(0, 0);
            f.ccs(0, 0);
            assertEquals(10, f.command());
            switch (fault) {
                case 0: f.meter.criticalA = 18.0d; break; // hold band cannot fund start
                case 1: f.limits.setStageCaps(9, 43); break;
                case 2: f.limits.requestDcBudget(0); break;
                case 3: f.limits.setBlocked(ChargingLimitCoordinator.FAILBACK, true); break;
                case 4: f.limits.expireDcRequestIfStale(System.currentTimeMillis() + 31000L); break;
                case 5: f.meter.fail = true; break;
                case 6: f.limits.setCcsAvailable(false); break;
                case 7: f.station.active[1] = true; break;
                case 8: break; // stale V3
            }
            if (fault == 8) f.manager.runCycle(f.now += 2000L);
            else f.ccs(360, 0);
            assertEquals("fault=" + fault, 5, f.command());
            if (fault == 2 || fault == 3 || fault == 5 || fault == 6)
                assertEquals(0, f.limits.effectiveDcKw());
            f.meter.fail = false;
            f.meter.criticalA = 4;
            f.station.active[1] = false;
            f.limits.setCcsAvailable(true);
            f.limits.requestDcBudget(35);
            f.limits.releaseStageCapsAtCurrentTargets();
            f.limits.setBlocked(ChargingLimitCoordinator.FAILBACK, false);
            for (int i = 0; i < 7; i++) {
                f.ccs(360, 0);
                assertEquals("rearmed fault=" + fault, 5, f.command());
            }
        }
    }

    @Test
    public void recheckEvccAfterNativeReadBeforePublishingStartStep() throws Exception {
        for (final int request : new int[] {0, 5, 7}) {
            final Fixture f = ccsFixture();
            f.ccs(0, 0);
            f.station.duringPowerRead = new Runnable() {
                public void run() {
                    try { f.limits.requestDcBudget(request); }
                    catch (Exception failure) { throw new AssertionError(failure); }
                }
            };
            f.ccs(0, 0);
            assertEquals(request, f.limits.effectiveDcKw());
            assertEquals(Math.max(5, request), f.command());
            f.limits.requestDcBudget(35);
            assertEquals("renewal must wait for another grid calculation",
                Math.max(5, request), f.command());
        }
    }

    @Test
    public void noZeroStartAfterLatePermitOrInvalidMeterRead() throws Exception {
        Fixture f = ccsFixture();
        f.limits.requestDcBudget(5);
        for (int i = 0; i < 16; i++) f.ccs(360, 0);
        f.limits.requestDcBudget(35);
        f.ccs(360, 0);
        assertEquals(5, f.command());
        for (double invalid : new double[] {Double.NaN, Double.POSITIVE_INFINITY, -1.0d}) {
            f = ccsFixture();
            f.ccs(360, 0);
            f.meter.criticalA = invalid;
            f.ccs(360, 0);
            assertEquals(5, f.command());
            assertTrue(f.limits.snapshot().loadMeterBlocked);
        }
    }

    private static Fixture ccsFixture() throws Exception {
        return ccsFixture(5);
    }

    private static Fixture ccsFixture(int ramp) throws Exception {
        Fixture f = new Fixture(ramp);
        f.station.id = "ccs";
        f.station.active[2] = true;
        f.meter.criticalA = 8.9d;
        return f;
    }

    private static Fixture probing() throws Exception {
        Fixture f = ccsFixture();
        assertStaysAtFive(f, 6);
        f.ccs(362, 8);
        assertEquals(6, f.command());
        return f;
    }

    private static void assertStaysAtFive(Fixture f, int count) {
        for (int i = 0; i < count; i++) {
            f.ccs(362, 8);
            assertEquals(5, f.command());
        }
    }

    @Test
    public void slowVehicleCannotAccumulateUnreachedLimits() throws Exception {
        Fixture f = new Fixture(5);
        f.station.active[2] = true;
        for (int i = 0; i < 15; i++) {
            f.tick(5.0d, 0);
            assertEquals(5, f.command());
        }
        f.tick(10.0d, 5);
        assertEquals(5, f.command());
        f.tick(10.0d, 5);
        assertEquals(10, f.command());
        for (int i = 0; i < 10; i++) {
            f.tick(10.0d, 5);
            assertEquals(10, f.command());
        }
    }

    @Test
    public void singleHighPowerReadingCannotUnlockNextRampStep() throws Exception {
        Fixture f = new Fixture(5);
        f.station.active[2] = true;
        f.tick(5.0d, 0);
        f.tick(8.0d, 5);
        f.tick(8.0d, 0);
        f.tick(8.0d, 5);
        assertEquals(5, f.command());
        f.tick(8.0d, 5);
        assertEquals(10, f.command());
    }

    @Test
    public void reducedCommandDoesNotReboundBeforeStationFollowsIt() throws Exception {
        Fixture f = new Fixture(5);
        f.station.active[2] = true;
        f.tick(5.0d, 5);
        f.tick(10.0d, 5);
        assertEquals(10, f.command());
        f.limits.requestDcBudget(5);
        f.tick(5.0d, 10, false);
        f.limits.requestDcBudget(35);
        f.tick(5.0d, 10);
        f.tick(5.0d, 10);
        assertEquals(5, f.command());
        f.tick(5.0d, 5);
        f.tick(5.0d, 5);
        assertEquals(10, f.command());
    }

    @Test
    public void smallCeilingExcessIsHeldButPermitWithdrawalStillStops() throws Exception {
        Fixture f = new Fixture(5);
        f.station.active[2] = true;
        f.tick(5.0d, 5);
        f.tick(10.0d, 5);
        assertEquals(10, f.command());
        f.tick(15.0d, 10);
        f.tick(35.1d, 10);
        assertEquals(10, f.command());
        f.limits.requestDcBudget(0);
        f.tick(5.0d, 5, false);
        assertEquals(0, f.limits.effectiveDcKw());
        assertEquals(5, f.command());
    }

    @Test
    public void liveDcSessionKeepsEvccAndGridLimitsAndResumesDaytimeWithoutRestart() throws Exception {
        Properties config = new Properties();
        config.setProperty("loadmanager.fullPowerFrom", "2027-01-06");
        config.setProperty("loadmanager.fullPowerUntil", "2027-01-06");
        Fixture f = new Fixture(5, 25.0d, FullPowerPeriod.load(config));
        f.station.active[2] = true;
        f.station.power[2] = 5;
        f.meter.criticalA = 25.0d;
        Calendar local = Calendar.getInstance(TimeZone.getTimeZone("Europe/Berlin"));
        local.clear();
        local.set(2027, Calendar.JANUARY, 6, 12, 0);
        long now = local.getTimeInMillis();
        f.limits.requestDcBudget(7);
        f.manager.runCycle(now);
        f.manager.runCycle(now + 1000L);
        assertEquals(7, f.command());
        f.limits.setStageCaps(5, 43);
        f.manager.runCycle(now + 2000L);
        assertEquals(5, f.command());
        f.limits.releaseStageCapsAtCurrentTargets();
        f.manager.runCycle(now + 3000L);
        assertEquals(7, f.command());
        local.set(2027, Calendar.JANUARY, 7, 6, 30);
        f.manager.runCycle(local.getTimeInMillis() - 1L);
        assertEquals(7, f.command());
        f.manager.runCycle(local.getTimeInMillis());
        assertEquals(5, f.command());
        assertEquals(0, f.station.acWrites);
    }

    @Test
    public void meterFailureDropsToNotladenAndRequalifiesBeforeRamping() throws Exception {
        Fixture f = new Fixture(5);
        f.station.active[2] = true;
        f.tick(5.0d, 5);
        f.tick(10.0d, 5);
        assertEquals(10, f.command());
        f.meter.fail = true;
        f.tick(10.0d, 10);
        assertEquals(5, f.command());
        assertTrue(f.limits.snapshot().loadMeterBlocked);
        f.meter.fail = false;
        for (int i = 0; i < 4; i++) {
            f.tick(5.0d, 5);
            assertEquals(5, f.command());
            assertTrue(f.limits.snapshot().loadMeterBlocked);
        }
        f.tick(5.0d, 5);
        assertEquals(5, f.command());
        assertFalse(f.limits.snapshot().loadMeterBlocked);
        f.tick(5.0d, 5);
        assertEquals(10, f.command());
    }

    @Test
    public void powerReadFailureCannotReleaseHigherBudget() throws Exception {
        Fixture f = new Fixture(5);
        f.station.active[2] = true;
        f.tick(5.0d, 5);
        f.tick(10.0d, 5);
        f.station.failPower = true;
        f.tick(5.0d, 5);
        assertEquals(5, f.command());
        assertTrue(f.limits.snapshot().loadMeterBlocked);
    }

    @Test
    public void connectorChangeDiscardsPreviousVehicleCatchupEvidence() throws Exception {
        Fixture f = new Fixture(5);
        f.station.active[2] = true;
        f.tick(5.0d, 5);
        f.tick(10.0d, 5);
        assertEquals(10, f.command());
        f.station.active[2] = false;
        f.station.active[1] = true;
        f.station.power[1] = 0;
        f.tick(5.0d, 10);
        assertEquals(5, f.station.limit[1]);
        assertEquals(5, f.station.limit[2]);
    }

    @Test
    public void permitRenewedDuringMeterReadMustNotCauseAFalseFiveKwDrop() throws Exception {
        final Fixture f = new Fixture(1);
        f.station.active[2] = true;
        for (int i = 0; i < 12; i++) f.tick(10.0d, f.command());
        final int before = f.command();
        assertTrue(before >= 10);
        f.meter.duringRead = new Runnable() {
            public void run() {
                try { f.limits.requestDcBudget(35); }
                catch (Exception e) { throw new AssertionError(e); }
            }
        };
        // Reproduce a cycle which began before evcc renewed while KSEM was read.
        f.manager.runCycle(System.currentTimeMillis() - 100L);
        assertTrue("fresh renewal cannot revoke a live permit", f.command() >= before);
    }

    @Test
    public void aZeroBudgetReceivedDuringMeterReadStillWithdrawsPower() throws Exception {
        final Fixture f = new Fixture(1);
        f.station.active[2] = true;
        for (int i = 0; i < 5; i++) f.tick(10.0d, 5);
        f.meter.duringRead = new Runnable() {
            public void run() {
                try { f.limits.requestDcBudget(0); }
                catch (Exception e) { throw new AssertionError(e); }
            }
        };
        f.manager.runCycle(System.currentTimeMillis() - 100L);
        assertEquals(0, f.limits.effectiveDcKw());
        assertEquals(5, f.command());
    }

    @Test
    public void evccTimeoutCapsRecoveredKsemAtFiveKwUntilAFreshBudgetArrives() throws Exception {
        Fixture f = new Fixture(1);
        f.station.active[2] = true;
        for (int i = 0; i < 5; i++) f.tick(10.0d, 5);
        f.limits.expireDcRequestIfStale(System.currentTimeMillis()
            + ChargingLimitCoordinator.DC_REQUEST_TIMEOUT_MS + 1L);
        f.meter.fail = true; f.tick(10.0d, 5, false);
        f.meter.fail = false;
        for (int i = 0; i < 10; i++) f.tick(5.0d, 5, false);
        assertEquals(5, f.command());
        assertTrue(f.limits.dcNetworkFallbackActive());
        f.tick(5.0d, 5, true);
        assertFalse(f.limits.dcNetworkFallbackActive());
        assertTrue(f.command() > 5);
    }

    @Test
    public void delayedVehicleAndOneCycleDelayedMeterConvergeWithoutGuardSawtooth()
            throws Exception {
        // Rectifier reaction is five cycles late; KSEM is one sample late.
        // 14.7 kW of site support makes a full 35 kW exceed the 35 A ceiling,
        // as in the live session. The old controller accumulated increases.
        Fixture f = new Fixture(1);
        f.station.active[2] = true;
        int[] delayedCommands = { 5, 5, 5, 5, 5 };
        int actual = 0;
        double measuredA = 4.0d;
        int minSettledCommand = 35;
        int maxSettledCommand = 0;
        for (int tick = 0; tick < 300; tick++) {
            int wanted = delayedCommands[tick % delayedCommands.length];
            actual += Math.max(-8, Math.min(2, wanted - actual));
            double realA = 4.0d + Math.max(0.0d, actual - 14.7d) / 0.65d;
            f.tick(measuredA, actual);
            assertTrue("guard reached at tick " + tick, realA < 35.0d);
            delayedCommands[tick % delayedCommands.length] = f.command();
            measuredA = realA;
            if (tick > 200) {
                minSettledCommand = Math.min(minSettledCommand, f.command());
                maxSettledCommand = Math.max(maxSettledCommand, f.command());
            }
        }
        assertTrue("charging must make progress", minSettledCommand >= 25);
        assertTrue("steady limit must stop oscillating",
            maxSettledCommand - minSettledCommand <= 1);
        assertEquals("normal DC control must not write AC", 0, f.station.acWrites);
    }

    private static final class Fixture {
        final FakeStation station = new FakeStation();
        final FakeMeter meter = new FakeMeter();
        final ChargingLimitCoordinator limits = new ChargingLimitCoordinator(
            station, 5, 50, 5, 43, false);
        final LoadManager manager;
        long now = 1000000L;

        void ccs(int volts, int amps) {
            ccs(volts, amps, volts * amps / 1000, 0);
        }

        void ccs(int volts, int amps, int nativeKw, int dtc) {
            now += 1000L;
            ccsReading(volts, amps, dtc, now);
            station.power[2] = nativeKw;
            manager.runCycle(now);
        }

        void ccsReading(int volts, int amps, int dtc, long time) {
            byte[] status = new byte[14];
            status[0] = 0x63;
            status[1] = 0x70;
            status[7] = (byte)dtc;
            status[9] = (byte)volts;
            status[10] = (byte)(volts >>> 8);
            status[11] = (byte)amps;
            CcsRawTracerV2.observeValidatedStatus(status, time);
        }

        Fixture(int ramp) throws Exception {
            this(ramp, 34.0d, FullPowerPeriod.NONE);
        }

        Fixture(int ramp, double daytimeTargetA, FullPowerPeriod period) throws Exception {
            this(ramp, daytimeTargetA, period, CcsStartupProbe.MAX_START_KW);
        }

        Fixture(int ramp, double daytimeTargetA, FullPowerPeriod period, int startKw) throws Exception {
            CcsRawTracerV2.observeValidatedStatus(new byte[14], 0L);
            limits.initializeNotladen();
            limits.setCcsAvailable(true);
            manager = new LoadManager(station, meter, limits,
                34.0d, 35.0d, 1.5d, 5, 50, 5, 43,
                ramp, 1000, 5000L, 2, daytimeTargetA, period, startKw);
            for (int i = 0; i < 5; i++) tick(4.0d, 0);
        }

        void tick(double criticalA, int actualKw) throws Exception {
            tick(criticalA, actualKw, true);
        }

        void tick(double criticalA, int actualKw, boolean renewPermit) throws Exception {
            if (renewPermit) limits.requestDcBudget(35);
            meter.criticalA = criticalA;
            station.power[2] = actualKw;
            manager.runCycle(System.currentTimeMillis());
        }

        int command() { return station.limit[2]; }
    }

    private static final class FakeMeter implements GridCurrentIo {
        double criticalA;
        boolean fail;
        Runnable duringRead;
        public KsemClient.Currents readCurrents() throws Exception {
            if (fail) throw new IOException("simulated KSEM failure");
            if (duringRead != null) duringRead.run();
            // L2 is deliberately the highest phase.
            return new KsemClient.Currents(Math.max(0.0d, criticalA - 3.0d), criticalA,
                Math.max(0.0d, criticalA - 1.0d));
        }
    }

    private static final class FakeStation implements ChargingSessionIdentityIo, ChargingLimitIo {
        final int[] limit = { 0, 0, 0, 0 };
        final int[] power = { 0, 0, 0, 0 };
        final boolean[] active = { false, false, false, false };
        boolean failPower;
        Runnable duringPowerRead;
        String id;
        public String sessionIdentity(int connector) { return id; }
        int acWrites;
        public boolean sessionActive(int connector) { return active[connector]; }
        public int powerKw(int connector) throws Exception {
            if (failPower) throw new IOException("simulated DC telemetry failure");
            if (duringPowerRead != null) duringPowerRead.run();
            return power[connector];
        }
        public void remoteStop(int connector) { active[connector] = false; }
        public int limitKw(int connector) { return limit[connector]; }
        public void setConnectorLimitKw(int connector, int kw) {
            if (connector == 3) acWrites++;
            limit[connector] = kw;
        }
        public void preArmConnectorLimitKw(int connector, int kw) {
            setConnectorLimitKw(connector, kw);
        }
    }
}
