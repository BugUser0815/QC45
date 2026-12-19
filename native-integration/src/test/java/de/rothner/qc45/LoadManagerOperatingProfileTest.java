package de.rothner.qc45;

import java.util.Calendar;
import java.util.TimeZone;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class LoadManagerOperatingProfileTest {
    @Test
    public void mondayBefore0630UsesConfiguredNightTarget() {
        long before = localTime(2026, Calendar.SEPTEMBER, 7, 6, 29);
        assertFalse(LoadManager.isDaytimeBuffer(before));
        assertEquals(34.0d, LoadManager.phaseTargetA(before, 34.0d, 36.0d, 0.8d), 0.000001d);
    }

    @Test
    public void mondayAt0630StartsTwentyFiveAmpBuffer() {
        long start = localTime(2026, Calendar.SEPTEMBER, 7, 6, 30);
        assertTrue(LoadManager.isDaytimeBuffer(start));
        assertEquals(25.0d, LoadManager.phaseTargetA(start, 34.0d, 36.0d, 0.8d), 0.000001d);
    }

    @Test
    public void mondayUntil1759UsesTwentyFiveAmps() {
        long beforeClose = localTime(2026, Calendar.SEPTEMBER, 7, 17, 59);
        assertTrue(LoadManager.isDaytimeBuffer(beforeClose));
        assertEquals(25.0d, LoadManager.phaseTargetA(beforeClose, 34.0d, 36.0d, 0.8d), 0.000001d);
    }

    @Test
    public void mondayAt1800ReturnsToConfiguredNightTarget() {
        long close = localTime(2026, Calendar.SEPTEMBER, 7, 18, 0);
        assertFalse(LoadManager.isDaytimeBuffer(close));
        assertEquals(34.0d, LoadManager.phaseTargetA(close, 34.0d, 36.0d, 0.8d), 0.000001d);
    }

    @Test
    public void fridayStillUsesDaytimeBufferUntil1800() {
        assertTrue(LoadManager.isDaytimeBuffer(localTime(2026, Calendar.DECEMBER, 18, 17, 59)));
        assertFalse(LoadManager.isDaytimeBuffer(localTime(2026, Calendar.DECEMBER, 18, 18, 0)));
    }

    @Test
    public void saturdayUsesOffHoursTargetAllDay() {
        long midnight = localTime(2026, Calendar.DECEMBER, 19, 0, 0);
        for (int minute = 0; minute < 24 * 60; minute++) {
            long saturday = midnight + minute * 60000L;
            assertFalse(LoadManager.isDaytimeBuffer(saturday));
            assertEquals(34.0d, LoadManager.phaseTargetA(saturday, 34.0d, 35.0d, 1.5d), 0.000001d);
        }
    }

    @Test
    public void sundayHasNoDaytimeBuffer() {
        long sunday = localTime(2026, Calendar.SEPTEMBER, 13, 12, 0);
        assertFalse(LoadManager.isDaytimeBuffer(sunday));
        assertEquals(34.0d, LoadManager.phaseTargetA(sunday, 34.0d, 36.0d, 0.8d), 0.000001d);
    }

    @Test
    public void commandCeilingStillOverridesScheduleWhenLower() {
        long sunday = localTime(2026, Calendar.SEPTEMBER, 13, 12, 0);
        assertEquals(34.0d, LoadManager.phaseTargetA(sunday, 34.0d, 34.0d, 0.8d), 0.000001d);
    }

    @Test
    public void qc45GmtClockIsConvertedToBerlinLocalTime() {
        // 04:30 UTC on Sep 3 is 06:30 CEST in Europe/Berlin.
        long qc45Clock = utcTime(2026, Calendar.SEPTEMBER, 3, 4, 30, 0);
        assertTrue(LoadManager.isDaytimeBuffer(qc45Clock));
        assertEquals(25.0d, LoadManager.phaseTargetA(qc45Clock, 34.0d, 36.0d, 0.8d), 0.000001d);
    }

    @Test
    public void liveConfigurationKeepsConfiguredTargetAndUsesHysteresisAsHoldBand() {
        long liveSession = utcTime(2026, Calendar.OCTOBER, 23, 17, 30, 0);
        assertEquals(34.0d, LoadManager.operatingTargetA(
            liveSession, 34.0d, 35.0d, 1.5d), 0.000001d);
    }

    @Test
    public void daytimeScheduleCannotOverrideLowerConfiguredTarget() {
        long daytime = localTime(2026, Calendar.SEPTEMBER, 7, 12, 0);
        assertEquals(23.0d, LoadManager.phaseTargetA(
            daytime, 23.0d, 35.0d, 1.5d), 0.000001d);
    }

    @Test
    public void fiftyAmpInstallationUsesConfiguredDaytimeAndNightTargets() {
        long daytime = localTime(2026, Calendar.SEPTEMBER, 7, 12, 0);
        long evening = localTime(2026, Calendar.SEPTEMBER, 7, 20, 0);
        assertEquals(45.0d, LoadManager.phaseTargetA(
            daytime, 49.0d, 50.0d, 1.5d, 45.0d), 0.000001d);
        assertEquals(49.0d, LoadManager.phaseTargetA(
            evening, 49.0d, 50.0d, 1.5d, 45.0d), 0.000001d);
    }

    private static long localTime(int year, int month, int day, int hour, int minute) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("Europe/Berlin"));
        c.clear();
        c.set(year, month, day, hour, minute, 0);
        return c.getTimeInMillis();
    }

    private static long utcTime(int year, int month, int day, int hour, int minute, int second) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("GMT"));
        c.clear();
        c.set(year, month, day, hour, minute, second);
        return c.getTimeInMillis();
    }
}
