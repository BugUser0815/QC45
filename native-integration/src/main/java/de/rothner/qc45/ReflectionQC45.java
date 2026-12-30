package de.rothner.qc45;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Reflection adapter around the live EVCSD objects. */
public final class ReflectionQC45 implements ChargingLimitIo, ChargingSessionIdentityIo, OcppBridgeClient.Station, Ocpp15BridgeServer.Station, OcppSessionLimit.Station {
    private static final long REMOTE_START_PENDING_GRACE_MS = 60000L;

    final SessionAccess sessionAccess = new SessionAccess();
    private final Class<?> centralClass;
    private final Class<?> configurationClass;
    private final Set<Integer> remoteConnectors = new HashSet<Integer>();
    private final Map<Integer,Long> remoteStartedAt = new HashMap<Integer,Long>();
    private final Map<Integer,String> remoteStartedTags = new HashMap<Integer,String>();
    private final Set<Integer> remoteSessionObserved = new HashSet<Integer>();
    private boolean ccsStartedByAutoCharge;

    public ReflectionQC45() throws Exception {
        this(Class.forName("pt.efacec.es.mobie.agent.statemachines.CentralModule"),
             Class.forName("pt.efacec.es.mobie.agent.Configuration"));
    }

    ReflectionQC45(Class<?> centralClass, Class<?> configurationClass) {
        this.centralClass = centralClass;
        this.configurationClass = configurationClass;
    }

    private Object central() throws Exception {
        Method m = centralClass.getMethod("getCurrentModule");
        Object cm = m.invoke(null);
        if (cm == null) throw new IllegalStateException("CentralModule unavailable");
        return cm;
    }

    private Object configuration() throws Exception {
        Object c = centralClass.getMethod("getConf").invoke(central());
        if (c == null) throw new IllegalStateException("Configuration unavailable");
        return c;
    }

    private Object[] satellites() throws Exception {
        Object[] sats = (Object[]) centralClass.getMethod("getSatellites").invoke(central());
        if (sats == null) throw new IllegalStateException("Satellites unavailable");
        return sats;
    }

    private Object satellite(int connector) throws Exception {
        Object[] sats = satellites();
        for (int i = 0; i < sats.length; i++) {
            Object sat = sats[i];
            if (sat == null) continue;
            int id = ((Number) sat.getClass().getMethod("getSatelliteId").invoke(sat)).intValue();
            if (id == connector) return sat;
        }
        throw new IllegalArgumentException("Connector unavailable: " + connector);
    }

    public int powerKw(int connector) throws Exception {
        Object sat = satellite(connector);
        return Math.max(0, ((Number) sat.getClass().getMethod("getCurrentPower").invoke(sat)).intValue());
    }

    public String sessionIdentity(int connector) throws Exception {
        Object sat = satellite(connector);
        Object transaction = sat.getClass().getMethod("getActiveTransaction").invoke(sat);
        return transactionIdentity(transaction);
    }

    static String transactionIdentity(Object transaction) throws Exception {
        if (transaction == null) return null;
        Object id = transaction.getClass().getMethod("getUniqueId").invoke(transaction);
        if (id == null) return null;
        String value = String.valueOf(id).trim();
        return value.length() == 0 || "0".equals(value) || "-1".equals(value) ? null : value;
    }

    public int limitKw(int connector) throws Exception {
        Object sat = satellite(connector);
        return Math.max(0, ((Number) sat.getClass().getMethod("getMaxPower").invoke(sat)).intValue());
    }

    public int dcVoltageV(int connector) throws Exception {
        int ccsVoltage = ccsModuleNumber(connector, "voltage", 0);
        if (ccsVoltage >= 100 && ccsVoltage <= 1000) return ccsVoltage;

        Object sat = satellite(connector);
        Object value = sat.getClass().getMethod("getCurrentVoltage").invoke(sat);
        if (!(value instanceof int[])) return 0;
        int[] volts = (int[]) value;
        if (volts == null) return 0;
        for (int i = 0; i < volts.length; i++) {
            int v = volts[i];
            if (v >= 100 && v <= 1000) return v;
        }
        return 0;
    }

    public String ccsModuleTelemetry(int connector) {
        try {
            Object sat = satellite(connector);
            Field infoField = findSingleField(sat.getClass(), "infoState");
            if (infoField == null) return "n/a";
            infoField.setAccessible(true);
            Object info = infoField.get(sat);
            if (info == null) return "n/a";

            int voltage = numberField(info, "voltage", 0);
            int current = numberField(info, "electricCurrent", 0);
            int power = numberField(info, "power", 0);
            int dtc = numberField(info, "quickChargeDTC", 0);
            boolean epo = booleanField(info, "epoPressed", false);

            return "voltage=" + voltage + "V,current=" + current + "A,power=" + power
                + "kW,dtc=" + dtc + ",epo=" + epo;
        } catch (Throwable e) {
            return "n/a(" + e.getClass().getSimpleName() + ")";
        }
    }

    private int ccsModuleNumber(int connector, String name, int fallback) {
        try {
            Object sat = satellite(connector);
            Field infoField = findSingleField(sat.getClass(), "infoState");
            if (infoField == null) return fallback;
            infoField.setAccessible(true);
            Object info = infoField.get(sat);
            if (info == null) return fallback;
            return numberField(info, name, fallback);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static int numberField(Object owner, String name, int fallback) throws Exception {
        Field f = findSingleField(owner.getClass(), name);
        if (f == null) return fallback;
        f.setAccessible(true);
        Object value = f.get(owner);
        return value instanceof Number ? ((Number)value).intValue() : fallback;
    }

    private static boolean booleanField(Object owner, String name, boolean fallback) throws Exception {
        Field f = findSingleField(owner.getClass(), name);
        if (f == null) return fallback;
        f.setAccessible(true);
        Object value = f.get(owner);
        return value instanceof Boolean && ((Boolean)value).booleanValue();
    }

    public int quickChargeMaxCurrentA(int connector) throws Exception {
        Object sat = satellite(connector);
        Field f = findField(sat.getClass(), "quickChargeMaxCurrent", "QuickChargeMaxCurrent");
        if (f == null) throw new NoSuchFieldException("quickChargeMaxCurrent");
        f.setAccessible(true);
        Object value = f.get(sat);
        return value instanceof Number ? ((Number)value).intValue() : 0;
    }

    public String ccsMessageStateCurrent(int connector) {
        try {
            Object sat = satellite(connector);
            String direct = findMessageStateCurrentInObject(sat, "Satellite");
            if (direct != null) return direct;

            Object cm = central();
            String centralValue = findMessageStateCurrentInObject(cm, "CentralModule");
            if (centralValue != null) return centralValue;

            String[] classNames = new String[] {
                "pt.efacec.es.mobie.agent.statemachines.MessageStateMachines",
                "pt.efacec.es.mobie.agent.MessageStateMachines"
            };
            for (int i = 0; i < classNames.length; i++) {
                try {
                    Class<?> type = Class.forName(classNames[i]);
                    Field current = findSingleField(type, "current");
                    if (current != null && Modifier.isStatic(current.getModifiers())) {
                        current.setAccessible(true);
                        Object value = current.get(null);
                        if (value instanceof Number) {
                            return classNames[i] + ".current=" + ((Number)value).intValue() + "A";
                        }
                        if (value != null) return classNames[i] + ".current=" + String.valueOf(value);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return "n/a";
    }

    private String findMessageStateCurrentInObject(Object owner, String ownerLabel) {
        if (owner == null) return null;
        Class<?> t = owner.getClass();
        while (t != null) {
            Field[] fields = t.getDeclaredFields();
            for (int i = 0; i < fields.length; i++) {
                Field f = fields[i];
                if (Modifier.isStatic(f.getModifiers())) continue;
                String fieldName = f.getName().toLowerCase(java.util.Locale.US);
                String typeName = f.getType().getName().toLowerCase(java.util.Locale.US);
                if (fieldName.indexOf("messagestate") < 0 && typeName.indexOf("messagestatemachines") < 0) continue;
                try {
                    f.setAccessible(true);
                    Object state = f.get(owner);
                    if (state == null) continue;
                    Field current = findSingleField(state.getClass(), "current");
                    if (current == null) continue;
                    current.setAccessible(true);
                    Object value = current.get(state);
                    if (value instanceof Number) {
                        return ownerLabel + "." + f.getName() + ".current=" + ((Number)value).intValue() + "A";
                    }
                    if (value != null) return ownerLabel + "." + f.getName() + ".current=" + String.valueOf(value);
                } catch (Throwable ignored) {}
            }
            t = t.getSuperclass();
        }
        return null;
    }

    private static Field findSingleField(Class<?> type, String name) {
        Class<?> t = type;
        while (t != null) {
            try { return t.getDeclaredField(name); }
            catch (NoSuchFieldException ignored) { t = t.getSuperclass(); }
        }
        return null;
    }

    /**
     * Push the already configured CCS V3 power limit immediately.
     *
     * Reverse engineering of the original EVCSD shows that QuickChargeSerializer
     * V3 serializes MessageStateMachines.maxPower directly into byte 2 of the
     * 0x63 START_CHARGE packet. SatelliteModule.sendCcsStart() copies
     * SatelliteModule.satelliteMaxPower into that field. Therefore the value must
     * remain the requested power in kW; no P/U conversion or temporary Ampere
     * substitution is valid for CCS V3.
     */
    public int refreshQuickChargeCurrentForPower(int connector, int targetKw) throws Exception {
        if (connector != 2) return 0;
        Object sat = satellite(connector);
        Class<?> satType = sat.getClass();
        boolean ccs = ((Boolean) satType.getMethod("isCCSCharge").invoke(sat)).booleanValue();
        if (!ccs) return 0;

        int effectiveKw = clamp(targetKw, 0, 50);
        satType.getMethod("setMaxPower", Integer.TYPE).invoke(sat, Integer.valueOf(effectiveKw));

        Object cm = central();
        boolean loggedIn = ((Boolean) centralClass.getMethod("isLoggedIn").invoke(cm)).booleanValue();
        boolean transactionActive = activeTransaction(connector) != null;
        boolean remoteSession = isRemoteSession(connector);
        boolean controlAuthorized = ccsControlAuthorized(
            effectiveKw, loggedIn, transactionActive, remoteSession);
        satType.getMethod("sendCcsStart", Boolean.TYPE).invoke(
            sat, Boolean.valueOf(controlAuthorized));

        int quickCurrent = 0;
        try { quickCurrent = quickChargeMaxCurrentA(connector); } catch (Throwable ignored) {}

        System.out.println("[QC45] CCS power target connector=" + connector
            + " ccsV3Byte2=" + effectiveKw + "kW"
            + " loggedIn=" + loggedIn
            + " transactionActive=" + transactionActive
            + " remoteSession=" + remoteSession
            + " controlAuthorized=" + controlAuthorized
            + " quickChargeMaxCurrent=" + quickCurrent + "A diagnostic-only"
            + " satelliteMaxPower=" + limitKw(connector) + "kW"
            + " actualPower=" + powerKw(connector) + "kW"
            + " ccsRx[" + ccsModuleTelemetry(connector) + "]");
        return quickCurrent;
    }

    static boolean ccsControlAuthorized(int targetKw, boolean loggedIn,
                                        boolean transactionActive,
                                        boolean remoteSession) {
        return targetKw > 0 && (loggedIn || transactionActive || remoteSession);
    }

    public long energyRaw(int connector) throws Exception {
        Object sat = satellite(connector);
        Object value = sat.getClass().getMethod("getEnergy").invoke(sat);
        return value instanceof Number ? ((Number) value).longValue() : 0L;
    }

    public String idTag(int connector) {
        try {
            Object sat = satellite(connector);
            try {
                Object value = sat.getClass().getMethod("getUser").invoke(sat);
                if (value != null) return String.valueOf(value).trim();
            } catch (NoSuchMethodException ignored) {}
            Class<?> t = sat.getClass();
            while (t != null) {
                try {
                    Field f = t.getDeclaredField("user");
                    f.setAccessible(true);
                    Object value = f.get(sat);
                    return value == null ? "" : String.valueOf(value).trim();
                } catch (NoSuchFieldException ignored) { t = t.getSuperclass(); }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    String sessionIdTag(int connector) throws Exception {
        Object sat = satellite(connector);
        Method active = findMethod(sat.getClass(), "getActiveTransaction");
        if (active == null) return idTag(connector);
        return transactionIdTag(active.invoke(sat));
    }

    static String transactionIdTag(Object transaction) throws Exception {
        if (transaction == null) return "";
        Method clientId = findMethod(transaction.getClass(), "getClientId");
        if (clientId == null) return "";
        Object value = clientId.invoke(transaction);
        return value instanceof String ? ((String) value).trim() : "";
    }

    public boolean remoteStarted() throws Exception {
        return ((Boolean) centralClass.getMethod("isRemoteStarted").invoke(central())).booleanValue();
    }

    public synchronized void setConnectorLimitKw(int connector, int kw) throws Exception {
        if (connector < 1 || connector > 3) throw new IllegalArgumentException("connector must be 1..3");
        kw = clamp(kw, 0, connector == 3 ? 43 : 50);

        Object cm = central();
        Object conf = centralClass.getMethod("getConf").invoke(cm);
        if (conf == null) throw new IllegalStateException("Configuration unavailable");
        Object target = satellite(connector);
        Class<?> satType = target.getClass();

        int oldTarget = ((Number) satType.getMethod("getMaxPower").invoke(target)).intValue();
        boolean ccs = ((Boolean) satType.getMethod("isCCSCharge").invoke(target)).booleanValue();

        if (connector != 3) {
            setGlobalMaxPowerOn(conf, kw);
        }

        satType.getMethod("setMaxPower", Integer.TYPE).invoke(target, Integer.valueOf(kw));

        // AcFixedPowerBridge is the only writer of the native Type2 pilot
        // limit. Its fixed path uses amperes, not this logical kW target.
        if (connector != 3) {
            bestEffortSetDcMaxPowerFixed(conf, kw);
        }

        boolean sentCcsStart = false;
        int quickCurrent = 0;
        if (ccs && connector == 2) {
            quickCurrent = refreshQuickChargeCurrentForPower(connector, kw);
            sentCcsStart = true;
        }

        System.out.println("[QC45] NativeLimit connector=" + connector
            + " requested=" + kw + "kW oldSatellite=" + oldTarget
            + " newSatellite=" + limitKw(connector)
            + " ccs=" + ccs + " sentCcsStart=" + sentCcsStart
            + " quickChargeMaxCurrent=" + quickCurrent + "A diagnostic-only"
            + " messageState=" + (ccs ? ccsMessageStateCurrent(connector) : "n/a")
            + (ccs ? " ccsRx[" + ccsModuleTelemetry(connector) + "]" : "")
            + " globalMaxPower=" + safeGlobalMaxPower()
            + " maxPowerAC=" + safeMaxPowerAC()
            + " dcFixed=" + safeDcFixed()
            + " acFixed=" + safeAcFixed());
    }

    /**
     * Store an authoritative start value directly on the satellite only.
     *
     * EVCSD copies SatelliteModule.satelliteMaxPower into the CCS V3
     * START_CHARGE message. Keeping that field at the grid-approved minimum
     * while idle prevents the firmware's 50 kW default from winning the race
     * before LoadManager can observe a new transaction. This method deliberately
     * does not touch Configuration and does not call sendCcsStart(): pre-arming
     * must never authorize a transaction by itself.
     */
    public synchronized void preArmConnectorLimitKw(int connector, int kw) throws Exception {
        if (connector < 1 || connector > 3) {
            throw new IllegalArgumentException("connector must be 1..3");
        }
        kw = clamp(kw, 0, connector == 3 ? 43 : 50);
        Object target = satellite(connector);
        Class<?> satType = target.getClass();
        int oldTarget = ((Number)satType.getMethod("getMaxPower").invoke(target)).intValue();
        satType.getMethod("setMaxPower", Integer.TYPE).invoke(target, Integer.valueOf(kw));
        if (oldTarget != kw) {
            System.out.println("[QC45] NativePreArm connector=" + connector
                + " requested=" + kw + "kW oldSatellite=" + oldTarget
                + " newSatellite=" + limitKw(connector)
                + " configurationUntouched=true startSent=false");
        }
    }

    public boolean sessionActive(int connector) throws Exception {
        Object sat = satellite(connector);
        Method transactionMethod = findMethod(sat.getClass(), "getActiveTransaction");
        if (transactionMethod != null) {
            try {
                Object tx = transactionMethod.invoke(sat);
                // A known transaction remains active even if its power getter
                // is broken. The guard must still be able to terminate it.
                if (tx != null) return true;
                return powerKw(connector) > 0;
            } catch (Throwable ignored) {
                // Fall back to the legacy evidence below only when the
                // authoritative transaction API itself cannot be observed.
            }
        }
        return sessionEvidence(false, false, powerKw(connector),
            idTag(connector).length() > 0 || hasSessionUser(sat));
    }

    /**
     * Some Type2 firmware exposes a pending local authorization only through
     * getSessionUser(). Use it solely when the transaction API is unavailable;
     * an observed null active transaction remains authoritative.
     */
    static boolean hasSessionUser(Object satellite) {
        if (satellite == null) return false;
        try {
            Method method = findMethod(satellite.getClass(), "getSessionUser");
            if (method == null) return false;
            Object value = method.invoke(satellite);
            return value != null && String.valueOf(value).trim().length() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean sessionEvidence(boolean transactionApiAvailable,
                                   boolean transactionActive, int powerKw,
                                   boolean legacyIdTagPresent) {
        if (transactionApiAvailable) return transactionActive || powerKw > 0;
        return powerKw > 0 || legacyIdTagPresent;
    }

    public boolean isCcsCharge(int connector) throws Exception {
        Object sat = satellite(connector);
        Object value = sat.getClass().getMethod("isCCSCharge").invoke(sat);
        return value instanceof Boolean && ((Boolean)value).booleanValue();
    }

    public boolean emergencyStopPressed() throws Exception {
        boolean observed = false;
        Throwable lastFailure = null;
        for (int connector = 1; connector <= 3; connector++) {
            try {
                Object sat = satellite(connector);
                Field infoField = findSingleField(sat.getClass(), "infoState");
                if (infoField == null) continue;
                infoField.setAccessible(true);
                Object info = infoField.get(sat);
                if (info == null || findSingleField(info.getClass(), "epoPressed") == null) continue;
                observed = true;
                if (booleanField(info, "epoPressed", false)) return true;
            } catch (Throwable e) {
                lastFailure = e;
            }
        }
        if (!observed) {
            if (lastFailure instanceof Exception) throw (Exception)lastFailure;
            throw new IllegalStateException("E-STOP state unavailable");
        }
        return false;
    }

    public synchronized boolean isRemoteSession(int connector) {
        Integer key = Integer.valueOf(connector);
        if (!remoteConnectors.contains(key)) return false;
        try {
            boolean active = sessionActive(connector);
            if (active) remoteSessionObserved.add(key);
            Long started = remoteStartedAt.get(key);
            long startedAt = started == null ? 0L : started.longValue();
            if (!shouldKeepRemoteMarker(active,
                    remoteSessionObserved.contains(key), startedAt,
                    System.currentTimeMillis())) {
                clearRemoteMarker(key);
                return false;
            }
        } catch (Throwable ignored) {
            // Keep the marker on an observation failure; clearing it could drop
            // authorization from a still-active remote session.
        }
        return true;
    }

    static boolean shouldKeepRemoteMarker(boolean active, boolean sessionObserved,
                                          long startedAt, long now) {
        if (active) return true;
        if (sessionObserved || startedAt <= 0L) return false;
        return now < startedAt || now - startedAt <= REMOTE_START_PENDING_GRACE_MS;
    }

    private void clearRemoteMarker(Integer key) {
        if (key.intValue() == 2) ccsStartedByAutoCharge = false;
        remoteConnectors.remove(key);
        remoteStartedAt.remove(key);
        remoteStartedTags.remove(key);
        remoteSessionObserved.remove(key);
    }

    /** Resolve a backend transaction after a bridge/JVM restart when possible. */
    public int connectorForTransactionId(int transactionId) {
        if (transactionId < 0) return 0;
        for (int connector = 1; connector <= 3; connector++) {
            try {
                Object tx = activeTransaction(connector);
                if (tx != null && transactionIdMatches(tx, transactionId)) return connector;
            } catch (Throwable ignored) {}
        }
        return 0;
    }

    /** Safe fallback only when exactly one connector currently has a session. */
    public int soleActiveConnector() {
        int found = 0;
        for (int connector = 1; connector <= 3; connector++) {
            try {
                if (!sessionActive(connector)) continue;
                if (found != 0) return 0;
                found = connector;
            } catch (Throwable ignored) {
                return 0;
            }
        }
        return found;
    }

    public int globalMaxPower() throws Exception {
        return ((Number) configurationClass.getMethod("getMaxPower").invoke(configuration())).intValue();
    }

    public int dcMaxPowerFixed() throws Exception {
        Object conf = configuration();
        try {
            return ((Number) configurationClass.getMethod("getDCMaxPowerFixed").invoke(conf)).intValue();
        } catch (NoSuchMethodException e) {
            Field f = findField(configurationClass, "DCMaxPowerFixed", "dcMaxPowerFixed");
            if (f == null) throw e;
            f.setAccessible(true);
            return ((Number) f.get(conf)).intValue();
        }
    }

    public int maxPowerAC() throws Exception {
        Object conf = configuration();
        try {
            return ((Number) configurationClass.getMethod("getMaxPowerAC").invoke(conf)).intValue();
        } catch (NoSuchMethodException e) {
            Field f = findField(configurationClass, "maxPowerAC", "MaxPowerAC");
            if (f == null) throw e;
            f.setAccessible(true);
            return ((Number) f.get(conf)).intValue();
        }
    }

    public int acMaxPowerFixed() throws Exception {
        Object conf = configuration();
        try {
            return ((Number) configurationClass.getMethod("getACMaxPowerFixed").invoke(conf)).intValue();
        } catch (NoSuchMethodException e) {
            Field f = findField(configurationClass, "ACMaxPowerFixed", "acMaxPowerFixed");
            if (f == null) throw e;
            f.setAccessible(true);
            return ((Number) f.get(conf)).intValue();
        }
    }

    private void setGlobalMaxPowerOn(Object conf, int kw) throws Exception {
        Field field = findField(configurationClass, "maxPower", "MaxPower");
        if (field == null) throw new NoSuchFieldException("maxPower");
        field.setAccessible(true);
        if (field.getType() == Integer.TYPE) field.setInt(conf, kw);
        else field.set(conf, Integer.valueOf(kw));
    }

    private void bestEffortSetDcMaxPowerFixed(Object conf, int kw) {
        try {
            try {
                configurationClass.getMethod("setDCMaxPowerFixed", Integer.TYPE).invoke(conf, Integer.valueOf(kw));
                return;
            } catch (NoSuchMethodException ignored) {}
            Field f = findField(configurationClass, "DCMaxPowerFixed", "dcMaxPowerFixed");
            if (f != null) setNumberField(f, conf, kw);
        } catch (Throwable e) {
            System.err.println("[QC45] NativeLimit optional DCMaxPowerFixed failed: " + e);
        }
    }

    private void bestEffortSetAcMaxPowerFixed(Object conf, int kw) {
        try {
            try {
                configurationClass.getMethod("setACMaxPowerFixed", Integer.TYPE).invoke(conf, Integer.valueOf(kw));
                return;
            } catch (NoSuchMethodException ignored) {}
            Field f = findField(configurationClass, "ACMaxPowerFixed", "acMaxPowerFixed");
            if (f != null) setNumberField(f, conf, kw);
        } catch (Throwable e) {
            System.err.println("[QC45] NativeLimit optional ACMaxPowerFixed failed: " + e);
        }
    }

    private static void setNumberField(Field f, Object target, int value) throws Exception {
        f.setAccessible(true);
        if (f.getType() == Integer.TYPE) f.setInt(target, value);
        else f.set(target, Integer.valueOf(value));
    }

    private String safeGlobalMaxPower() {
        try { return String.valueOf(globalMaxPower()); } catch (Throwable e) { return "n/a"; }
    }

    private String safeMaxPowerAC() {
        try { return String.valueOf(maxPowerAC()); } catch (Throwable e) { return "n/a"; }
    }

    private String safeDcFixed() {
        try { return String.valueOf(dcMaxPowerFixed()); } catch (Throwable e) { return "n/a"; }
    }

    private String safeAcFixed() {
        try { return String.valueOf(acMaxPowerFixed()); } catch (Throwable e) { return "n/a"; }
    }

    private static Field findField(Class<?> type, String name1, String name2) {
        Class<?> t = type;
        while (t != null) {
            try { return t.getDeclaredField(name1); } catch (NoSuchFieldException ignored) {}
            try { return t.getDeclaredField(name2); } catch (NoSuchFieldException ignored) {}
            t = t.getSuperclass();
        }
        return null;
    }

    volatile RestartGuard restartGuard;

    // Unlike diagnostic fallbacks, a restart requires positive evidence from
    // all three satellites. Never clamp a negative reading or ignore an error.
    boolean idleForRestart() throws Exception {
        Object cm = central();
        if (!Boolean.FALSE.equals(centralClass.getMethod("isRemoteStarted").invoke(cm))
                || !idleStatus(centralClass.getMethod("getStatus").invoke(cm))) return false;
        Object[] modules = (Object[]) centralClass.getMethod("getSatellites").invoke(cm);
        if (modules == null || modules.length != 3) return false;
        int seen = 0;
        for (Object sat : modules) {
            if (sat == null) return false;
            Class<?> type = sat.getClass();
            int id = ((Integer) type.getMethod("getSatelliteId").invoke(sat)).intValue();
            if (id < 1 || id > 3 || (seen & (1 << id)) != 0) return false;
            seen |= 1 << id;
            if (isRemoteSession(id) || sessionAccess.current(id) != null
                    || !idleStatus(type.getMethod("retrieveNormalStatus").invoke(sat))
                    || !Boolean.FALSE.equals(type.getMethod("isWaitingForCharge").invoke(sat))
                    || !Integer.valueOf(0).equals(type.getMethod("getCurrentPower").invoke(sat))
                    || type.getMethod("getActiveTransaction").invoke(sat) != null) return false;
            Object user = type.getMethod("getSessionUser").invoke(sat);
            if (user != null && !"".equals(user)) return false;
        }
        return seen == 14 && central() == cm && !remoteStarted();
    }

    private static boolean idleStatus(Object status) throws Exception {
        if (status == null) return false;
        Object value = status.getClass().getField("functional").get(status);
        return value instanceof Enum<?> && "IDLE".equals(((Enum<?>) value).name());
    }

    public void remoteStart(String idTag, int connector) throws Exception {
        guardedStart(idTag, connector, false);
    }

    void startAutoCharge(String idTag) throws Exception {
        guardedStart(idTag, 2, true);
    }

    private void guardedStart(String idTag, int connector, boolean autoCharge) throws Exception {
        RestartGuard guard = restartGuard;
        if (guard != null && !guard.beginStart()) throw new IllegalStateException("Restart in progress");
        try { startNative(idTag, connector, autoCharge); }
        finally { if (guard != null) guard.endActivity(); }
    }

    private void startNative(String idTag, int connector, boolean autoCharge) throws Exception {
        if (idTag == null || idTag.trim().length() == 0) throw new IllegalArgumentException("missing idTag");
        if (connector < 1 || connector > 3) throw new IllegalArgumentException("connector must be 1..3");
        idTag = idTag.trim();
        Object cm = central();
        Object listener = newNmsListener(cm);
        Method m = listener.getClass().getMethod("remoteStartCharge", String.class, String.class, Integer.TYPE);
        Object value = m.invoke(listener, "", idTag, Integer.valueOf(connector));
        boolean result = value instanceof Boolean && ((Boolean) value).booleanValue();
        boolean remote = remoteStarted();
        System.out.println("[QC45] Native RemoteStart connector=" + connector
            + " remoteStartCharge=" + result + " remoteStarted=" + remote);
        if (!result) throw new IllegalStateException("remoteStartCharge returned false");
        synchronized (this) {
            Integer key = Integer.valueOf(connector);
            remoteConnectors.add(key);
            remoteStartedAt.put(key, Long.valueOf(System.currentTimeMillis()));
            remoteStartedTags.put(key, idTag);
            if (connector == 2) ccsStartedByAutoCharge = autoCharge;
            remoteSessionObserved.remove(key);
        }
    }

    /** Abort only the remote start carrying this tag, including its pending native phase. */
    public synchronized void stopAutoChargeIfOwned(String expectedTag) throws Exception {
        if (!expectedTag.equals(remoteStartedTags.get(Integer.valueOf(2))) || !isRemoteSession(2)) return;
        String liveTag = idTag(2);
        if (liveTag.length() == 0 || expectedTag.equals(liveTag)) remoteStop(2);
    }

    public void remoteStop(int connector) throws Exception {
        abortSession(connector, -1, null, 0L, null);
    }

    public void stopExpiredSession(int connector, int transactionId, String localId, long startedAt) throws Exception {
        if (transactionId < 0) throw new IllegalArgumentException("Invalid timed stop transaction");
        abortSession(connector, transactionId, localId, startedAt, null);
    }

    SessionAccess.Entry liveCcsSession() throws Exception {
        return sessionAccess.matched(2, activeTransaction(2));
    }

    private synchronized boolean autoChargeMatches(SessionAccess.Entry expected, Object tx) throws Exception {
        return ccsStartedByAutoCharge && expected != null && expected.connector == 2
            && expected.method == SessionAccess.AUTOCHARGE
            && expected.idTag.equals(remoteStartedTags.get(Integer.valueOf(2)))
            && isCcsCharge(2) && isRemoteSession(2)
            && expected.idTag.equals(transactionIdTag(tx))
            && sessionAccess.matched(2, tx) == expected;
    }

    boolean canStopAutoCharge(SessionAccess.Entry expected) throws Exception {
        return autoChargeMatches(expected, activeTransaction(2));
    }

    void stopConfirmedAutoCharge(SessionAccess.Entry expected) throws Exception {
        abortSession(2, expected.tx, expected.localId, expected.startedAt, expected);
    }

    // Only the native session observed at start or a matching live OCPP ID
    // can authorize an automatic stop. A connector mapping alone can be stale.
    static String timedStopTarget(Object tx, int transactionId, String localId) throws Exception {
        return timedStopTarget(tx, transactionId, localId, 0L);
    }

    static String timedStopTarget(Object tx, int transactionId, String localId, long startedAt) throws Exception {
        String identity = transactionIdentity(tx);
        if (identity == null || transactionId < 0) return null;
        // EVCSD replaces the provisional uniqueId with the decimal OCPP ID
        // after StartTransaction. The matching start instant and report flag
        // distinguish that change from a new car on the very same connector.
        String expected = String.valueOf(transactionId);
        boolean reported = false;
        if (startedAt > 0 && expected.equals(identity)) {
            Method flag = findMethod(tx.getClass(), "getStartReported");
            if (flag != null) {
                Method start = findMethod(tx.getClass(), "getStartTime");
                Object time = start == null ? null : start.invoke(tx);
                if (!"1".equals(String.valueOf(flag.invoke(tx)))
                        || !(time instanceof java.util.Calendar)
                        || ((java.util.Calendar)time).getTimeInMillis() != startedAt) return null;
                reported = true;
            }
        }
        if (!reported && localId != null && !localId.equals(identity)) return null;
        boolean backendMatched = false;
        String[] names = {"getCentralSystemTransactionId", "getNmsTransactionId"};
        for (String name : names) {
            Method method = findMethod(tx.getClass(), name);
            if (method == null) continue;
            Object value = method.invoke(tx);
            if (value == null || "-1".equals(value.toString().trim())) continue;
            if (!expected.equals(value.toString().trim())) return null;
            backendMatched = true;
        }
        if (reported || backendMatched || localId != null) return identity;
        Method fallback = findMethod(tx.getClass(), "getTransactionId");
        if (fallback == null) return null;
        String live = String.valueOf(fallback.invoke(tx)).trim();
        return String.valueOf(transactionId).equals(live) ? identity : null;
    }

    private void abortSession(int connector, int transactionId, String localId, long startedAt,
                              SessionAccess.Entry autoCharge) throws Exception {
        if (connector < 1 || connector > 3) throw new IllegalArgumentException("connector must be 1..3");
        Object cm = central();
        Object target = satellite(connector);
        Object listener = newNmsListener(cm);
        Object satInfo = target.getClass().getMethod("getSatelliteInfoDB").invoke(target);
        if (satInfo == null) throw new IllegalStateException("SatelliteInfoDB unavailable");
        String satelliteUniqueId = String.valueOf(satInfo.getClass().getMethod("getStationId").invoke(satInfo));
        String transactionUniqueId = "";
        Object tx = target.getClass().getMethod("getActiveTransaction").invoke(target);
        if (transactionId >= 0) {
            transactionUniqueId = timedStopTarget(tx, transactionId, localId, startedAt);
            if (transactionUniqueId == null) {
                throw new IllegalStateException("Live transaction does not match the requested session");
            }
        } else if (tx != null) {
            Object txId = tx.getClass().getMethod("getUniqueId").invoke(tx);
            if (txId != null) transactionUniqueId = String.valueOf(txId);
        }
        Method abort = listener.getClass().getMethod("abortCharge", String.class, String.class, String.class);
        if (autoCharge != null) {
            Object latest = activeTransaction(2);
            if (!autoChargeMatches(autoCharge, latest)
                    || !transactionUniqueId.equals(transactionIdentity(latest)))
                throw new IllegalStateException("AutoCharge session changed before stop");
        }
        Object value = abort.invoke(listener, satelliteUniqueId, transactionUniqueId, "");
        boolean result = value instanceof Boolean && ((Boolean) value).booleanValue();
        if (!result) throw new IllegalStateException("abortCharge returned false");
        synchronized (this) { clearRemoteMarker(Integer.valueOf(connector)); }
        boolean anyRemote = hasAnyRemoteSession();
        if (!anyRemote) setRemoteStartedFalse(cm);
        boolean remote = remoteStarted();
        System.out.println("[QC45] Native RemoteStop connector=" + connector
            + " satelliteUniqueId=" + satelliteUniqueId + " transactionUniqueId=" + transactionUniqueId
            + " abortCharge=" + result + " remoteStarted=" + remote);
    }

    private boolean hasAnyRemoteSession() {
        for (int connector = 1; connector <= 3; connector++) {
            if (isRemoteSession(connector)) return true;
        }
        return false;
    }

    private Object newNmsListener(Object cm) throws Exception {
        Class<?> nmsClass = Class.forName("pt.efacec.es.mobie.agent.nms.NmsListenerImpl");
        Constructor<?>[] constructors = nmsClass.getDeclaredConstructors();
        for (int i = 0; i < constructors.length; i++) {
            Constructor<?> c = constructors[i];
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 1 && p[0].isAssignableFrom(cm.getClass())) {
                c.setAccessible(true);
                return c.newInstance(cm);
            }
        }
        throw new IllegalStateException("NmsListenerImpl(CentralModule) constructor not found");
    }

    private void setRemoteStartedFalse(Object cm) throws Exception {
        try {
            centralClass.getMethod("setRemoteStarted", Boolean.TYPE).invoke(cm, Boolean.FALSE);
            return;
        } catch (NoSuchMethodException ignored) {}
        Class<?> t = cm.getClass();
        while (t != null) {
            try {
                Field f = t.getDeclaredField("remoteStarted");
                f.setAccessible(true);
                if (f.getType() == Boolean.TYPE) f.setBoolean(cm, false);
                else f.set(cm, Boolean.FALSE);
                return;
            } catch (NoSuchFieldException ignored) { t = t.getSuperclass(); }
        }
        throw new IllegalStateException("Unable to clear remoteStarted");
    }

    private Object activeTransaction(int connector) throws Exception {
        Object sat = satellite(connector);
        Method method = findMethod(sat.getClass(), "getActiveTransaction");
        return method == null ? null : method.invoke(sat);
    }

    private static boolean transactionIdMatches(Object tx, int expected) {
        String[] methods = new String[] {
            "getTransactionId", "getCentralSystemTransactionId",
            "getNmsTransactionId", "getId", "getUniqueId"
        };
        for (int i = 0; i < methods.length; i++) {
            try {
                Method method = findMethod(tx.getClass(), methods[i]);
                if (method == null || method.getParameterTypes().length != 0) continue;
                Integer value = integerValue(method.invoke(tx));
                if (value != null && value.intValue() == expected) return true;
            } catch (Throwable ignored) {}
        }

        Class<?> type = tx.getClass();
        while (type != null) {
            Field[] fields = type.getDeclaredFields();
            for (int i = 0; i < fields.length; i++) {
                Field field = fields[i];
                String name = field.getName().toLowerCase(java.util.Locale.US);
                if (name.indexOf("id") < 0
                        || (name.indexOf("transaction") < 0 && name.indexOf("unique") < 0)) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Integer value = integerValue(field.get(tx));
                    if (value != null && value.intValue() == expected) return true;
                } catch (Throwable ignored) {}
            }
            type = type.getSuperclass();
        }
        return false;
    }

    private static Integer integerValue(Object value) {
        if (value instanceof Number) return Integer.valueOf(((Number)value).intValue());
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        if (text.length() == 0) return null;
        try { return Integer.valueOf(Integer.parseInt(text)); }
        catch (NumberFormatException ignored) { return null; }
    }

    private static Method findMethod(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                Method method = current.getDeclaredMethod(name);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
