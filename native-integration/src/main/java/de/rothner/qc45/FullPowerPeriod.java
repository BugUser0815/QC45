package de.rothner.qc45;

import java.io.IOException;
import java.io.InputStream;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.Locale;
import java.util.Properties;
import java.util.TimeZone;

/** Optional off-hours profile. Read once at startup, checked on every DC cycle. */
final class FullPowerPeriod {
    private static final String FROM = "loadmanager.fullPowerFrom";
    private static final String UNTIL = "loadmanager.fullPowerUntil";
    static final FullPowerPeriod NONE = new FullPowerPeriod(0, 0, "disabled");

    private final long startMillis;
    private final long endExclusiveMillis;
    private final String dates;

    private FullPowerPeriod(long startMillis, long endExclusiveMillis, String dates) {
        this.startMillis = startMillis;
        this.endExclusiveMillis = endExclusiveMillis;
        this.dates = dates;
    }

    boolean contains(long now) {
        return startMillis <= now && now < endExclusiveMillis;
    }

    public String toString() { return dates; }

    static FullPowerPeriod load(Properties station) {
        // Never complete a partial local range with a date from the JAR.
        if (station.getProperty(FROM) != null || station.getProperty(UNTIL) != null) {
            return parse(station);
        }
        try (InputStream in = FullPowerPeriod.class.getResourceAsStream("loadmanager-period.properties")) {
            if (in == null) return NONE;
            Properties bundled = new Properties();
            bundled.load(in);
            return parse(bundled);
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("[QC45] Cannot read bundled full power period, using weekly profile");
            return NONE;
        }
    }

    static FullPowerPeriod parse(Properties p) {
        String from = p.getProperty(FROM, "").trim();
        String until = p.getProperty(UNTIL, "").trim();
        if (from.isEmpty() && until.isEmpty()) return NONE;
        try {
            long start = midnight(from).getTimeInMillis();
            Calendar end = midnight(until);
            if (end.getTimeInMillis() < start) throw new IllegalArgumentException();
            // A local day can be 23 or 25 hours when daylight saving changes.
            end.add(Calendar.DAY_OF_MONTH, 1);
            return new FullPowerPeriod(start, end.getTimeInMillis(), from + ".." + until);
        } catch (IllegalArgumentException e) {
            System.err.println("[QC45] Invalid " + FROM + "/" + UNTIL
                + " (expected two ordered yyyy-MM-dd dates), using weekly profile");
            return NONE;
        }
    }

    private static Calendar midnight(String date) {
        if (!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException();
        Calendar local = new GregorianCalendar(TimeZone.getTimeZone(LoadManager.OPERATING_TIME_ZONE), Locale.ROOT);
        local.clear();
        local.setLenient(false);
        local.set(Integer.parseInt(date.substring(0, 4)), Integer.parseInt(date.substring(5, 7)) - 1,
            Integer.parseInt(date.substring(8, 10)));
        return local;
    }
}
