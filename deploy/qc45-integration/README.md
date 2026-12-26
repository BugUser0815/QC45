# Automatisches QC45-Integration-Deployment

Der Deployer prüft den Branch `main`, baut und testet die native
Integration und installiert die JAR atomar in der tatsächlich von der QC45
verwendeten Smartgrid-Webanwendung:

```text
/home/mobie/evcsd/webapps/smartgrid/WEB-INF/lib/qc45-integration.jar
```

Die laufende Integration muss vor einem Neustart alle drei Anschlüsse als
frei bestätigen. **Vor der ersten Aktivierung den Pi-Deployer aktualisieren**
und die [Einrichtung der Neustarts](NEUSTART.md) beachten. Ein älterer
Deployer bricht mit dem neuen Prüfskript vor dem Upload ab.

## Ablauf und Absicherung

- Maven-Build einschließlich aller Tests
- Prüfung auf Java-7-Bytecode und zentrale Integrationsklassen
- SHA-256-Prüfung nach der Übertragung
- Prüfung des `BootstrapListener` in `smartgrid/WEB-INF/web.xml`
- gemeinsamer Lock mit dem vorhandenen UI-Deployer; beide Deployments können
  die Station nicht gleichzeitig verändern oder neu starten
- Sicherung der vorhandenen JAR und atomarer Austausch
- vollständiger Systemneustart der QC45
- Prüfung einer geänderten Kernel-Boot-ID
- Warten auf SSH, EVCSD und drei aufeinanderfolgende erfolgreiche Statusprüfungen
- bis zu zehn Minuten für EVCSD/Derby, Tomcat und die Integration nach Rückkehr
  von SSH; der alte Geode kann länger als drei Minuten benötigen
- bei erfolgloser Startprüfung: Health-Datei, Prozessprüfung und begrenzte
  Stationslogs vor dem Rollback sichern und ausgeben
- JAR-Rollback bei Startfehlern. Ohne erneute Freigabe bleibt die Aktivierung
  der Sicherung dem Wartungsfenster vorbehalten
- Aufbewahrung der fünf neuesten Sicherungen

## Voraussetzungen

Auf dem Deploy-Rechner werden Git, Maven und OpenJDK 21 benötigt. Diese Pakete
sind direkt in Debian 13 (Trixie) verfügbar, auch auf dem Raspberry Pi:

```bash
sudo apt update
sudo apt install -y openjdk-21-jdk-headless maven
```

Der Deployer sucht OpenJDK 21 unter `/usr/lib/jvm/java-21-openjdk-*`. Maven
verwendet den fest konfigurierten Eclipse-Compiler statt `javac`, damit trotz
Java 21 weiterhin echten Java-7-Bytecode für die alte QC45-Laufzeit erzeugt
werden kann. Bei einer abweichenden Installation kann `QC45_JAVA_HOME` in der
lokalen Konfiguration gesetzt werden.

Der vorhandene QC45-Deployschlüssel wird weiterverwendet. Die Konfiguration
enthält standardmäßig:

```text
root@10.0.40.50
~/.ssh/qc45_deploy
```

## Installation oder Aktualisierung

```bash
cd ~/Development/QC45
git fetch origin
git checkout main
git pull --ff-only origin main
cd deploy/qc45-integration
./install.sh
```

Bestehende Konfigurationen bleiben erhalten. Nur dokumentierte alte
QC45-Adressen (10.0.20.108, 10.0.0.50, 10.0.0.156) werden im Feld
`QC45_SSH_TARGET` auf `root@10.0.40.50` migriert; davor wird eine
Sicherung der bisherigen Konfiguration erstellt.

## Erster Test

```bash
~/.local/bin/qc45-integration-force-deploy
```

Der Befehl endet erst erfolgreich, wenn die Station tatsächlich herunter- und
wieder hochgefahren ist und die Integration zusammen mit EVCSD läuft.

Die Integration veröffentlicht nach dem vollständigen Bootstrap einen atomaren
Status unter `/home/mobie/evcsd/qc45-integration-health.properties`. Er enthält
die Kernel-Boot-ID, die JVM-Prozess-ID, den SHA-256 der geladenen JAR und den
Zustand `starting`, `ready`, `degraded` oder `stopped`. Ein kleiner, begrenzter
Status wird alle fünf Sekunden erneuert. Der Deployer akzeptiert nur einen
höchstens zehn Sekunden alten `ready`-Status für die aktuelle Boot-ID, eine
lebende JVM und die erwartete JAR. Gestorbene Schutz-/Steuerthreads oder ein
fehlgeschlagener erforderlicher Bootstrap verhindern damit den Deployment-Erfolg.
Ein gültiger Netzschutz-Stopp ist für sich kein Software-Startfehler.

Die Wartezeit auf die vollständige Anwendung beträgt nach Rückkehr von SSH
zehn Minuten und gilt auch für den Rollback. Die Prüfung von aktueller Boot-ID,
JVM, erwarteter JAR, frischem `ready`-Status und drei stabilen Ergebnissen bleibt
unverändert. Ein langsamer Start wird dadurch nicht als Erfolg gewertet, bevor
alle Kriterien erfüllt sind. Bei Ablauf wird vor dem Rollback eine begrenzte
Diagnose unter `~/.local/state/qc45-integration-deployer/failed-startup-*.log`
gesichert und im Terminal ausgegeben. Sie enthält keine Konfigurationsdateien.

Die zusätzlichen `ocpp.*`-Felder zeigen den tatsächlichen Kommunikationszustand,
das Alter der letzten Backendantwort, Verbindungsaufbauten und Antwort-Timeouts.
Eine nur offene TCP-Verbindung wird ohne OCPP-Antwort nicht als `ocpp.state=ready`
gemeldet. Der Deploymentstatus bleibt davon unabhängig: Ein vorübergehender
Netz-/Backendausfall soll keinen automatischen Rollback mit Reboot auslösen.

Logrotation, Kürzung und alte Startmeldungen beeinflussen die Prüfung nicht.
Bei einem Rollback auf eine ältere JAR ohne Status-Unterstützung werden als
ausdrücklich protokollierter Kompatibilitätsfall nur JAR-Prüfsumme und
EVCSD-Prozess geprüft; neue Deployments verwenden immer die vollständige Prüfung.

Tests der Prüfung ohne Station:

```bash
python3 -m unittest discover -s deploy/qc45-integration/tests -v
```

## Automatik

Nach dem erfolgreichen Test:

```bash
systemctl --user enable --now qc45-integration-deploy.timer
sudo loginctl enable-linger alex
```

Status und Protokoll:

```bash
systemctl --user status qc45-integration-deploy.timer
journalctl --user -u qc45-integration-deploy.service -n 200 --no-pager
```

Der Timer prüft minütlich. Nur Änderungen an `native-integration/src` oder
`native-integration/pom.xml` lösen einen Build aus. Installation und Neustart brauchen eine gültige Freigabe.

Die Deployer laufen lokal auf dem Raspberry: GitHub-Änderungen werden erst
nach erneutem Ausführen von `./install.sh` wirksam. Für `10.0.40.50` muss
der SSH-Hostschlüssel vor dem ersten automatischen Lauf geprüft und im
lokalen `known_hosts` hinterlegt werden (`StrictHostKeyChecking=yes`).
