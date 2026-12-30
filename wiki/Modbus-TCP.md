# Modbus TCP

`ModbusServer.java` stellt die QC45 als **Multi-Client-Modbus/TCP-Server** bereit. Standardport ist `1502`.

> [!NOTE]
> Der Server läuft **im EVCSD/Tomcat-Prozess**. Er liest keine zweite Datenquelle, sondern verwendet die bereits vorhandenen EVCSD-Liveobjekte über `ReflectionQC45`.

## Unterstützte Funktionen

- FC03 – Read Holding Registers
- FC04 – Read Input Registers (gleiche Registerabbildung)
- FC06 – Write Single Register
- FC16 – Write Multiple Registers
- FC65 – AutoCharge-Bedienung nur lokal auf der Säule

Nur Register **110 und 111** sind beschreibbar. Alle anderen Schreibversuche liefern Modbus Exception `02`.

## Lokale AutoCharge-Bedienung

Die UI verwendet auf `127.0.0.1:1502` zusätzlich die herstellerspezifische
Funktion 65, Version 1, Unit 1. Beide Socket-Adressen müssen Loopback-Adressen
sein. Für LAN-Clients bleibt die Funktion gesperrt. Die Schreibregister für
evcc und die Sicherheitsdiagnose auf Port 1503 bleiben unverändert.

Die UI fragt bei aktiver CCS-Ladung ein sitzungsgebundenes Zufallsticket ab.
Nur die bestätigte, von AutoCharge selbst gestartete Transaktion an Anschluss
2 erhält eines. Nach mehr als 2,5 Sekunden ohne Aktualisierung, bei einer
anderen Sitzung oder nach Verwendung verfällt es. Die Bestätigung enthält
keine vom Client wählbare Anschlussnummer oder Fahrzeugkennung. Die Integration
prüft erneut, ob sie genau die aktive Transaktion selbst per AutoCharge
gestartet hat. Erst dann ruft sie das native `abortCharge` mit der passenden Transaktionskennung auf. Die Säule
meldet das tatsächliche Ende mit `StopTransaction`. Der lokale Rechner ist
die Vertrauensgrenze. Andere lokale Prozesse mit Zugriff auf diesen Port
können die Bedienfunktion ebenfalls aufrufen.

## Registerübersicht

| Register | R/W | Bedeutung | Einheit |
|---:|:---:|---|---|
| 0 | R | Gesamtleistung Station | kW |
| 1 | R | Connector 1 / CHAdeMO Leistung | kW |
| 2 | R | Connector 2 / CCS Leistung | kW |
| 3 | R | Connector 3 / Type2 Leistung | kW |
| 4 | R | aktiver DC-Connector (`0/1/2`) | – |
| 10 | R | Limit Connector 1 | kW |
| 11 | R | Limit Connector 2 | kW |
| 12 | R | Limit Connector 3 | kW |
| 20 | R | Session Connector 1 aktiv | 0/1 |
| 21 | R | Session Connector 2 aktiv | 0/1 |
| 22 | R | Session Connector 3 aktiv | 0/1 |
| 30 | R | `remoteStarted` | 0/1 |
| 40 | R | `Configuration.maxPower` | kW |
| 41 | R | `Configuration.maxPowerAC` (native Type2-Pilotstrom; aktiver Grenzwert steht in `ACMaxPowerFixed`) | A |
| 50–51 | R | Energie Connector 1, U32 high/low | Wh |
| 52–53 | R | Energie Connector 2, U32 high/low | Wh |
| 54–55 | R | Energie Connector 3, U32 high/low | Wh |
| 60 | R | Gesamtstatus: 0 idle, 1 Session, 2 Charging | – |
| 100 | R | Leistung aktiver DC-Ausgang | kW |
| 101 | R | Type2-Leistung | kW |
| **110** | **R/W** | **dauerhafte evcc-DC-Obergrenze** | **kW** |
| **111** | **R/W** | **dauerhafte evcc-AC-Obergrenze** | **kW** |
| 120 | R | Live-DC-Leistung für Lademonitor | kW |
| 121 | R | logisches DC-Soll für Lademonitor (`0` bei physischem 5-kW-Notladen) | kW |
| 122 | R | DC-Fahrzeug-SoC wie in Register 134 | % |
| 123 | R | Ladezeit | s |
| 124–125 | R | Sessionenergie U32 high/low | Wh |
| 126 | R | AC/DC-UI-Schema-Version (`1`) | – |
| 127 | R | AC/DC-Session-, Leistungs- und Schutzflags | Bitfeld |
| 128 | R | aktiver DC-Connector (`0/1/2`) | – |
| 129 | R | DC-Istleistung | kW |
| 130 | R | evcc-DC-Anforderung | kW |
| 131 | R | LoadManager-DC-Zuteilung | kW |
| 132 | R | GridFailback-DC-Schutzkappe | kW |
| 133 | R | wirksame DC-Freigabe | kW |
| 134 | R | DC-Fahrzeug-SoC | % |
| 135 | R | DC-Ladezeit | s |
| 136–137 | R | DC-Sessionenergie U32 high/low | Wh |
| 138 | R | AC-Istleistung | kW |
| 139 | R | evcc-AC-Anforderung | kW |
| 140 | R | LoadManager-AC-Zuteilung | kW |
| 141 | R | GridFailback-AC-Schutzkappe | kW |
| 142 | R | wirksame AC-Freigabe | kW |
| 143 | R | AC-Ladezeit | s |
| 144–145 | R | AC-Sessionenergie U32 high/low | Wh |
| 146 | R | Länge der aktuellen DC-RFID-/OCPP-Kennung | Byte |
| 147–162 | R | aktuelle DC-RFID-/OCPP-Kennung, 32 ASCII-Bytes, zwei Bytes je Register | ASCII |
| 163 | R | Länge der aktuellen Type2-RFID-/OCPP-Kennung | Byte |
| 164–179 | R | aktuelle Type2-RFID-/OCPP-Kennung, 32 ASCII-Bytes, zwei Bytes je Register | ASCII |
| 180–182 | R | DC L1/L2/L3, dreiphasiges 400-V-Stromäquivalent | 0,1 A |
| 183–185 | R | Type2 L1/L2/L3, dreiphasiges 400-V-Stromäquivalent | 0,1 A |
| 186 | R | Version des Blocks zur Freischaltung | 1 |
| 187–193 | R | Beobachtete CCS-EVCCID, Länge und 6 ASCII-Wörter | 0 oder 12 Zeichen |
| 194 / 214 | R | Startart DC / AC | 0 unbekannt, 1 lokales Authorize (RFID), 2 OCPP-Fernstart, 3 bestätigtes AutoCharge, 4 OCPP ohne gesicherte Startart |
| 195–196 / 215–216 | R | Bestätigte OCPP-Transaktionsnummer DC / AC, High Word zuerst | nur bei Startart > 0 |
| 197–213 / 217–233 | R | Tatsächlich per StartTransaction verwendetes idTag DC / AC | Länge + 16 ASCII-Wörter |

Register 127 verwendet folgende Bits:

| Bit | Bedeutung |
|---:|---|
| 0/1 | DC-/AC-Session aktiv |
| 2/3 | DC-/AC-Leistungsfluss aktiv |
| 4 | zentrale Sperre aktiv |
| 5 | GridFailback-Sperre |
| 6 | KSEM-/LoadManager-Sperre |
| 7 | sichere Startsperre |
| 8 | Shutdown-Sperre |
| 9 | bedarfsgerechte Umverteilung aktiv |
| 10 | reduzierte GridFailback-Schutzkappe aktiv |
| 11 | ungültige Sicherheitskonfiguration; Laden bleibt gesperrt |
| 12 | gemessene Leistung trotz wirksamer 0-kW-Freigabe; Notabschaltung verriegelt |

## evcc-Telemetrie

Die Register 146–162 liefern die Kennung der aktiven DC-Transaktion. Die Register 163–179 liefern unabhängig davon die Kennung der aktiven Typ-2-Transaktion (Anschluss 3), auch bei 0 kW. Die Bridge liest jeweils `getClientId()` aus der aktiven Transaktion. Führende Nullen bleiben erhalten. Fehlt die Kennung oder endet die Sitzung, werden Länge und Daten des jeweiligen Blocks auf null gesetzt. Nur bei Firmware ohne `getActiveTransaction()` greift die Bridge auf das `idTag` desselben Anschlusses zurück.

Der evcc-Treiber liest die Register 126–134 zusammen. Für Schema 1 prüft er das DC-Sitzungsbit in Register 127 und die Anschlussnummer in Register 128. Den Ladestand aus Register 134 wertet er nur bei aktiver DC-Sitzung und einem Wert von 1 bis 100 % aus. Die Bridge verwendet 0 auch für einen fehlenden Messwert.

Die Stromwerte 180–185 sind **keine zusätzlichen Messwerte eines internen Phasenzählers**. Da die vorhandene EVCSD-Schnittstelle auf allen bekannten Softwareständen keine verlässlich nachgewiesenen L1/L2/L3-Ströme bereitstellt, werden sie aus der jeweiligen Live-Leistung als symmetrisches dreiphasiges 400-V-Äquivalent berechnet (`I = P / (sqrt(3) × 400 V)`). Sie dienen ausschließlich der evcc-Anzeige und werden weder für GridFailback noch für das Loadmanagement verwendet.

## Aktiver DC-Connector

Connector 1 und 2 sind als logische DC-Ausgänge behandelt. Sind beide Sessions gleichzeitig aktiv, wird der Ausgang mit der höheren aktuellen Leistung gewählt. Ohne Leistung ist die aktive EVCSD-Transaktion maßgeblich; eine ID-Tag-Aktivität dient nur auf älteren Firmwareständen ohne Transaktions-API als Fallback.

## Schreibpfad

```mermaid
flowchart LR
  Client[evcc / Testclient] -->|FC06/16 Register 110/111| MB[ModbusServer]
  MB -->|Wunschwerte| LIM[ChargingLimitCoordinator]
  LM[LoadManager] -->|Netzfreigabe| LIM
  FB[GridFailback] -->|Kappe / Sperre| LIM
  LIM --> REF[ReflectionQC45] --> EVCSD[Satellite / Configuration]
```

Register 110 steuert die persistente DC-Anforderung, Register 111 die
AC-Anforderung. Werte `1..4 kW` werden wie `0 kW` als Pause behandelt. Modbus
schreibt nie mehr direkt in EVCSD und kann deshalb eine Failback-Sperre nicht
überschreiben. FC16-Schreibvorgänge auf 110/111 werden atomar übernommen;
Hardware-Reduktionen erfolgen vor Erhöhungen.

Beim JVM-/Webapp-Start zeigen beide Wunschregister zunächst das konfigurierte
Ausgangsmaximum. Solange kein Schreibzugriff erfolgt, ist das die autonome
Obergrenze des nativen LoadManagers. Der erste Schreibzugriff übernimmt nur den
betreffenden Ausgang für evcc; `0 kW` bleibt danach eine explizite Pause. Die
Station startet unabhängig davon hardwareseitig bei 0 kW und gibt erst nach
gültiger KSEM-Prüfung ein netzsicheres Ziel frei.

## Warum Multi-Client?

Parallel können evcc, die lokale UI und Diagnosewerkzeuge lesen. Jeder Client erhält einen eigenen Thread und Socket. Das vermeidet, dass ein lang laufender Client alle anderen blockiert.

Der Zugriff ist dennoch nicht offen: `modbus.allowedClients` enthält eine
kommaseparierte Liste exakter IP-Adressen oder CIDR-Netze, zusätzlich ist
Loopback erlaubt. Wildcards und Hostnamen werden abgelehnt; eine leere Liste
bedeutet `loopback-only`. `modbus.maxClients` begrenzt parallele Sockets.

Jeder Read-Request verwendet einen zusammenhängenden Snapshot. Dadurch stammen
AC/DC-Leistungen, evcc-Wünsche, LoadManager-Zuteilungen, wirksame Freigaben,
Sicherheitsstatus, SoC, Zeiten sowie High-/Low-Wörter beider Energiewerte aus
demselben Abfragezustand.

Quellcode: `https://github.com/BugUser0815/QC45/blob/native-integration/native-integration/src/main/java/de/rothner/qc45/ModbusServer.java`

Siehe auch: [EVCC Integration](EVCC-Integration), [Lademonitor UI](Lademonitor-UI).


## Freischaltung in der App

Ein FC03-Lesezugriff ab 126 mit 108 Registern liefert Leistung, Sitzung und Kennungen gemeinsam. Pro Wort steht das erste Zeichen im höherwertigen Byte. Führende Nullen gehören zum Token. Die Register 146–179 für evcc bleiben unverändert.

Der neue Block enthält nur bestätigte, zur aktiven nativen Transaktion passende Daten. Eine Startart von 0 liefert keine Kennungen. Eine Sitzung in Ladepause bleibt sichtbar. Ein fremdes, beendetes oder nicht eindeutig zuordenbares StartTransaction-Ergebnis darf keine Kennungen liefern. Für RFID muss ein zeitnahes lokales Authorize mit demselben Token vorliegen. Die globale Fernstartanzeige wird für diese Zuordnung nicht verwendet.

Nur die frische DIN-Beobachtung des CCS-Anschlusses liefert die EVCCID. Ein gleich aussehendes idTag genügt dafür nicht. Bei fehlender Beobachtung, CHAdeMO und Typ 2 bleibt die EVCCID leer. Die Anzeige trifft keine Ladeentscheidung und ändert weder Autorisierung noch Lastmanagement oder Sitzungslimit. Zugriff auf Modbus auf den vorgesehenen Datendienst beschränken. Kennungen nicht in Logs oder Benachrichtigungen übernehmen.
