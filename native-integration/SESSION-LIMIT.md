# Vier Stunden pro QC45-Sitzung

Die Option gilt für alle von der OCPP-Bridge angenommenen Transaktionen an CCS, CHAdeMO und Typ 2. Gäste, Firmenkarten und andere Startarten unterliegen derselben Frist. Die Station prüft die abgelaufene Zeit auch in Ladepausen. Ein SoC-Wert ist dafür entbehrlich.

## Einrichtung

Die Funktion ist standardmäßig aus. Im Verzeichnis der Datei aus `ocpp.transactionMapFile` eine separate Datei `qc45-session-limit.properties` mit folgender Zeile anlegen.

```properties
ocpp.stopAfter4h=true
```

Die Bridge liest die Einstellung beim Start. Änderungen an laufenden Stationen in einem Wartungsfenster ohne aktive Ladevorgänge einspielen. Zum Deaktivieren den Wert auf `false` setzen und die Bridge erneut starten. Die vorhandene Integration und ihre Leistungsgrenzen bleiben unverändert.

## Verhalten

- Der Timer beginnt am Zeitstempel von `StartTransaction`. Fehlt eine verwertbare Zeitangabe, zählt der Eingang der Nachricht. Eine korrekte Stationsuhr ist erforderlich.
- Der Timer prüft einmal pro Sekunde. Nach 14.400 Sekunden fordert er über die native Stationsfunktion das Ende der passenden Transaktion an. Ist die Sitzung inzwischen gewechselt oder ihre Identität unklar, erfolgt kein Abbruch auf Verdacht.
- Die QC45 kann ihre vorläufige Sitzungsnummer nach der Bestätigung durch die OCPP-Transaktionsnummer ersetzen. Bei einem Nummernwechsel prüfen die Freischaltungsanzeige und der Vier-Stunden-Stopp gemeinsam die bestätigte Nummer, die erfolgte Startmeldung und den exakten Startzeitpunkt der aktiven Transaktion. Bei einem Widerspruch bleibt die Anzeige leer und der Stopp unterbleibt.
- Die Zuordnung von Sitzungsbeginn und Transaktion liegt neben der Transaktionsdatei mit dem Zusatz `.limits`. Das Verzeichnis muss beschreibbar sein. Bei einem Neustart werden bereits erfasste Sitzungen aus dieser Datei wiederhergestellt. Eine bei der ersten Aktivierung bereits laufende Sitzung ohne gespeicherten Start wird nicht rückwirkend erfasst.
- Die Station liefert selbst das reguläre `StopTransaction` mit Zählerstand und Endzeit. Bleibt die Meldung aus, gibt es bis zu drei identitätsgeprüfte Stoppversuche im Abstand von 30 Sekunden und einen Loghinweis. Eine Anforderung allein bestätigt kein Abrechnungsende.

## Abnahme vor dem Regelbetrieb

Mit einer Testtransaktion je Anschluss prüfen, ob der Anbieter die richtige Transaktionsnummer, den tatsächlichen Endzählerstand und die Endzeit verbucht. Auch eine Pause und eine vorzeitig beendete Sitzung mit neuem Fahrzeug prüfen. Die Tarifbedingungen können trotz beendeter Transaktion eine Gebühr für die weitere Belegung vorsehen.
