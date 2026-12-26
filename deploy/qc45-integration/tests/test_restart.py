import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location('qc45_restart', ROOT / 'qc45_restart.py')
agent = importlib.util.module_from_spec(spec)
spec.loader.exec_module(agent)


class GuardedRestartTest(unittest.TestCase):
    def setUp(self):
        self.idle = dict(reachable=True, flags=8192, dcConnector=0,
                         health=dict(state='ready', ageMs=2000),
                         ac=dict(session=False, power=0), dc=dict(session=False, power=0))
        self.epoch = 'f' * 32
        self.commands = []
        self.result = None
        self.target = 'CCS'
        self.ttl = 18000

    def send(self, action, data):
        if action == 'restart-poll':
            return {'job': dict(grant=data['grant'], target=self.target,
                                remainingMs=self.ttl, id='a' * 36)}
        self.result = data['result']

    def ssh(self, command):
        if command.endswith(' status'):
            return 'epoch=' + self.epoch + '\nccs=1\n'
        self.commands.append(command)
        return 'SENT\n'

    def test_idle_only_and_exact_target(self):
        for target in agent.TARGETS:
            self.target = target
            agent.poll(self.idle, self.send, self.ssh, lambda: self.idle)
            self.assertEqual(self.commands[-1], agent.COMMAND + ' ' + target + ' ' + self.epoch)
            self.assertEqual(self.result, 'sent')
        self.assertEqual(len(self.commands), 2)

    def test_no_remote_strings_or_late_jobs(self):
        for self.target in ('ccs', 'STATION;echo x', None, ''):
            agent.poll(self.idle, self.send, self.ssh, lambda: self.idle)
        self.target = 'STATION'
        self.ttl = 3500
        agent.poll(self.idle, self.send, self.ssh, lambda: self.idle)
        self.assertEqual(self.commands, [])

    def test_busy_or_ambiguous_on_either_read(self):
        for diff in (dict(flags=1), dict(flags=32768), dict(dcConnector=2), dict(health=None),
                     dict(health=dict(state='ready', ageMs=18000)), dict(reachable=False),
                     dict(ac=dict(session=True, power=0)), dict(dc=dict(session=False, power=1))):
            busy = dict(self.idle, **diff)
            agent.poll(busy, self.send, self.ssh, lambda: self.idle)
            agent.poll(self.idle, self.send, self.ssh, lambda: busy)
        self.assertEqual(self.commands, [])

    def test_legacy_deployer_stops_before_upload(self):
        r = subprocess.run(['bash', '-c', 'project_dir=old; QC45_REMOTE_JAR=test; source "$1"; echo UNSAFE',
                            'test', str(ROOT / 'qc45-integration-wait')], capture_output=True)
        self.assertEqual(r.returncode, 2)
        self.assertNotIn(b'UNSAFE', r.stdout)
        deploy = (ROOT / 'qc45-integration-deploy').read_text()
        self.assertNotIn('/sbin/reboot', deploy)
        self.assertEqual(deploy.count('guarded_restart "'), 2)

    def test_ccs_handshake_requires_explicit_commit(self):
        src = (ROOT / 'qc45-ccs-commit').read_text().replace('exec /sbin/reboot', 'echo TEST_ONLY')
        for line in ('', 'reboot\n', 'COMMIT other\n', 'COMMIT\n'):
            r = subprocess.run(['bash', '-c', src], input=line, text=True, capture_output=True, timeout=4)
            self.assertEqual('TEST_ONLY' in r.stdout, line == 'COMMIT\n')

    def test_helper_cannot_overwrite_request_or_accept_stale_epoch(self):
        with tempfile.TemporaryDirectory() as d:
            src = (ROOT / 'qc45-restart').read_text().replace('/home/mobie/evcsd/.qc45-restart', d)
            Path(d, 'ready').write_text(self.epoch + '\n')
            pending = Path(d, 'request')
            pending.write_text('busy')
            for line in (['STATION', 'a' * 32], ['CCS', self.epoch], ['bad', self.epoch]):
                r = subprocess.run(['bash', '-c', src, 'test'] + line, capture_output=True, timeout=2)
                self.assertNotEqual(r.returncode, 0)
                self.assertEqual(pending.read_text(), 'busy')

    def test_completed_private_request_is_acknowledged_once(self):
        import time
        with tempfile.TemporaryDirectory() as d:
            src = (ROOT / 'qc45-restart').read_text().replace('/home/mobie/evcsd/.qc45-restart', d)
            Path(d, 'ready').write_text(self.epoch + '\n')
            with subprocess.Popen(['bash', '-c', src, 'test', 'STATION', self.epoch],
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as child:
                request = Path(d, 'request')
                for _ in range(100):
                    if request.exists() or child.poll() is not None:
                        break
                    time.sleep(.02)
                self.assertEqual(request.stat().st_mode & 0o777, 0o600)
                self.assertEqual(request.stat().st_uid, Path(d).stat().st_uid)
                target, epoch, ident = request.read_text().split()
                self.assertEqual((target, epoch), ('STATION', self.epoch))
                self.assertRegex(ident, r'^[0-9a-f]{32}$')
                request.unlink()
                Path(d, 'result').write_text(ident + ' SENT\n')
                stdout, stderr = child.communicate(timeout=3)
                self.assertEqual(child.returncode, 0, stderr)
                self.assertEqual(stdout, 'SENT\n')
                self.assertFalse(request.exists())
