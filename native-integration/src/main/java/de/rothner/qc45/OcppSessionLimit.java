package de.rothner.qc45;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import javax.xml.datatype.DatatypeConstants;
import javax.xml.datatype.DatatypeFactory;
import javax.xml.datatype.XMLGregorianCalendar;

/** One deadline per connector, independent of charging power and upstream connectivity. */
final class OcppSessionLimit extends Thread {
    interface Station {
        String sessionIdentity(int connector) throws Exception;
        void stopExpiredSession(int connector, int transactionId, String localId, long startedAt) throws Exception;
    }

    private static final long FOUR_HOURS = 14400000L;
    private static final class Session {
        final int tx;
        final long start;
        final String localId;
        long nextAttempt;
        int attempts;

        Session(int tx, long start, String localId) {
            this.tx = tx;
            this.start = start;
            this.localId = localId;
        }
    }

    private final Station station;
    private final File file;
    private final Session[] sessions = new Session[4];
    private volatile boolean running = true;

    static OcppSessionLimit configured(Station station, File transactionMap) {
        File config = new File(transactionMap.getParentFile(), "qc45-session-limit.properties");
        if (!config.isFile()) return null;
        Properties p = new Properties();
        try (FileInputStream in = new FileInputStream(config)) {
            p.load(in);
            if (Boolean.parseBoolean(p.getProperty("ocpp.stopAfter4h", "false").trim())) {
                return new OcppSessionLimit(station, new File(transactionMap.getPath() + ".limits"));
            }
        } catch (Exception e) {
            System.err.println("[QC45] Session limit disabled, cannot read configuration: " + e);
        }
        return null;
    }

    OcppSessionLimit(Station station, File file) {
        super("qc45-ocpp-session-limit");
        this.station = station;
        this.file = file;
        setDaemon(true);
        restore();
    }

    String identity(int connector) {
        try { return station.sessionIdentity(connector); }
        catch (Exception e) { return null; }
    }

    static long startTime(String timestamp, long received) {
        try {
            XMLGregorianCalendar value = DatatypeFactory.newInstance()
                .newXMLGregorianCalendar(timestamp.trim());
            if (value.getTimezone() != DatatypeConstants.FIELD_UNDEFINED
                    && DatatypeConstants.DATETIME.equals(value.getXMLSchemaType())) {
                long time = value.toGregorianCalendar().getTimeInMillis();
                if (time > 0 && time <= received) return time;
            }
        } catch (Exception ignored) {}
        return received;
    }

    void started(int connector, int tx, String timestamp, long received, String localId) {
        started(connector, tx, startTime(timestamp, received), localId);
    }

    synchronized void started(int connector, int tx, long start, String localId) {
        if (connector < 1 || connector > 3 || tx < 0) return;
        Session old = sessions[connector];
        if (old != null) {
            // A duplicate or delayed SOAP response must not move a newer deadline.
            if (old.tx == tx || start < old.start) return;
        }
        sessions[connector] = new Session(tx, start, localId);
        save();
    }

    synchronized void ended(int tx) {
        for (int c = 1; c <= 3; c++) {
            if (sessions[c] != null && sessions[c].tx == tx) {
                sessions[c] = null;
                save();
                return;
            }
        }
    }

    public void run() {
        while (running) {
            check(System.currentTimeMillis());
            try { Thread.sleep(1000L); } catch (InterruptedException ignored) {}
        }
    }

    void shutdown() {
        running = false;
        interrupt();
    }

    void check(long now) {
        for (int c = 1; c <= 3 && running; c++) {
            Session s;
            synchronized (this) {
                s = sessions[c];
                if (s == null || now - s.start < FOUR_HOURS || now < s.nextAttempt) continue;
                if (s.attempts >= 3) {
                    if (s.attempts == 3) {
                        s.attempts++;
                        System.err.println("[QC45] No StopTransaction after four-hour limit on connector " + c);
                    }
                    continue;
                }
                s.attempts++;
                s.nextAttempt = now + 30000L;
            }
            // Native abort can cause an immediate SOAP callback. Do not hold
            // the session lock while EVCSD rechecks and stops this transaction.
            try {
                station.stopExpiredSession(c, s.tx, s.localId, s.start);
                System.out.println("[QC45] Four-hour stop requested on connector " + c);
            } catch (Exception e) {
                System.err.println("[QC45] Four-hour stop unconfirmed on connector " + c + ": " + e);
            }
        }
    }

    // Keep deadlines separate so old bridge versions can still read their
    // transaction map. Never store an RFID tag or synthesize a meter reading.
    private void save() {
        Properties p = new Properties();
        for (int c = 1; c <= 3; c++) {
            Session s = sessions[c];
            if (s == null) continue;
            p.setProperty(c + ".tx", String.valueOf(s.tx));
            p.setProperty(c + ".start", String.valueOf(s.start));
            if (s.localId != null) p.setProperty(c + ".local", s.localId);
        }
        try {
            File temp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                p.store(out, "QC45 session starts");
            }
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            System.err.println("[QC45] Could not persist session deadlines: " + e);
        }
    }

    private void restore() {
        if (!file.isFile()) return;
        Properties p = new Properties();
        try (FileInputStream in = new FileInputStream(file)) {
            p.load(in);
        } catch (Exception e) {
            System.err.println("[QC45] Could not restore session deadlines: " + e);
            return;
        }
        for (int c = 1; c <= 3; c++) {
            if (!p.containsKey(c + ".tx")) continue;
            try {
                int tx = Integer.parseInt(p.getProperty(c + ".tx"));
                long start = Long.parseLong(p.getProperty(c + ".start"));
                if (tx >= 0 && start > 0) {
                    sessions[c] = new Session(tx, start, p.getProperty(c + ".local"));
                }
            } catch (NumberFormatException e) {
                System.err.println("[QC45] Invalid session deadline on connector " + c);
            }
        }
    }
}
