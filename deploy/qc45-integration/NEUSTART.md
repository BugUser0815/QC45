# Freigabe für Neustarts der QC45

Die laufende Integration entscheidet vor Ort. Für CHAdeMO, CCS und Typ 2
müssen die drei eindeutigen Satelliten in EVCSD zehn Sekunden durchgehend
Leerlauf melden. Die Zentrale muss ebenfalls im Leerlauf sein. Jede
Transaktion, auch mit 0 kW, eine ausstehende Freischaltung, eine erkannte
CCS-Verbindung oder ein Lesefehler sperrt den Neustart. Der Start einer
Ladung entwertet die bisherige Freigabe. Während der Ausführung und für
60 Sekunden danach nimmt die Brücke keine neuen Starts an.

* **ChargePoint** kann `Reset` über die bestehende OCPP-1.6-Verbindung mit
  Zertifikatsprüfung anfordern. Soft und Hard fordern denselben geordneten
  Systemneustart an. Auch Hard hat keinen Vorrang vor einer Ladung.
  `Accepted` bestätigt die Annahme. Der abschließende Test nach Versand der
  Antwort kann die Ausführung noch verhindern. Die Boot-ID und anschließend
  den Verbindungsstatus kontrollieren.
* **App und Pi** nutzen nur die bestehende SSH-Verbindung zur Station. Der
  lokale Helfer nimmt ausschließlich `STATION` oder `CCS` mit der aktuellen
  Freigabe an. Das Ziel CCS betrifft nur den separaten EVAcharge-Rechner.
  Ein Verbindungsabbruch kann die Bestätigung verhindern. Bei unklarem
  Ergebnis den Zustand kontrollieren. Aufträge niemals automatisch wiederholen.
* **Deployer und Watchdog** benutzen dieselbe Prüfung. Auch ein erzwungenes
  Deployment umgeht sie nicht. Für den Watchdog ist nur der feste Befehl
  `sudo -n /sbin/reboot` zulässig. Keine verzögerten Shell-Neustarts.

## Einmalige Einrichtung

1. Auf dem Pi den bisherigen Timer für die Einrichtung anhalten. Im Ordner
   `deploy/qc45-integration` das aktualisierte `./install.sh` ausführen.
   Den Helfer `qc45-restart` auf der QC45 unter
   `/usr/local/sbin/qc45-restart` mit Eigentümer root und Modus 0755
   installieren. Der SSH-Benutzer des Pi muss als EVCSD-Benutzer oder root
   auf das private Verzeichnis `/home/mobie/evcsd/.qc45-restart` zugreifen
   können. Es wird von der Integration mit Modus 0700 angelegt.
2. **Erstinstallation ohne aktive Sperre** mit
   `QC45_STAGE_ONLY=1 ~/.local/bin/qc45-integration-force-deploy` vorbereiten.
   Dies lädt nur eine geprüfte, inaktive Datei hoch. Im betreuten
   Wartungsfenster neue Starts am Standort verhindern, alle drei Anschlüsse
   und das Backend auf vollständigen Leerlauf prüfen und erst dann EVCSD
   für die Aktivierung anhalten. Die alte JAR sichern und die angezeigte
   Datei mit denselben Eigentümer- und Zugriffsrechten am bisherigen
   JAR-Pfad aktivieren. Nach dem Start Health, JAR-Prüfsumme, OCPP und
   `/usr/local/sbin/qc45-restart status` prüfen. Bei unklarem Zustand abbrechen.
   Den Timer erst nach dieser Prüfung wieder aktivieren. Der erste reguläre
   Lauf kann eine weitere geprüfte Installation auslösen.
3. Der EVCSD-Benutzer braucht für die Station die bestehende eng begrenzte
   sudo-Berechtigung für `/sbin/reboot`. Für den optionalen separaten CCS-Weg
   `qc45-restart-ccs` ebenfalls root-eigen unter `/usr/local/sbin` mit 0755
   installieren und nur diesen zusätzlichen Helfer ohne Parameter per sudo
   erlauben. Die Datei `/etc/qc45/ccs-ssh.conf` auf der QC45 muss den Alias
   `qc45-ccs`, die interne Zieladresse, den Benutzer, einen eigenen privaten
   Schlüssel und eine geprüfte Hostschlüsseldatei enthalten. Schlüssel und
   Konfiguration nur für root lesbar halten.
4. Auf EVAcharge SE `qc45-ccs-commit` root-eigen unter `/usr/local/sbin`
   installieren. Für diesen dedizierten Schlüssel ausschließlich diesen festen
   Befehl in authorized_keys gestatten, ohne PTY oder Weiterleitungen. Die
   Shell muss `read -t` unterstützen. Der Helfer erfordert binnen zwei Sekunden
   eine Bestätigung über die bereits aufgebaute Verbindung. Bei fehlender
   Rückmeldung oder nicht unterstützter Shell gibt es keinen Ersatzbefehl.
5. Für die App den aktualisierten Stationsagenten und `qc45_restart.py` in
   dasselbe Verzeichnis auf dem Pi legen. In seiner privaten Konfiguration
   `QC45_RESTART_ENABLED=1` ergänzen. Der reine Lese- und Testbetrieb bleibt
   ohne diese Freigabe unverändert. Kein Internetzugang zur Station nötig.

Die automatisierten Tests verwenden simulierte Befehle. Die tatsächliche
Zuordnung der Anschlüsse, die SSH-Berechtigungen und das Wiederanmelden im
Backend müssen im Wartungsfenster geprüft werden. Keine Neustartversuche
während echter Ladevorgänge durchführen.
