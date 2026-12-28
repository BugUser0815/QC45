package de.rothner.qc45;

import java.io.InputStream;
import java.util.Calendar;
import java.util.Properties;
import java.util.TimeZone;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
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

    @Test
    public void dateRangeCoversBothBerlinDatesAndDoesNotRepeat() {
        FullPowerPeriod period = period("2026-12-28", "2027-01-06");
        long start = utcTime(2026, Calendar.DECEMBER, 27, 23, 0, 0);
        long end = utcTime(2027, Calendar.JANUARY, 6, 23, 0, 0);
        assertFalse(period.contains(start - 1L));
        for (long now = start; now < end; now += 60000L) {
            assertTrue(period.contains(now));
            assertEquals(34.0d, target(now, period), 0.000001d);
        }
        assertTrue(period.contains(end - 1L));
        assertFalse(period.contains(end));
        assertFalse(period.contains(localTime(2027, Calendar.DECEMBER, 28, 12, 0)));
        assertFalse(period.contains(localTime(2028, Calendar.JANUARY, 6, 12, 0)));
        assertEquals(25.0d, target(localTime(2026, Calendar.DECEMBER, 25, 12, 0), period), 0.000001d);
        assertEquals(34.0d, target(localTime(2027, Calendar.JANUARY, 7, 6, 29), period), 0.000001d);
        assertEquals(25.0d, target(localTime(2027, Calendar.JANUARY, 7, 6, 30), period), 0.000001d);
    }

    @Test
    public void singleDaysUseLocalMidnightAcrossClockChanges() {
        FullPowerPeriod spring = period("2027-03-28", "2027-03-28");
        long springStart = utcTime(2027, Calendar.MARCH, 27, 23, 0, 0);
        assertTrue(spring.contains(springStart));
        assertTrue(spring.contains(springStart + 23 * 3600000L - 1));
        assertFalse(spring.contains(springStart + 23 * 3600000L));
        FullPowerPeriod fall = period("2027-10-31", "2027-10-31");
        long fallStart = utcTime(2027, Calendar.OCTOBER, 30, 22, 0, 0);
        assertTrue(fall.contains(fallStart));
        assertTrue(fall.contains(fallStart + 25 * 3600000L - 1));
        assertFalse(fall.contains(fallStart + 25 * 3600000L));
    }

    @Test
    public void absentStationKeysUseOnlyTheBundledPeriod() throws Exception {
        Properties defaults = new Properties();
        try (InputStream in = FullPowerPeriod.class.getResourceAsStream("loadmanager-period.properties")) {
            assertNotNull(in);
            defaults.load(in);
        }
        String from = defaults.getProperty("loadmanager.fullPowerFrom").trim();
        String until = defaults.getProperty("loadmanager.fullPowerUntil").trim();
        FullPowerPeriod configured = FullPowerPeriod.load(new Properties());
        if (from.isEmpty() && until.isEmpty()) assertSame(FullPowerPeriod.NONE, configured);
        else assertEquals(from + ".." + until, configured.toString());
    }

    @Test
    public void localDatesAreAnAtomicOverrideEvenWhenInvalidOrDisabled() {
        assertSame(FullPowerPeriod.NONE, FullPowerPeriod.parse(new Properties()));
        assertSame(FullPowerPeriod.NONE, period("", " "));
        assertSame(FullPowerPeriod.NONE, period(null, "2027-12-31"));
        assertSame(FullPowerPeriod.NONE, period("2026-01-01", null));
        assertSame(FullPowerPeriod.NONE, period("2027-02-29", "2027-03-01"));
        assertSame(FullPowerPeriod.NONE, period("2027-02-01", "2027-02-30"));
        assertSame(FullPowerPeriod.NONE, period("2027-01-03", "2027-01-02"));
        assertSame(FullPowerPeriod.NONE, period("2027-1-01", "2027-01-02"));
        assertSame(FullPowerPeriod.NONE, period("2027-01-01", "2027-01-02-extra"));
        FullPowerPeriod leapDay = period(" 2028-02-29 ", "2028-02-29");
        assertTrue(leapDay.contains(localTime(2028, Calendar.FEBRUARY, 29, 12, 0)));
        assertFalse(leapDay.contains(localTime(2026, Calendar.DECEMBER, 28, 12, 0)));
    }

    @Test
    public void periodRemovesOnlyTheDaytimeReduction() {
        long now = localTime(2027, Calendar.JANUARY, 6, 12, 0);
        assertEquals(23.0d, LoadManager.phaseTargetA(now, 23, 35, 1.5, 20, true), 0.000001d);
        assertEquals(30.0d, LoadManager.phaseTargetA(now, 34, 30, 1.5, 25, true), 0.000001d);
        assertEquals(49.0d, LoadManager.phaseTargetA(now, 49, 50, 1.5, 42, true), 0.000001d);
        assertEquals(42.0d, LoadManager.phaseTargetA(now, 49, 50, 1.5, 42, false), 0.000001d);
    }

    private static double target(long now, FullPowerPeriod period) {
        return LoadManager.phaseTargetA(now, 34, 35, 1.5, 25, period.contains(now));
    }

    private static FullPowerPeriod period(String from, String until) {
        Properties p = new Properties();
        if (from != null) p.setProperty("loadmanager.fullPowerFrom", from);
        if (until != null) p.setProperty("loadmanager.fullPowerUntil", until);
        return FullPowerPeriod.load(p);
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
