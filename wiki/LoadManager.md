# LoadManager

Der native LoadManager regelt ausschließlich DC (CHAdeMO oder CCS) anhand der
höchsten vom KSEM gemessenen Netzphase. Gebäudelast, Type2-Laden und die
Unterstützung von PV/Batterie sind in diesem Messwert bereits enthalten.
Type2 wird durch den normalen LoadManager nicht dynamisch begrenzt.

## Stromsollwert aus der Konfiguration

Der aktive Sollwert ist das Minimum aus:

- dem Zeitprofil: `loadmanager.daytimeTargetA` (Standard 25 A) Mo–Fr
  06:30–18:00 Uhr Europe/Berlin, sonst die konfigurierte Freigabegrenze;
- `loadmanager.targetA`;
- `commandCeilingA`.

Ein [konfigurierter Zeitraum mit Wochenendprofil](Konfiguration-und-Betrieb#zeitraum-mit-wochenendprofil)
setzt nur die Tagesabsenkung aus. Der Sollwert bleibt auf den kleineren
Wert aus `loadmanager.targetA` und `commandCeilingA` begrenzt.

Die Freigabegrenze `commandCeilingA` ist das Minimum aus
`sls.nominalA`, `loadmanager.gridLimitA` und, bei aktiviertem Failback,
`failback.reduceA`. Die Hysterese ist ein Haltebereich und wird nicht zusätzlich
vom Ziel abgezogen. Beispiel mit der vorhandenen E35-Konfiguration:

| Größe | Wert |
|---|---:|
| Konfiguriertes Ziel | 34,0 A |
| Freigabegrenze | 35,0 A |
| Hysterese | 1,5 A |
| Wirksames Ziel abends und am Wochenende | **34,0 A** |
| Haltebereich einer erreichten Vorgabe | **32,5–35,5 A** |
| DC Minimum / hartes Maximum | **5 / 35 kW** |

Eine kurze Überschreitung der Freigabegrenze setzt DC nicht mehr sofort auf
5 kW zurück. Für eine spätere E50-Installation kann `sls.nominalA=50` zusammen
mit passenden Ziel-/Grenzwerten gesetzt werden; es gibt keine versteckte
35-A-Nachtgrenze mehr. Die separate DC-Leistungsgrenze bleibt bei 35 kW.
Bereits explizit gesetzte niedrigere Werte werden nicht automatisch erhöht.

## Regelung mit verzögerter Fahrzeugreaktion

Eine gültige evcc-Freigabe und fünf gültige KSEM-Abfragen sind Voraussetzung
für die reguläre DC-Regelung. Eine neue DC-Sitzung startet mit 5 kW.

Reguläre Erhöhungen erfordern zwei aufeinanderfolgende DC-Leistungswerte,
deren niedrigerer Wert die aktuelle Vorgabe bis auf 1 kW erreicht hat. Auch
nach einer Absenkung muss die Station erst in diesen Bereich zurückkehren.
`loadmanager.rampUpKwPerLoop` begrenzt die Erhöhung zusätzlich. Nahe dem
Stromsollwert reduziert der verfügbare Headroom die Schritte auf 1 kW oder
hält die Vorgabe ganz fest.

Schon freigegebene, noch nicht abgerufene Leistung wird als mögliche
Zusatzlast berücksichtigt. Dafür gilt konservativ:

```text
Prognostizierter Phasenstrom = KSEM-Maximum
    + max(0, DC-Vorgabe - bestätigte DC-Leistung) / 0,60 kW/A
```

Die bestätigte DC-Leistung ist der niedrigere von zwei aufeinanderfolgenden
Messwerten. Ein einzelner hoher Wert kann daher keine weitere Erhöhung
freischalten. Eine noch nicht umgesetzte Absenkung erzeugt keinen zusätzlichen
Headroom. Nach Sitzungswechsel, Messfehler oder Schutzabsenkung wird diese
Bestätigung neu aufgebaut.

## CCS-Start vor dem ersten Stromfluss

Nach dem ersten Regelschritt mit 5 kW kann die QC45 die Freigabe bei
0 A in einem Startversuch auf 6 bis 10 kW erhöhen. Der Start muss nach lokaler Zeit
und CCS-Sitzungszähler weniger als 15 Sekunden zurückliegen. Erforderlich
sind eine bekannte CCS-Transaktion ohne zweiten aktiven DC-Anschluss,
eine frische evcc-Freigabe, gültige KSEM-Werte und ein neuer, fehlerfreier
CCS-V3-Status nach Sitzungsbeginn (`0x70`, höchstens 1,5 Sekunden alt).
Bei einer Sperre oder Schutzabsenkung entfällt der Schritt.

Die gesamte Startfreigabe muss unter den aktiven Phasensollwert passen.
Die Rechnung verwendet die am höchsten belastete Phase ohne Haltebereich.

```text
Netzbudget in kW = abrunden(max(0, Sollstrom - max(L1, L2, L3)) × 0,60)
Startgrenze in kW = min(Netzbudget, evcc, DC-Maximum, ccsStartMaxKw)
Nächste Vorgabe in kW = min(bisherige Vorgabe + Rampenschritt, Startgrenze)
```

Bei 34 A Sollstrom, 1 kW Schrittweite und ausreichender evcc-Freigabe
gelten mit dem Standardwert `loadmanager.ccsStartMaxKw=10` folgende Beispiele.

| Höchste Phase | Netzbudget | Freigaben bei weiterhin 0 A |
| --- | --- | --- |
| 14 A | 12 kW | 5 → 6 → 7 → 8 → 9 → 10 kW |
| 21 A | 7 kW | 5 → 6 → 7 kW |
| 25 A | 5 kW | 5 kW |

Jede Erhöhung benötigt einen neuen CCS-Messwert nach dem letzten Schritt.
Die Startgrenze kann während des Versuchs nur sinken. Beim ersten
Stromfluss endet die Anhebung. Die 15 Sekunden für die Rückmeldung laufen
ab der ersten Erhöhung und beginnen bei weiteren Schritten nicht erneut.
Die Regelung prüft die verbleibende Reserve in jedem Zyklus. Sie rechnet
nur bereits bestätigte Leistung an. Zwei frische Rückmeldungen innerhalb
von ±1 kW der Vorgabe erlauben die normale Rampe. Bei fehlender Bestätigung
nach 15 Sekunden, Verlust der Reserve oder Wegfall einer Voraussetzung
nimmt sie die Freigabe im nächsten Regelzyklus auf höchstens 5 kW zurück.
Sperren bleiben wirksam. Im Log stehen `CCS startup step 5->…kW before flow`
für die erste Erhöhung, `CCS startup ramp before flow` für weitere Schritte
und bei Bestätigung oder Rücknahme `confirmed` bzw. `cancelled`.

Pro Transaktion gibt es insgesamt einen Startversuch. Falls die Anhebung
bei 0 A ausblieb, kann die folgende Regel für geringe Leistung greifen.

## CCS-Start bei geringer Leistung

Bei 362 V und 8 A fließen 2.896 W. Die native Schnittstelle meldet dafür
2 ganze kW. Damit bleibt die reguläre Freigabe auf 5 kW. Für diesen
Startfall kann `CcsStartupProbe` die Obergrenze einmal auf 6 kW setzen.
Das Fahrzeug bestimmt weiterhin, welchen Strom es anfordert.

- Der Versuch gilt nur für CCS mit bekannter Transaktion in der ersten
  Minute. Eine reguläre Erhöhung beendet die Möglichkeit für diese Sitzung.
  CHAdeMO und Typ 2 bleiben unverändert.
- Der Strom muss mindestens fünf Sekunden konstant sein. Geprüfte
  CCS-V3-Messwerte müssen dabei mindestens 2.500 W und weniger als 4.000 W
  zeigen und zu den nativen kW passen. Ein neuer Versuch nach einer
  Unterbrechung einer bereits laufenden Anhebung ist ausgeschlossen.
- evcc muss mindestens 6 kW frisch freigeben. Es dürfen weder Sperren
  noch Schutzabsenkungen vorliegen. Zusätzlich müssen auf der höchsten
  KSEM-Phase volle 10 A bis zum Sollwert frei sein (6 kW / 0,60 kW/A).
  Die laufende Ladeleistung wird dafür nicht gutgeschrieben.
- Erst zwei frische Rückmeldungen von 5 bis 7 kW innerhalb von fünf Sekunden
  erlauben die Rückkehr zur normalen Regelung. Andernfalls geht die Vorgabe
  spätestens im ersten Regelzyklus nach Ablauf auf höchstens 5 kW zurück.
  Bei Wegfall der Voraussetzungen gelten Reduzierungen sofort.

Im Integrationslog zeigt `CCS startup step 5->6kW` die gemessenen Watt
und Ampere beim Versuch. `confirmed` kennzeichnet die bestätigte Reaktion,
`cancelled` eine Rücknahme. Bei Messfehlern und externen Sperren hat der
bestehende Schutzpfad Vorrang.

Ein Messwert von 8 A benennt die Ursache noch nicht. Bei 5 kW und 500 V
Nennspannung berechnet der CCS-Controller v6 vor dem Aufbau der Spannung
8 A. Bei gemessenen 361 bis 362 V ergeben sich 12 A, bei 6 kW 16 A.
Fordert das Fahrzeug weiterhin 8 A an, bleibt die weitergereichte Anforderung
bei 8 A. Zur Unterscheidung braucht man aus derselben Sitzung die
DIN-Felder `EVTargetCurrent`, `EVSEMaximumCurrentLimit`, die gemessene
Spannung und die Stromvorgabe an das Leistungsteil. Der serielle
V3-Status allein liefert nur die Ausgangswerte.

## Haltebereich und Reduktionen

Kleine Schwankungen innerhalb von ±`min(hysteresisA, 5 % des Sollwerts)` um das aktive
Stromziel ändern eine bereits erreichte Vorgabe nicht. Eine neue Erhöhung
muss mit ihrer gesamten ausstehenden Leistung unter dem Stromziel selbst
bleiben; sie darf den Haltebereich nicht als zusätzliche Reserve ausnutzen.

Oberhalb des Haltebereichs wird DC proportional abgesenkt. Die Berechnung
bezieht sich auf die bestätigte tatsächliche Leistung, damit ein unveränderter
hoher KSEM-Wert eine noch ausstehende Reduktion nicht mehrfach auslöst.
Reicht das Budget nicht für das technische Minimum, bleibt die Vorgabe logisch
pausiert. Ein nativer 0-kW-Wert wird wegen seiner mehrdeutigen Hardwarewirkung
weiterhin durch den physischen 5-kW-Notladeboden ersetzt.

## Schutz und evcc

KSEM-/Steuerungsfehler lösen Notladen mit erneuter Qualifikation aus.
Der unabhängige GridFailback reduziert größere Überschreitungen proportional;
anhaltende thermische Überlast und der konfigurierte Instant-Grenzwert lösen
einen Hard Trip aus. Sein Modell berücksichtigt Nennstrom, Belastungsdauer und
Abkühlung jeder Phase. Der normale Haltebereich setzt diese Schutzpfade nicht
außer Kraft.

DC wird höchstens bis zum aktuellen evcc-Budget freigegeben. Entzug oder
Ablauf dieser Freigabe pausiert die logische Regelung; der separate Wächter
beendet eine aktive DC-Sitzung ohne gültige Freigabe per RemoteStop.

## Diagnose und Prüfung

Die `LoadManager KSEM-direct`-Meldungen zeigen neben `phaseTarget`,
`releasedDC`, `targetDC` und `actualDC` jetzt auch `confirmedDC` und
`pendingDC`. Damit ist erkennbar, welcher Leistungsanteil schon bestätigt ist
und welcher noch als mögliche zusätzliche Netzlast reserviert wird.

Regressionstests decken die protokollierte Grenzsituation, Messrauschen,
verzögerte DC-Reaktionen und KSEM-Werte, beide Regler mit wiederholten
Lastspitzen, Messfehler, Freigabeentzug und Sitzungswechsel ab. E35 und E50
werden geprüft. Das Verhalten mit realem Fahrzeug wird nach Ausrollen
anhand derselben Werte überprüft.

Siehe auch: [Grid-Failback](Grid-Failback), [KSEM-Anbindung](KSEM-Anbindung).
