# QC45 Oberfläche

Die operative EVCSD-Oberfläche ist als einheitliches 640×480-Design umgesetzt.
Sie orientiert sich an der klaren Informationshierarchie moderner DC-Lader,
ohne Markenassets oder eine pixelgenaue Kopie zu verwenden.

## Einheitliches Designsystem

- fast schwarzer Hintergrund, weiße Haupt- und graue Nebeninformationen
- Gelb ausschließlich für aktiven Status, Auswahl und Ladefortschritt
- identische Kopfzeile mit QC45, Statuspunkt und Uhrzeit
- feste Funktionsfelder an den Positionen der vier haptischen Gerätetasten
- eingebettete, freigestellte Produktbilder für CCS2, CHAdeMO und Type 2
- rechteckige, eindeutig beschriftete Aktionsflächen
- keine Werbung, Animationen, Verläufe oder dekorativen Instrumente

Das System gilt für Anschlussauswahl, Vorbereitung, Autorisierung, Bereitschaft,
Laden, Abschluss, Einstellungen, Sprachwahl und Diagnose. Die Konstruktoren und
EVCSD-Nachrichtenverträge der Originalklassen bleiben erhalten.

## Bedienung über die vier QC45-Tasten

Die Felder sind an die festen Tastenpositionen oben links, oben rechts, unten
links und unten rechts gebunden:

| Zustand | oben links | oben rechts | unten links | unten rechts |
|---|---|---|---|---|
| Anschlussauswahl | CCS | CHAdeMO | AC | Einstellungen |
| AC/CHAdeMO verbinden | Abbrechen | Start | unbelegt | unbelegt |
| CCS verbinden/autorisieren | Abbrechen | unbelegt | unbelegt | unbelegt |
| Einstellungen oder Sprache | Bestätigen | Nach oben | Zurück | Nach unten |
| Diagnose | unbelegt | unbelegt | Zurück | unbelegt |
| Bereitschaftsanzeige | beliebige Taste öffnet die Anschlussauswahl | wie links | wie links | wie links |
| App- oder RFID-Ladung in der Übersicht | unbelegt | unbelegt | unbelegt | unbelegt |
| Passende RFID-Karte erneut erkannt | Ladung beenden | unbelegt | unbelegt | unbelegt |
| Bestätigtes AutoCharge an CCS | unbelegt | Stoppdialog öffnen | unbelegt | unbelegt |
| AutoCharge-Rückfrage | CCS beenden | Zurück | unbelegt | unbelegt |

Bei AutoCharge oben rechts drücken, loslassen und innerhalb von zehn Sekunden
oben links bestätigen. Erneutes Drücken oben rechts oder Abwarten lässt die
Ladung weiterlaufen. Auch bei gemeinsamer Anzeige mit AC betrifft die Anforderung
nur CCS. Eine App-Ladung wird weiterhin per App beendet. Die RFID-Bestätigung
läuft über die Herstellersteuerung.

Die AutoCharge-Bedienung benötigt die passende native Integration und
Java-Tastenereignisse der beiden oberen Gerätetasten. Siehe
[Konfiguration und Abnahme](https://github.com/BugUser0815/QC45/tree/main/ui-patch#autocharge-an-ccs-beenden).

## Aktiver Ladevorgang und Load Balancing

Die Hauptansicht stellt AC und den aktiven DC-Ausgang gleichberechtigt
nebeneinander dar. Für beide Ladearten werden angezeigt:

| Anzeige | Bedeutung |
|---|---|
| `IST` | tatsächlich gemessene Fahrzeugleistung |
| `AUTO` | autonome Obergrenze, solange evcc für den Ausgang nichts geschrieben hat |
| `EVCC` | vom ersten evcc-Schreibzugriff an geltende evcc-Obergrenze |
| `NETZ` | vom LoadManager netzsicher berechnete Zuteilung |
| `FREIGABE` | tatsächlich wirksames Minimum einschließlich Failback |

Zusätzlich bleiben DC-Fahrzeug-SoC, AC/DC-Gesamtleistung, gemeinsame
Sessionenergie, ladeartspezifische Zeit und Akkuboost-SoC sichtbar. Die
Fußzeile unterscheidet faire gemeinsame Zuteilung, bedarfsgerechte Umverteilung
und Sicherheitszustände. Die Fußzeile erklärt je nach Startart, wie sich die
Ladung per Karte, App oder über die oberen Tasten beenden lässt.
Bei einer ungültigen Sicherheitskonfiguration zeigt die Kopfzeile
`KONFIGURATION`; AC und DC bleiben dabei sichtbar auf 0 kW begrenzt, während
die OCPP-Kommunikation weiterlaufen kann.
Wird trotz wirksamer 0-kW-Freigabe Leistung gemessen, zeigt die Kopfzeile
`LEISTUNGSFEHLER`. Die Transaktion wird abgebrochen und die Leistungssperre
bleibt verriegelt, bis der betroffene Anschluss sicher inaktiv gemeldet wird.

Eine zusätzliche Sicherheitsfußzeile liest den Schutzstatus über den
loopbackgebundenen Diagnose-Port `1503`. Ist diese Diagnose oder die native
Ladesteuerung nicht erreichbar, wird das ausdrücklich als fehlender
Sicherheitsstatus angezeigt und nicht als Normalzustand ausgeblendet.

Die QC45-Werte stammen aus einer FC03-Abfrage des lokalen Modbus-Servers auf
`127.0.0.1:1502`:

| Register | Inhalt |
|---:|---|
| 126 | Schema-Version (`1`) |
| 127 | Session-/Leistungs-/Schutzstatus als Bitfeld |
| 128 | aktiver DC-Connector (`0/1/2`) |
| 129–137 | DC Ist, evcc, Netz, Schutzkappe, Freigabe, SoC, Zeit, Energie |
| 138–145 | AC Ist, evcc, Netz, Schutzkappe, Freigabe, Zeit, Energie |

Eine ältere native Integrations-JAR wird automatisch erkannt. In diesem Fall
verwendet die Oberfläche weiterhin den kompatiblen DC-Block `120–125`, bis die
neue Integrations-JAR installiert wurde.

Bei Kommunikationsfehlern werden gültige Werte höchstens fünf Sekunden
gehalten. Der Akkuboost-SoC wird nachgeordnet über evcc gelesen und höchstens
alle fünf Sekunden aktualisiert. Seine Adresse steht in der gemeinsamen
Konfigurationsdatei:

```properties
dashboard.akkuboost.url=http://10.0.20.131:7070
```

Die UI verwendet den eingebetteten Auslieferungswert, solange der Schlüssel in
`/home/mobie/evcsd/qc45-integration.properties` noch fehlt.

## Reproduzierbarer Patch

Die Quellen liegen unter
`ui-patch/src/main/java/pt/efacec/es/evcsd/ui/`. `build.sh` kompiliert den
vollständigen Satz als Java-7-Bytecode gegen die aktive EVCSD-UI-JAR und setzt
die Klassen in eine Kopie der JAR ein:

```bash
cd ui-patch
./build.sh /pfad/zur/aktuellen-evcsdUI.jar
```

Die proprietäre Basis-JAR wird nicht im Repository gespeichert. Siehe auch
[Modbus TCP](Modbus-TCP) und [Build & Installation](Build-und-Installation).

`ui-patch/test.sh` baut zusätzlich ein Java-7-Testoverlay und rendert Auswahl,
Parallelauswahl, `AC + DC bedarfsgerecht`, `GridFailback`, die
Konfigurationssperre sowie die Notabschaltung bei einer verletzten
0-kW-Freigabe als echte 640×480-PNG-Dateien. Zusätzlich werden beide
Bereitschaftspfade gerendert; ein nicht decodierbares oder unsichtbares SGS-Logo
lässt den Test fehlschlagen. Dieser Test läuft auch in GitHub Actions.
