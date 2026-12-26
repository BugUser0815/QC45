"""Optional Pi companion. Only locally selected SSH commands can be invoked."""
import hashlib
import re
import time

COMMAND = '/usr/local/sbin/qc45-restart'
TARGETS = ('STATION', 'CCS')


def idle(s):
    health = s.get('health') or {}
    return (s.get('reachable') is True and s.get('dcConnector') == 0
            and type(s.get('flags')) is int and s['flags'] & ~0x6000 == 0
            and health.get('state') == 'ready' and 0 <= health.get('ageMs', -1) <= 15000
            and all((s.get(k) or {}).get('session') is False and s[k].get('power') == 0
                    for k in ('ac', 'dc')))


def poll(snapshot, send, ssh, collect, clock=time.monotonic):
    """Call after a successful upload. No polling from monitor or test mode."""
    epoch = None
    ccs = False
    if idle(snapshot):
        status = ssh(COMMAND + ' status')
        if re.fullmatch(r'epoch=[a-f0-9]{32}\n(?:ccs=1\n)?', status):
            epoch = status.splitlines()[0][6:]
            ccs = status.endswith('ccs=1\n')
    # Never export a local grant, SSH destination, key or arbitrary shell input.
    grant = hashlib.sha256(epoch.encode('ascii')).hexdigest() if epoch else None
    started = clock()
    job = send('restart-poll', {'grant': grant, 'ccs': ccs}).get('job')
    if not job or not epoch or job.get('grant') != grant:
        return
    target, remaining = job.get('target'), job.get('remainingMs')
    if (target not in TARGETS or (target == 'CCS' and not ccs)
            or type(remaining) is not int or not 0 < remaining <= 20000
            or not re.fullmatch(r'[0-9a-f-]{36}', job.get('id', ''))):
        return
    result = 'rejected'
    # Reserve time for SSH setup and dispatch. A changed idle grant is rejected
    # again by the local helper and by the JVM, even if the site is stale.
    if idle(collect()) and (clock() - started) * 1000 + 5000 < remaining:
        try:
            reply = ssh(COMMAND + ' ' + target + ' ' + epoch).strip()
            result = {'SENT': 'sent', 'REJECTED': 'rejected'}.get(reply, 'unknown')
        except Exception:
            # SSH can disappear during shutdown. Never repeat the request.
            result = 'unknown'
    send('restart-result', {'id': job['id'], 'result': result})
