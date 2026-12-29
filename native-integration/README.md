# QC45 native integration

## Release status

**QC45 Integration Version 2.0** was released on 2 October 2026.

Reference runtime commit before documentation-only follow-up commits:

```text
2487b7b1ea5b21338b6394f12199b1cf0a377020
```

See [`../RELEASE-2.0.md`](../RELEASE-2.0.md) for the release record.

## Purpose

This project adds a native Java extension to the EFACEC QC45 EVCSD/Tomcat JVM. It consolidates OCPP bridging, Modbus/evcc integration, DC load management, grid failback, telemetry and diagnostics inside the existing station process.

Version 2.0 deliberately separates DC control from Type 2 AC operation:

- **DC (CCS / CHAdeMO): actively controlled by the SGS integration.**
- **Type 2 AC: controlled by the original QC45 firmware with a fixed AC22 maximum; SGS is read-only for AC control and only provides telemetry/diagnostics.**

## Architecture

```text
ChargePoint
   ^
   | OCPP
   |
qc45-integration.jar
   |-- ReflectionQC45      -> live EVCSD objects
   |-- OcppBridgeClient    -> OCPP 1.6 backend
   |-- Ocpp15BridgeServer  -> local OCPP 1.5 SOAP translation
   |-- ModbusServer        -> evcc/UI interface
   |-- KsemClient          -> grid measurements
   |-- LoadManager         -> DC power allocation
   |-- GridFailback        -> DC grid protection
   |-- ChargingLimitGuard  -> DC limit supervision
   |-- AcPowerTelemetry    -> read-only Type 2 telemetry
   `-- SafetyDiagnostics   -> station diagnostics

Type 2 AC control path:
QC45 firmware -> fixed AC22 maximum -> vehicle
                |
                +-> telemetry -> integration -> UI / Modbus / evcc / logs
```

## Type 2 AC in Version 2.0

The station is operated with an original QC45 AC setting of **AC22 / 22 kW maximum**.

The SGS integration does **not**:

- write Type 2 power limits,
- dynamically control the Type 2 pilot current,
- use KSEM headroom to change AC power,
- use evcc requests to change AC power,
- re-enable the experimental native AC load-balancing paths.

The integration still reads session state, actual power and energy for display and diagnostics.

A production acceptance test on 2 October 2026 with a Tesla Model Y showed approximately **11 kW actual Type 2 power** consistently on both the QC45 display and evcc while charging remained stable. This confirms that the telemetry represents the vehicle's actual draw instead of merely showing the configured 22 kW ceiling.

See [`../wiki/Type2-AC-Leistungsbegrenzung.md`](../wiki/Type2-AC-Leistungsbegrenzung.md).

## DC control in Version 2.0

DC remains actively managed by the integration. The released system includes:

- KSEM grid measurements,
- direct KSEM-based DC allocation,
- dynamic DC pre-arm,
- 5 kW Notladen/fallback,
- grid failback and hard-trip protection,
- CCS and CHAdeMO telemetry,
- Modbus/evcc integration,
- OCPP backend integration.

The Type 2 read-only decision does not disable or weaken the DC control path.

### Network failure during an authorized DC charge

A failed KSEM read immediately limits DC to physical 5 kW Notladen. If evcc
also stops refreshing its budget for 30 seconds, the budget drops to 5 kW
instead of terminating the ongoing charge. The independent guard permits this
continuation only for the same native transaction it previously observed with
a valid positive evcc budget. It forgets that permission when the session ends;
a replacement transaction cannot inherit it, even if no idle poll was seen.
No continuation permission survives a JVM restart.

Five valid KSEM reads qualify recovery. Normal ramping additionally requires a
fresh positive evcc budget; recovery cannot restore a stale higher limit. A
budget refresh received while a KSEM read is in progress is checked against
time sampled under the coordinator lock, avoiding a false expired-permit drop.

An explicit zero budget, a manual/backend stop, an actual limit-enforcement
failure, emergency stop and grid hard-trip protection remain effective.
AutoCharge still requires fresh backend authorization for every new vehicle
connection, and an unconfirmed/rejected backend transaction is still aborted.
Communication loss after transaction confirmation uses the existing native
transaction lifecycle; final reporting must be verified when the backend returns.

## Modbus TCP

The integration exposes station and connector telemetry to evcc and the local charging screen. The exact register map remains defined in `ModbusServer` and its tests.

Operational rule for Version 2.0:

- DC control registers may influence DC charging power.
- AC values are telemetry/diagnostic values and must not be interpreted as an SGS-controlled physical Type 2 limit.

Access is restricted through `modbus.allowedClients`; loopback remains permitted.

## Build

```bash
cd native-integration
mvn clean package
```

The existing Maven artifact name may still contain an older internal package version. The operational release designation **Version 2.0** refers to the released integrated system and Git state, not the Maven filename.

The project uses the Eclipse compiler under OpenJDK 21 to emit Java 7 bytecode and is designed for the original QC45 Tomcat/EVCSD runtime.

## Install on QC45

Back up the existing EVCSD installation before changing the station.

For repeatable deployments use:

```text
deploy/qc45-integration
```

The deployment path builds and tests the JAR. Installation and a full system
restart require a current idle grant from the running integration. See the
[restart setup](../deploy/qc45-integration/NEUSTART.md) before upgrading an
older installation. The same guard covers OCPP Reset, the two Pi commands
for station and CCS, the lag monitor and rollback. Active or suspended
transactions, ongoing authorizations and incomplete readings veto a restart.

Typical persistent integration log:

```text
/home/mobie/evcsd/qc45-integration.log
```

The log rotates **while the integration is running**, before the active file
exceeds 10 MiB. It keeps up to seven backups (`.1` newest through `.7`
oldest), for a maximum of 80 MiB including the active file. If usable
space at rotation is below 74 MiB or unknown, rotation retains at most
three backups (40 MiB total). The time covered depends on logging volume.
No cron job, reboot, or configuration change is needed for ongoing rotation.

On startup, oversized files left by older versions are reduced in place to
their newest 10 MiB before rotation. This also reclaims space when the card
is already full without creating a large temporary copy. Rotation closes and
reopens the active file, so space is not retained by a deleted open log.
When following the active filename across rotations, use `tail -F`.

## Fleet AutoCharge

Optional CCS AutoCharge uses the observed EVCCID directly as the OCPP idTag
(12 uppercase hex digits, no prefix or separators). Vehicle enrollment and
authorization are handled by the backend. There is no local mapping or vehicle
list. Every attempt requires fresh OCPP authorization; native EVCSD
continues to own StartTransaction, MeterValues and StopTransaction. The feature
is disabled by default and requires a separate passive observer on EVAcharge SE.
See [setup and live acceptance steps](../controller/autocharge/README.md).

## OCPP behavior

The native bridge supports the station functions required by the current installation, including:

- BootNotification,
- Heartbeat,
- StatusNotification,
- StartTransaction,
- StopTransaction,
- MeterValues,
- RemoteStartTransaction,
- RemoteStopTransaction,
- reconnect handling,
- backend authentication/TLS as configured.

Active transaction mappings are persisted so remote-stop handling survives JVM/webapp restarts.

## Safety and operating rules

### DC

DC power increases are subject to the current grid-safe allocation and protection logic. The 5 kW Notladen/fallback remains the defined degraded operating floor where applicable. Hard-trip behavior remains independent of normal ramp control.

### Type 2 AC

The SGS integration must not be considered a Type 2 grid-protection actuator in Version 2.0. AC22 can consume roughly 32 A per phase at full three-phase output, leaving little margin on a 35 A upstream SLS. Parallel AC/DC operation therefore has to be assessed against the actual installation and battery/grid architecture.

Do not re-enable historical `AcFixedPowerBridge`, `AcPowerLimitTransport` or similar experimental AC limit paths as part of an unrelated change. Any renewed active AC-control work requires a separate test branch and real vehicle validation before release.

## Release workflow

Development and real-station validation take place on `native-integration`. A tested release can then be fast-forwarded to `main`.

Version 2.0 was promoted this way: the pre-release branch was 162 commits ahead of the old `main`, zero commits behind, and `main` was fast-forwarded without force-push.

## Further documentation

- [`../RELEASE-2.0.md`](../RELEASE-2.0.md)
- [`../wiki/Native-Integration.md`](../wiki/Native-Integration.md)
- [`../wiki/Type2-AC-Leistungsbegrenzung.md`](../wiki/Type2-AC-Leistungsbegrenzung.md)
- [`../wiki/Modbus-TCP.md`](../wiki/Modbus-TCP.md)
- [`../wiki/OCPP-Bridge.md`](../wiki/OCPP-Bridge.md)

## DC-Anrampung und stabiler Grenzbetrieb

Nach einer ausdrücklichen evcc-Freigabe startet der QC45-DC-Ausgang (CHAdeMO
oder CCS) bei 5 kW. `loadmanager.rampUpKwPerLoop` begrenzt die Erhöhung
pro Regelschritt. Im Normalbetrieb muss der kleinere von zwei aufeinanderfolgenden
Leistungswerten innerhalb von 1 kW um die Vorgabe liegen.
Das gilt auch nach einer Reduzierung. Nahe dem Zielstrom werden
die Schritte zusätzlich anhand des verfügbaren Stromabstands verkleinert.

Bei einer bestätigten CCS-Sitzung kann die Regelung vor dem ersten Stromfluss
auf bis zu `loadmanager.ccsStartMaxKw` (Standard 10 kW) erhöhen.
Die höchste KSEM-Phase und evcc begrenzen das Ziel. Bei einer Schrittweite
von 1 kW sind dafür bis zu fünf Regelschritte nötig. Die Frist von 15 Sekunden
beginnt mit der ersten Erhöhung und gilt für den gesamten Versuch. Ohne zwei
passende Rückmeldungen nimmt die Regelung die Erhöhung zurück. Der Wert 5
deaktiviert die Startrampe bei 0 A.

Falls diese Anhebung ausblieb, ist bei konstantem Strom und 2,5 bis unter
4 kW weiterhin ein einmaliger Versuch mit 6 kW für fünf Sekunden möglich.
Die [Bedingungen und Diagnose](../wiki/LoadManager.md#ccs-start-vor-dem-ersten-stromfluss)
beschreiben beide Fälle und die Prüfung der Netzreserve.

Der wirksame Stromsollwert ist das Minimum aus dem Zeitprofil,
`loadmanager.targetA` und der Freigabegrenze. Tagsüber (Mo–Fr 06:30–18:00 Uhr
Europe/Berlin) gilt `loadmanager.daytimeTargetA`, standardmäßig 25 A. Die
Freigabegrenze ist das Minimum aus `sls.nominalA`, `loadmanager.gridLimitA`
und bei aktivem Failback dessen Reduktionsschwelle. 34 A Ziel und 1,5 A
Hysterese ergeben abends ein **34-A-Ziel mit 32,5–35,5-A-Haltebereich**.

Mit `loadmanager.fullPowerFrom` und `loadmanager.fullPowerUntil` lässt sich
das Wochenendprofil für einen [einmaligen Zeitraum](../wiki/Konfiguration-und-Betrieb.md#zeitraum-mit-wochenendprofil)
auch werktags nutzen. Die lokale Konfiguration hat Vorrang vor der
[mitgelieferten Einstellung](src/main/resources/de/rothner/qc45/loadmanager-period.properties).

Der Haltebereich beträgt ±`min(loadmanager.hysteresisA, 5 % des Sollwerts)`
und verhindert wiederholte 1-kW-Korrekturen durch kleine Messschwankungen.
Bereits freigegebene, noch nicht abgerufene DC-Leistung wird mit konservativen
0,60 kW je zusätzlichem Netzampere reserviert. Neue Erhöhungen müssen unter
dem Sollwert selbst bleiben; der Haltebereich dient nur bestehenden Vorgaben.
Reduktionen werden aus der beobachteten Leistung berechnet, damit eine noch
nicht umgesetzte Reduktion nicht in jedem Zyklus erneut abgezogen wird.

Reduzierungen, Stopp, KSEM-Ausfall sowie evcc-Freigabeentzug umgehen die
Aufwärtsrampe. Der separate GridFailback reduziert bei seinen konfigurierten
Schwellen proportional, mit einer Sekunde Reaktionszeit zwischen Reduktionen.
Nach Erholung setzt die Regelung bei der aktuellen Leistung fort. Ein
thermisches I²-Modell mit Abkühlung je Phase und die Instant-Schwelle bleiben
als Hard-Trip-Pfade aktiv. Die DC-Ausgänge werden
im Ruhezustand höchstens mit dem physischen 5-kW-Notlade-Schutzwert
vorgeladen, nicht mit dem verfügbaren KSEM-Maximum.

Der physische 5-kW-Schutzwert ist kein sicheres Aus. Für aktive DC-Sitzungen
ohne gültige evcc-Freigabe ist weiterhin der separate RemoteStop-Wächter
zuständig. Die Parametrierung muss vor öffentlichem Ladebetrieb im
realen CHAdeMO- und CCS-Ladetest überprüft werden.

`sls.nominalA` (Standard 35 A) skaliert die E-Überwachung und die magnetische
Grenze `5 × In`; bei E50 also auf 250 A. Explizite Ziel-/Schutzwerte bleiben
wirksam und werden nicht automatisch angehoben. Das thermische Modell ist eine
zusätzliche Software-Schutzstrategie, keine exakte Hager-Kennlinie. Details,
Herstellerquellen und ein 50-A-Beispiel stehen unter
[`Grid-Failback`](../wiki/Grid-Failback.md) und
[`Konfiguration und Betrieb`](../wiki/Konfiguration-und-Betrieb.md).
