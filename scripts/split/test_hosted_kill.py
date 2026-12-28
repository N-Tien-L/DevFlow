"""Kill hosted.sh before every single change it makes, and follow what "status" says until the app is open again.

docker and recovery.py are replaced by a small model of a host: containers, one database volume per project, locked out services
and the restore record. The steps are not listed by hand: a first run counts them, so a new step is covered as well."""
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
GIT = shutil.which('git')
MODEL = r'''#!/usr/bin/env -S python3 -IS
import json, os, pathlib, signal, sys
FAKE = pathlib.Path(os.environ['FAKE'])
APPS = ['auth', 'notification', 'gitci', 'ai', 'board', 'gateway', 'web']
ALL = ['postgres', 'redis', 'rabbitmq', 'minio', *APPS]
world = json.loads((FAKE / 'world').read_text())
P = os.environ.get('COMPOSE_PROJECT_NAME', '')
run = world['running'].setdefault(P, [])
volume = world['volumes'].get(P)
def save():
    (FAKE / 'world.new').write_text(json.dumps(world))
    os.replace(FAKE / 'world.new', FAKE / 'world')
def step(name):
    """Everything before this call has happened, and nothing after it does when this is the step to die at."""
    save()
    with open(FAKE / 'steps', 'a') as log:
        log.write(name + '\n')
    if len((FAKE / 'steps').read_text().splitlines()) == int(os.environ.get('KILL', 0)):
        if name.startswith('half of git'):
            (pathlib.Path('.git') / 'index.lock').touch()
            pathlib.Path('version').write_text('half')
            pathlib.Path('added').write_text('half')
        os.killpg(0, signal.SIGKILL)
def fail(text):
    save()
    print('MODEL:', text, file=sys.stderr)
    sys.exit(1)
def start(names):
    global volume
    for name in names:
        if name == 'postgres' and volume is None:
            volume = world['volumes'][P] = {'data': False, 'login': True, 'record': ''}
        if name in APPS and name not in ('gateway', 'web') and not volume['login']:
            fail(name + ' may not log in')
        if name == 'web' and not volume['data']:
            world['empty'] = True
        if name not in run:
            run.append(name)
    save()
def docker(args):
    text = ' '.join(args)
    if args[:2] == ['volume', 'ls']:
        pattern = text.split('name=^')[1]
        print('\n'.join(name + '_pgdata' for name in world['volumes'] if (name + '_pgdata').startswith(pattern.rstrip('$'))))
    elif args[:2] == ['ps', '-aq']:
        print('\n'.join(world['running'].get(text.split('project=')[1], [])))
    elif args[:2] == ['ps', '-q']:
        print('\n'.join(name for name, services in world['running'].items() if 'web' in services))
    elif args[:2] == ['image', 'inspect']:
        print('sha256:1')
    if args[0] != 'compose':
        return
    args = args[3:]
    text = ' '.join(args)
    if args[0] == 'up':
        step('docker ' + text)
        start([name for name in args[1:] if name in ALL] or ALL)
    elif args[0] == 'stop':
        step('docker ' + text)
        run.remove('web') if 'web' in run else None
    elif 'provision' in args and args[0] == 'run':
        step('docker ' + text)
        if not volume['login']:
            fail('ERROR: division by zero')
    elif args[0] == 'exec':
        if args[2] not in run:
            fail(args[2] + ' is not running')
        print('devflow.split.q.ai\t0' if args[2] == 'rabbitmq' else volume['record'] if 'shobj' in text
              else '1' if 'to_regclass' in text else '0')
    elif args[:2] == ['ps', '--services']:
        print('\n'.join(run))
    elif args[:3] == ['ps', '-q', '--status'] and 'web' in run:
        print('web')
def stage(name):
    volume['record'] = f'devflow-split-restore:{name}:1:2:3'
    step('note ' + name)
    (FAKE.parent / 'state/restoring-stage').write_text(name + '\n')
def recovery(args):
    if args[0] == 'reopen':
        if 'postgres' not in run or any(name in volume['record'] for name in ('pending', 'verified', 'reconciled')):
            fail('reopen refused')
        step('reopen')
        volume['login'] = True
    elif args[0] == 'backup':
        if 'postgres' not in run:
            fail('PostgreSQL must be running')
        before = list(run)
        step('backup stops')
        run[:] = [name for name in run if name in ('postgres', 'redis', 'rabbitmq')]
        step('backup locks')
        volume['login'] = False
        step('backup writes')
        target = pathlib.Path(args[1])
        target.mkdir()
        (target / 'commit').write_text(os.popen('git rev-parse HEAD').read())
        step('backup seals')
        (target / 'data.hmac').touch()
        step('backup unlocks')
        volume['login'] = True
        step('backup starts')
        if '--leave-stopped' not in args:
            start(before)
    elif args[0] == 'restore':
        if args[1] != '--resume':
            if volume is not None or run:
                fail('not empty')
            step('restore starts PostgreSQL')
            start(['postgres'])
            step('restore begins')
            stage('pending')
            volume['login'] = False
            step('restore loads')
            volume['data'] = True
            stage('verified')
        elif not ('verified' in volume['record'] and not volume.get('changed') or 'reconciled' in volume['record']):
            fail('no restore to resume')
        if 'verified' in volume['record']:
            (FAKE.parent / 'state/restoring-stage').write_text('reconciling\n')
            step('reconcile')
            volume['changed'] = True
            step('reconciled')
            stage('reconciled')
        stage('started')
        step('restore unlocks')
        volume['login'] = True
        step('restore starts')
        start(ALL)
name, args = pathlib.Path(sys.argv[0]).name, sys.argv[1:]
if name == 'docker':
    docker(args)
elif name == 'recovery.py':
    recovery(args)
else:
    real = f'/usr/bin/{name}' if name != 'git' else GIT
    if name == 'git' and args[:1] == ['checkout'] or name != 'git' and '/state/' in ' '.join(args) and not any(word in ' '.join(args) for word in ('preview', '.settings')):
        step(name + ' ' + ' '.join(args))
        if name == 'git':
            step('half of git ' + ' '.join(args))
    os.execv(real, [name, *args])
save()
'''


class KillTests(unittest.TestCase):
    maxDiff = None

    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        cls.template = Path(temp.name) / 'host'
        repo, state, tools = cls.template / 'repo', cls.template / 'state', cls.template / 'fake/bin'
        for path in (repo / 'scripts/split', state / 'secrets', state / 'releases', state / 'backups', tools):
            path.mkdir(parents=True)
        for name in ('hosted.sh', 'auth_secrets.sh', 'scan_leaks.py', 'stale_mounts.py'):
            shutil.copy(ROOT / 'scripts/split' / name, repo / 'scripts/split')
        (repo / 'scripts/split/hosted_env.py').write_text(
            "import sys\nsys.stdout.write(open(sys.argv[1]).read().replace('\\n', '\\0'))\n")
        (repo / 'scripts/split/verify_stack.py').write_text('')
        model = MODEL.replace('else GIT', f'else {GIT!r}')
        for path in (repo / 'scripts/split/recovery.py', *(tools / name for name in ('docker', 'git', 'mv', 'rm'))):
            path.write_text(model)
            path.chmod(0o755)
        for name in ('sleep', 'sync', 'openssl', 'df'):
            (tools / name).write_text('#!/bin/sh\n')
            (tools / name).chmod(0o755)
        (state / 'secrets/tls_fullchain').write_text('x')
        (state / 'secrets/admin').write_text('a-secret-of-this-test-' * 3)
        (state / 'hosted.env').write_text(
            'DEVFLOW_TUNNEL=false\nDEVFLOW_EDGE_HOST=app.devflow.localhost\nDEVFLOW_FILES_HOST=files.devflow.localhost\n'
            'DEVFLOW_TURNSTILE_SITE_KEY=k\nDEVFLOW_AI_PROVIDER=gemini\nDEVFLOW_CHAT_WEBHOOKS=false\nDEVFLOW_GITHUB_LOGS=false\n'
            'DEVFLOW_GITHUB_APP=false\nDEVFLOW_METRICS=false\nCOMPOSE_PROJECT_NAME=devflow-hosted\n')
        cls.git(repo, 'init', '-q')
        commits = []
        for name in ('old', 'new'):
            (repo / 'version').write_text(name)
            if name == 'new':
                (repo / 'added').write_text(name)
            cls.git(repo, 'add', '-A')
            cls.git(repo, 'commit', '-qm', name)
            commits.append(cls.git(repo, 'rev-parse', '--short=12', 'HEAD'))
            (state / 'releases' / commits[-1]).write_text('board sha256:1\n')
        cls.old, cls.new = commits

    @staticmethod
    def git(repo, *args):
        return subprocess.run([GIT, '-c', 'user.name=t', '-c', 'user.email=t@devflow.test', *args], cwd=repo, check=True,
                              capture_output=True, text=True).stdout.strip()

    def host(self, folder, head, current, running=True, project='devflow-hosted', data='devflow-hosted', **notes):
        """A copy of the template in a given situation."""
        shutil.copytree(self.template, folder, symlinks=True)
        self.git(folder / 'repo', 'checkout', '-q', '--detach', head)
        for name, text in {'current': current, **notes}.items():
            if text:
                (folder / 'state' / name).write_text(text + '\n')
        services = ['postgres', 'redis', 'rabbitmq', 'minio', 'auth', 'notification', 'gitci', 'ai', 'board', 'gateway', 'web']
        (folder / 'fake/world').write_text(json.dumps({
            'running': {data: services} if running and data else {},
            'volumes': {data: {'data': True, 'login': True, 'record': ''}} if data else {}}))
        (folder / 'fake/steps').write_text('')
        self.project(folder, project)
        backup = folder / 'state/backups/x'
        backup.mkdir()
        (backup / 'commit').write_text(self.git(folder / 'repo', 'rev-parse', self.old) + '\n')
        (backup / 'data.hmac').write_text('')

    @staticmethod
    def project(folder, name):
        path = folder / 'state/hosted.env'
        path.write_text(re.sub('(?m)^COMPOSE_PROJECT_NAME=.*$', 'COMPOSE_PROJECT_NAME=' + name, path.read_text()))

    @staticmethod
    def shell(folder, command, kill=0):
        env = {**os.environ, 'DEVFLOW_HOSTED_STATE': str(folder / 'state'), 'FAKE': str(folder / 'fake'), 'KILL': str(kill),
               'PATH': f"{folder / 'fake/bin'}:{os.environ['PATH']}"}
        run = subprocess.run(['bash', '-c', command], cwd=folder / 'repo', env=env, capture_output=True, text=True,
                             stdin=subprocess.DEVNULL, start_new_session=True)
        return run.returncode, run.stdout + run.stderr

    def recover(self, folder):
        """Do what status says until it says nothing. Return the commands."""
        done = []
        for _ in range(6):
            code, output = self.shell(folder, 'scripts/split/hosted.sh status')
            if code:
                raise AssertionError(f'status failed after {done}: {output}')
            following = re.findall('Next: (.*)', output)
            if not following:
                return done
            command = following[0]
            renamed = re.fullmatch('set COMPOSE_PROJECT_NAME=(\\S+) in \\S+, then (.*)', command)
            if renamed:
                self.project(folder, renamed[1])
                command = renamed[2]
            command = command.partition(' <name of a set>, or correct')[0] + (' x' if '<name' in command else '')
            done.append(command)
            code, output = self.shell(folder, command)
            if code:
                raise AssertionError(f'{done} failed: {output}')
        raise AssertionError(f'no end: {done}')

    def one(self, situation, command, kill, power_cut):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp) / 'host'
            self.host(folder, **situation)
            code, output = self.shell(folder, 'scripts/split/hosted.sh ' + command, kill)
            steps = (folder / 'fake/steps').read_text().splitlines()
            if not kill:
                return None if code == 0 else output, steps
            where = f'{command}, killed before step {kill} ({steps[-1]}){", nothing runs" if power_cut else ""}'
            try:
                if code != -9:
                    raise AssertionError(f'not killed: {code} {output}')
                if power_cut:
                    path = folder / 'fake/world'
                    world = json.loads(path.read_text())
                    path.write_text(json.dumps({**world, 'running': {}}))
                done = self.recover(folder)
                world = json.loads((folder / 'fake/world').read_text())
                project = re.search('(?m)^COMPOSE_PROJECT_NAME=(.*)$', (folder / 'state/hosted.env').read_text())[1]
                head = self.git(folder / 'repo', 'rev-parse', '--short=12', 'HEAD')
                for wrong, text in ((world.get('empty'), 'an empty app was opened'),
                                    ('web' not in world['running'].get(project, []), 'the app is closed'),
                                    (not world['volumes'][project]['data'], 'the data are missing'),
                                    ((folder / 'state/current').read_text().strip() != head, 'another release is noted'),
                                    (self.git(folder / 'repo', 'status', '--porcelain'), 'the checkout has changes')):
                    if wrong:
                        raise AssertionError(f'{text} after {done}')
            except AssertionError as error:
                return f'{where}: {error}', steps
            return None, steps

    def table(self, command, **situation):
        problem, steps = self.one(situation, command, 0, False)
        self.assertIsNone(problem)
        self.assertGreater(len(steps), 5)
        cases = [(kill, power_cut) for kill, step in enumerate(steps, 1)
                 for power_cut in ((False,) if step.startswith(('mv ', 'rm ')) else (False, True))]
        with ThreadPoolExecutor(min(8, os.cpu_count() or 1)) as pool:
            results = pool.map(lambda case: self.one(situation, command, *case)[0], cases)
        problems = [problem for problem in results if problem]
        self.assertFalse(problems, f'{len(problems)} of {len(cases)}:\n' + '\n'.join(problems[:12]))

    def test_up(self):
        self.table('up', head=self.old, current=self.old, running=False)

    def test_first_up(self):
        problem, _ = self.one({'head': self.old, 'current': '', 'running': False, 'data': None}, 'up', 0, False)
        self.assertIsNone(problem)  # A new installation is meant to be empty.

    def test_backup(self):
        self.table('backup', head=self.old, current=self.old)

    def test_upgrade(self):
        self.table('upgrade ' + self.new, head=self.old, current=self.old)

    def test_rollback(self):
        self.table('rollback ' + self.old, head=self.new, current=self.new, upgrade=f'{self.old} {self.new} x')

    def test_rollback_of_a_half_finished_upgrade(self):
        self.table('rollback ' + self.old, head=self.new, current=self.old, upgrade=f'{self.old} {self.new} x')

    def test_restore_on_a_new_server(self):
        self.table('restore x', head=self.old, current=self.old, data=None)

    def test_restore_next_to_the_old_volumes(self):
        self.table('restore x', head=self.old, current=self.new, running=False, project='devflow-hosted-2')


if __name__ == '__main__':
    unittest.main()
