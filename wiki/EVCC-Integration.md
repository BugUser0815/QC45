# EVCC Integration

Der Treiber `efacec-qc45` liegt im Fork `BugUser0815/evcc` auf dem Standardbranch `master`.

## Architektur

```mermaid
flowchart LR
  EVCC[evcc] <-->|Modbus TCP| QC[QC45 :1502]
  QC -->|Budget 110/111| EVCSD[EVCSD]
  OCPP[OCPP / ChargePoint] -->|Autorisierung + Start/Stop| EVCSD
```

> [!IMPORTANT]
> **DC braucht eine ausdrückliche evcc-Freigabe.** OCPP/EVCSD bleibt für die Autorisierung zuständig. Für CHAdeMO/CCS sendet `Enable(false)` sofort 0 kW und `Enable(true)` allein keine positive Freigabe; erst ein nachfolgendes `MaxCurrent()` gestattet Leistung. Type2/AC bleibt betreiberseitig fest eingestellt.

## Modi

| Modus | Ausgang | Power-Reg. | Budget-Reg. | Maximum |
|---|---|---:|---:|---:|
| `dc` | aktiver CHAdeMO- oder CCS-Ausgang | 100 | 110 | 50 kW |
| `type2` / `ac` | Type2 Connector 3 | 101 | 111 | 43 kW |

## Statusabbildung

Der Treiber bildet die QC45 auf EVCC-Status A/B/C ab:

- **A:** keine aktive EVCSD-Transaktion
- **B:** Transaktion vorhanden, Leistung 0
- **C:** Transaktion vorhanden und Leistung > 0

Register 4 zeigt den aktiven DC-Anschluss an. Der Wert 1 steht für CHAdeMO und 2 für CCS.

## `MaxCurrent()` → kW

evcc liefert einen Stromsollwert. Der Treiber wandelt ihn in ein dreiphasiges 400-V-Leistungsbudget um:

```text
P_kW = ceil(I_A × √3 × 400 V / 1000)
```

Positive Werte werden auf mindestens 5 kW und das jeweilige Ausgangsmaximum begrenzt. `0 A` schreibt `0 kW`.

Nach einem Neustart bleibt DC **ohne ausdrücklichen evcc-Budgetwert auf 0 kW gesperrt**.
Eine gültige DC-Anforderung auf Register 110 wird alle fünf Sekunden erneuert
und verfällt auf der Station nach 30 Sekunden ohne Update. KSEM darf nur
reduzieren. Bei fehlender Freigabe beendet der Stations-Guard jede begonnene
CHAdeMO-/CCS-Transaktion (auch bei physisch 5 kW Notladegrenze).
Register 111 für Type2 bleibt aus Kompatibilitätsgründen vorhanden; die
physische AC-Leistung regelt evcc im operator-fixed-Modus nicht.

> [!NOTE]
> Diese Umrechnung ist die **EVCC-Schnittstellenanpassung** von Ampere auf das QC45-Leistungsbudget. Sie hat nichts mit dem verworfenen Versuch zu tun, Ampere in EFACEC-CCS-V3-Byte 2 zu schreiben.

## Ladestand und Fahrzeugkennung

Im Modus `dc` stellt der Treiber den Fahrzeugladestand über `api.Battery` bereit. Er liest die Register 126 bis 134 in einem einzigen Modbus-Aufruf. So gehören Sitzungsstatus, Anschluss und Prozentwert zur selben Abfrage.

- Für CCS und CHAdeMO muss eine DC-Sitzung aktiv sein. Die Ladeleistung darf dabei noch 0 kW betragen.
- Die Bridge liefert auch bei fehlendem Messwert 0. Der Treiber meldet in diesem Fall `api.ErrNotAvailable`, damit evcc bei Bedarf eine andere Quelle abfragen kann. Werte über 100 % und fehlerhafte Antworten werden verworfen.
- Der Modus `type2` bietet keinen Ladestand an. Der AC-Ladepunkt übernimmt auch bei gleichzeitiger DC-Ladung keinen Wert vom DC-Fahrzeug.

Über `api.Identifier` liest evcc die RFID- oder AutoCharge-Kennung. Nach Ende der DC-Sitzung gibt die Bridge eine leere DC-Kennung zurück. Die Typ-2-Kennung wird getrennt gelesen.

## Energie

Die QC45 stellt pro Connector U32-Wh-Zähler bereit:

- C1: 50/51
- C2: 52/53
- C3: 54/55

Der EVCC-Treiber wandelt Wh nach kWh um und implementiert damit `api.MeterEnergy`.

## Dateien

- [Treiber](https://github.com/BugUser0815/evcc/blob/master/charger/efacec-qc45.go)
- [Gerätevorlage](https://github.com/BugUser0815/evcc/blob/master/templates/definition/charger/efacec-qc45.yaml)

Siehe auch: [Modbus TCP](Modbus-TCP), [LoadManager](LoadManager).

## DC-Freigabe (fail-closed, 2026-10-10)

CHAdeMO und CCS beginnen nach jedem EVCSD-Neustart mit einem **logischen DC-Budget von 0 kW**.
KSEM misst lediglich die physikalisch zulässige Obergrenze und darf keine Freigabe
erzeugen. Eine positive evcc-Anforderung auf Modbus-Register 110 gilt nur 30 Sekunden;
der evcc-Treiber muss sie regelmäßig erneuern. Ohne frische positive Anforderung
bleiben beide DC-Ausgänge bei nativen 5 kW Schutzlimit und jede aktive DC-Transaktion
wird mittels wiederholtem RemoteStop beendet. Native 0 kW darf nicht geschrieben werden,
da die QC45 dies unter Umständen als unbegrenzt interpretiert.
Typ2/AC bleibt davon unberührt und wird weiterhin fest vom Betreiber eingestellt.

Bei der Migration müssen evcc-URI und Modbus-Client-Allowlist auf die aktuell
verwendeten Adressen abgestimmt werden (QC45 10.0.40.50).
