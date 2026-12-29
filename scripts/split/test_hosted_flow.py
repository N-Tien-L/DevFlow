"""hosted.sh up, upgrade, rollback, backup and restore in a small repository, with a stand-in for docker and recovery.py."""
import fcntl
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest
from unittest import mock

import stale_mounts

ROOT = Path(__file__).resolve().parents[2]
DOCKER = r"""#!/usr/bin/env bash
# Answers like docker. $FAKE holds: log, web (runs), broken (one pattern per line of commands that fail), pending, queues.
args="$*"
echo "$(git rev-parse --short=12 HEAD) $args" >> "$FAKE/log"
while read -r pattern; do [[ -z "$pattern" || "$args" != *$pattern* ]] || { echo "broken: $pattern" >&2; exit 1; }; done < "$FAKE/broken"
case "$args" in
    *'image inspect'*) echo sha256:1 ;;
    *'stop web') rm -f "$FAKE/web" ;;
    *' up '*' web') touch "$FAKE/web" ;;
    *'down') rm -f "$FAKE/web" ;;
    *'--status running web') [[ ! -e "$FAKE/web" ]] || echo web-id ;;
    *'exec -T rabbitmq'*) cat "$FAKE/queues" ;;
    *"to_regclass('split_erasure_jobs')"*) cat "$FAKE/erasure_table" ;;
    *'FROM split_erasure_jobs'*) cat "$FAKE/erasure_jobs" ;;
    *'to_regclass'*) echo 1 ;;
    *'status = '*) cat "$FAKE/pending" ;;
    *'split_transport_quarantine'*) cat "$FAKE/held" ;;
    *'shobj_description'*) cat "$FAKE/record" ;;
    'ps -aq --filter label'*'=devflow-hosted') cat "$FAKE/containers" ;;
    'volume ls'*'=^devflow-hosted_'*) cat "$FAKE/volumes" ;;
    *'compose '*' ps --services'*) printf '%s\n' postgres redis rabbitmq minio auth notification gitci ai board gateway ;
        [[ ! -e "$FAKE/web" ]] || echo web ;;
    *'compose '*' ps -q') echo id ;;
    'inspect id') cat "$FAKE/mounts" ;;
esac
"""
RECOVERY = r"""import os, pathlib, sys
fake = pathlib.Path(os.environ['FAKE'])
with open(fake / 'log', 'a') as log:
    log.write('recovery ' + ' '.join(sys.argv[1:]) + '\n')
if sys.argv[1] == 'backup':
    (fake / 'web').unlink(missing_ok=True)
sys.exit((fake / 'recovery').exists() and sys.argv[1] != 'reopen')
"""


class Flow(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        folder = Path(temp.name)
        self.repo, self.state, self.fake = folder / 'repo', folder / 'state', folder / 'fake'
        for path in (self.repo / 'scripts/split', self.repo / 'deploy/split', self.state / 'secrets', self.state / 'releases',
                     self.state / 'backups', self.fake / 'bin'):
            path.mkdir(parents=True)
        for name in ('hosted.sh', 'hosted_env.py', 'auth_secrets.sh', 'scan_leaks.py', 'stale_mounts.py'):
            if (ROOT / 'scripts/split' / name).exists():
                shutil.copy(ROOT / 'scripts/split' / name, self.repo / 'scripts/split')
        shutil.copy(os.environ.get('HOSTED_SH', ROOT / 'scripts/split/hosted.sh'), self.repo / 'scripts/split/hosted.sh')
        (self.repo / 'scripts/split/hosted_env.py').write_text(
            "import sys\nsys.stdout.write('DEVFLOW_TUNNEL=false\\0DEVFLOW_EDGE_HOST=app.devflow.localhost\\0'\n"
            "    'DEVFLOW_FILES_HOST=files.devflow.localhost\\0DEVFLOW_TURNSTILE_SITE_KEY=k\\0DEVFLOW_AI_PROVIDER=gemini\\0'\n"
            "    'DEVFLOW_CHAT_WEBHOOKS=false\\0DEVFLOW_GITHUB_LOGS=false\\0DEVFLOW_GITHUB_APP=false\\0DEVFLOW_METRICS=false\\0')\n")
        (self.repo / 'scripts/split/verify_stack.py').write_text('')
        (self.repo / 'scripts/split/recovery.py').write_text(RECOVERY)
        (self.repo / '.gitignore').write_text('__pycache__\n')
        (self.state / 'secrets/tls_fullchain').write_text('x')
        (self.state / 'secrets/admin').write_text('a-secret-of-this-test-' * 3)
        for name, content in (('docker', DOCKER), ('sleep', '#!/bin/sh\n')):
            (self.fake / 'bin' / name).write_text(content)
            (self.fake / 'bin' / name).chmod(0o755)
        self.answer(log='', broken='', pending='0\n', held='0\n', record='', containers='', web='', volumes='volume\n', erasure_table='0\n', erasure_jobs='', mounts='[]',
                    queues='devflow.split.q.ai\t0\ndevflow.split.q.board\t0\n')
        self.git('init', '-q')
        self.old = self.commit('old')
        self.new = self.commit('new')
        self.at(self.old, deployed=self.old)

    def answer(self, **files):
        for name, content in files.items():
            (self.fake / name).write_text(content)

    def git(self, *args):
        return subprocess.run(['git', '-c', 'user.name=t', '-c', 'user.email=t@devflow.test', *args], cwd=self.repo, check=True,
                              capture_output=True, text=True).stdout.strip()

    def commit(self, name):
        (self.repo / 'version').write_text(name)
        if name == 'refusing':
            (self.repo / 'scripts/split/verify_stack.py').write_text('raise SystemExit("unsafe")')
        self.git('add', '-A')
        self.git('commit', '-qm', name)
        release = self.git('rev-parse', '--short=12', 'HEAD')
        (self.state / 'releases' / release).write_text('board sha256:1\n')
        return release

    def at(self, release, deployed):
        self.git('checkout', '-q', '--detach', release)
        (self.state / 'current').write_text(deployed + '\n')

    def run_script(self, *args, cwd=None):
        run = subprocess.run(['bash', str(self.repo / 'scripts/split/hosted.sh'), *args], cwd=cwd or self.repo, capture_output=True,
                             text=True, stdin=subprocess.DEVNULL, env={**os.environ, 'DEVFLOW_HOSTED_STATE': str(self.state),
                             'FAKE': str(self.fake), 'PATH': f"{self.fake / 'bin'}:{os.environ['PATH']}"})
        return run.returncode, run.stdout + run.stderr

    def head(self):
        return self.git('rev-parse', '--short=12', 'HEAD')

    def current(self):
        return (self.state / 'current').read_text().strip()

    def log(self):
        return (self.fake / 'log').read_text()

    def works(self, *args):
        code, output = self.run_script(*args)
        self.assertEqual(code, 0, output)
        return output

    def stops(self, *args, says=(), following=None):
        """The command fails, says what is true now and names exactly one next command, which this returns."""
        code, output = self.run_script(*args)
        self.assertNotEqual(code, 0, output)
        for text in says:
            self.assertIn(text, output)
        lines = [line for line in output.splitlines() if 'Next: ' in line]
        self.assertEqual(len(lines), 1, output)
        if following:
            self.assertIn(following, lines[0].partition('Next: ')[2])
        return output


class UpgradeTests(Flow):
    def test_upgrade_and_rollback(self):
        self.works('upgrade', self.new)
        self.assertEqual((self.head(), self.current()), (self.new, self.new))
        self.assertRegex(self.log(), f'recovery backup .*/{self.old}-before-{self.new}-')
        self.works('rollback', self.old)
        self.assertEqual((self.head(), self.current()), (self.old, self.old))
        self.assertIn('stop web', self.log())
        self.assertFalse((self.state / 'drained').exists())

    def test_a_failed_backup_brings_the_old_release_back(self):
        self.answer(recovery='')
        self.stops('upgrade', self.new, says=['runs again', 'no data was changed'], following='repeat the upgrade')
        self.assertTrue((self.fake / 'web').exists())
        self.assertEqual((self.head(), self.current()), (self.old, self.old))

    def test_a_failed_backup_and_no_restart_says_so(self):
        self.answer(recovery='', broken='up -d --wait --wait-timeout 240 board\n')
        self.stops('upgrade', self.new, says=['The app is closed'], following='hosted.sh up')
        self.answer(broken='')
        self.works('up')

    def test_a_release_that_refuses_the_settings_never_closes_the_app(self):
        self.git('checkout', '-q', self.new)
        refusing = self.commit('refusing')
        self.at(self.new, deployed=self.new)
        self.stops('upgrade', refusing, says=['The app is open', 'Nothing was changed'])
        self.assertNotIn('recovery backup', self.log())
        self.assertEqual(self.git('worktree', 'list').count('\n'), 0)

    def test_an_older_commit_is_not_an_upgrade(self):
        self.at(self.new, deployed=self.new)
        code, output = self.run_script('upgrade', self.old)
        self.assertNotEqual(code, 0)
        self.assertIn(f'hosted.sh rollback {self.old}', output)

    def test_a_half_finished_upgrade_leads_back(self):
        self.answer(broken='up -d --wait --wait-timeout 240 board\n')
        self.stops('upgrade', self.new, says=['The app is closed', f'{self.old}-before-{self.new}-'],
                   following=f'hosted.sh rollback {self.old}')
        self.assertEqual((self.head(), self.current()), (self.new, self.old))
        self.stops('up', following=f'rollback {self.old}')
        self.stops('backup', following=f'rollback {self.old}')
        self.assertIn(f'Next: scripts/split/hosted.sh rollback {self.old}', self.works('status'))
        self.answer(broken='')
        self.works('rollback', self.old)
        self.assertEqual((self.head(), self.current()), (self.old, self.old))


class RollbackTests(Flow):
    def setUp(self):
        super().setUp()
        self.at(self.new, deployed=self.new)
        (self.state / 'upgrade').write_text(f'{self.old} {self.new} the-set\n')

    def refused(self, says, following=None):
        output = self.stops('rollback', self.old, says=[says, 'The app is closed'], following=following or f'rollback {self.old}')
        self.assertEqual((self.head(), self.current()), (self.new, self.new))
        self.assertNotRegex(self.log(), f'{self.old} compose .* up ')
        return output

    def test_no_answer_is_never_an_empty_queue(self):
        for broken in ('exec -T rabbitmq', 'split_transport_deliveries', 'to_regclass', 'split_transport_quarantine'):
            with self.subTest(broken=broken):
                self.answer(broken=broken + '\n')
                self.refused('nobody knows whether events are left')

    def test_a_half_answer_is_never_an_empty_queue(self):
        for name, content in (('queues', ''), ('queues', 'other\t0\n'), ('queues', 'devflow.split.q.ai\t\n'), ('pending', ''), ('held', '')):
            with self.subTest(name=name, content=content):
                kept = (self.fake / name).read_text()
                self.answer(**{name: content})
                self.refused('nobody knows whether events are left')
                self.answer(**{name: kept})

    def test_waiting_events_are_counted(self):
        self.answer(queues='devflow.split.q.ai\t3\n')
        self.refused('0 event(s) unsent, 3 queued', following='restore the-set')
        self.answer(queues='devflow.split.q.ai\t0\n', held='1\n')
        self.refused('4 parked or quarantined, and the older version may not know them. Replay')

    def test_after_down_the_deployed_release_starts_behind_the_closed_app(self):
        self.works('down')
        self.works('rollback', self.old)
        self.assertRegex(self.log(), f'{self.new} compose .*up -d --wait --wait-timeout 160 postgres rabbitmq')
        self.assertRegex(self.log(), f'{self.new} compose .*up -d --no-deps .*board')

    def test_open_erasures_are_a_warning_and_never_a_refusal(self):
        for table, jobs, broken, expected in (('0', '', '', None), ('1', '0', '', None), ('1', '3', '', 'WARNING: 3 deletion(s)'),
                                              ('1', '', '', 'WARNING: it is unknown'), ('1', '3', 'devflow_auth', 'WARNING: it is unknown')):
            with self.subTest(table=table, jobs=jobs, broken=broken):
                self.at(self.new, deployed=self.new)
                self.answer(erasure_table=table + '\n', erasure_jobs=jobs + '\n', broken=broken + '\n')
                output = self.works('rollback', self.old)
                self.assertIn(expected, output) if expected else self.assertNotIn('WARNING', output)
                self.assertEqual(self.current(), self.old)

    def test_an_older_release_that_can_erase_gets_no_warning(self):
        (self.repo / 'backend/service-auth').mkdir(parents=True)
        (self.repo / 'backend/service-auth/V78.sql').write_text('CREATE TABLE split_erasure_jobs')
        self.old, self.new = self.commit('can erase'), self.commit('newer')
        self.at(self.new, deployed=self.new)
        self.answer(erasure_table='1\n', erasure_jobs='3\n')
        self.assertNotIn('WARNING', self.works('rollback', self.old))

    def test_a_missing_broker_stops_the_rollback(self):
        self.answer(broken='postgres rabbitmq\n')
        self.refused('see the last line above')

    def test_a_rollback_cut_short_goes_on_without_the_newer_events(self):
        self.answer(broken='up -d --wait --wait-timeout 240 gitci\n')
        self.stops('rollback', self.old, says=['The app is closed'], following=f'rollback {self.old}')
        self.assertEqual((self.head(), self.current()), (self.old, self.new))
        self.assertIn(f'Next: scripts/split/hosted.sh rollback {self.old}', self.works('status'))
        self.answer(broken='')
        self.works('rollback', self.old)
        self.assertEqual(self.current(), self.old)

    def test_a_checkout_by_hand_does_not_skip_the_wait(self):
        self.at(self.old, deployed=self.new)
        self.stops('rollback', self.old, says=['its events were not checked'], following=f'git checkout --detach {self.new}')

    def test_close_keeps_the_services(self):
        self.works('close')
        self.assertFalse((self.fake / 'web').exists())
        self.works('rollback', self.old)


class RestoreTests(Flow):
    def make_set(self, release):
        (self.state / 'backups/x').mkdir()
        (self.state / 'backups/x/data.hmac').write_text('')
        self.answer(volumes='')
        (self.state / 'backups/x/commit').write_text(self.git('rev-parse', release) + '\n')

    def test_the_needed_commit_is_named_before_anything_else(self):
        self.make_set(self.new)
        self.stops('restore', 'x', following='git checkout --detach ' + self.git('rev-parse', self.new))
        self.assertNotIn('recovery', self.log())

    def test_a_restore_ends_with_the_running_release(self):
        self.make_set(self.old)
        (self.state / 'current').unlink()
        self.works('restore', 'x')
        self.assertEqual(self.current(), self.old)

    def test_every_failure_names_the_way_on(self):
        self.make_set(self.old)
        self.answer(recovery='')
        self.stops('restore', 'x', following='hosted.sh restore x')
        self.stops('up', says=['does not hold the restored data'], following='hosted.sh restore x')
        self.answer(containers='id\n')
        self.stops('restore', 'x', says=['not empty'], following='COMPOSE_PROJECT_NAME=')
        (self.state / 'restoring-stage').write_text('verified\n')
        self.stops('restore', '--resume', following='restore --resume (add --accept-source-loss')
        for command in (('up',), ('backup',), ('upgrade', self.new), ('rollback', self.new)):
            self.stops(*command, following='restore --resume')
        self.at(self.new, deployed=self.old)
        self.stops('restore', '--resume', following=f'git checkout --detach {self.old}')
        self.at(self.old, deployed=self.old)
        (self.fake / 'recovery').unlink()
        self.works('restore', '--resume', '--accept-source-loss')
        self.assertIn('recovery restore --resume --accept-source-loss', self.log())
        self.assertFalse((self.state / 'restoring').exists())

    def test_a_restore_that_had_started_only_starts_again(self):
        self.answer(containers='id\n', record='devflow-split-restore:started:1:2:3')
        (self.state / 'restoring').write_text(f'devflow-hosted {self.old} x\n')
        self.works('restore', '--resume')
        self.assertNotIn('recovery restore', self.log())

    def test_an_incomplete_set_is_refused(self):
        self.make_set(self.old)
        (self.state / 'backups/x/data.hmac').unlink()
        self.assertIn('no complete set', self.run_script('restore', 'x')[1])


class LockTests(Flow):
    def test_a_backup_never_runs_into_another_command(self):
        with open(self.state / 'lock', 'a') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            for command in (('backup',), ('upgrade', self.new), ('rollback', self.new), ('up',), ('restore', 'x'), ('down',)):
                self.stops(*command, says=['another hosted.sh command is running'], following='wait')
            self.assertIn('is running now', self.works('status'))
            self.assertNotIn('recovery', self.log())
            self.works('close')
        self.works('upgrade', self.new)  # Goes on in a second process under the same lock.
        self.works('backup')


class ChangedFileTests(Flow):
    def test_only_the_service_of_a_changed_file_is_created_again(self):
        self.answer(mounts=json.dumps([{'State': {'StartedAt': '2020-01-01T00:00:00Z'},
                                        'Config': {'Labels': {'com.docker.compose.service': 'auth'}},
                                        'Mounts': [{'Type': 'bind', 'Source': str(self.state / 'secrets/admin')}]}]))
        self.works('up')
        self.assertEqual(re.findall(r'--force-recreate (.*)', self.log()), ['auth'])


class FileArgumentTests(Flow):
    def test_files_are_relative_to_the_caller(self):
        for name in ('chain.pem', 'key.pem'):
            (self.fake / name).write_text(name)
        code, output = self.run_script('certificate', 'chain.pem', 'key.pem', cwd=self.fake)
        self.assertEqual(code, 0, output)
        self.assertEqual((self.state / 'secrets/tls_privkey').read_text(), 'key.pem')
        code, output = self.run_script('save', 'images.tar.gz', cwd=self.fake)
        self.assertEqual(code, 0, output)
        self.assertTrue((self.fake / 'images.tar.gz').exists())


class StaleMountTests(unittest.TestCase):
    def container(self, name, *mounts):
        return {'State': {'StartedAt': '2026-12-29T01:00:00.123456789Z'}, 'Config': {'Labels': {'com.docker.compose.service': name}},
                'Mounts': [{'Type': kind, 'Source': source} for kind, source in mounts]}

    def test_only_a_file_changed_after_the_start_counts(self):
        start = stale_mounts.seconds('2026-12-29T01:00:00.123456789Z')
        times = {'/early': start - 1, '/late': start + 1}
        containers = [self.container('auth', ('bind', '/early'), ('bind', '/late')), self.container('ai', ('bind', '/early')),
                      self.container('postgres', ('volume', '/late'))]
        self.assertEqual(stale_mounts.stale(containers, times.__getitem__), ['auth'])

    def test_a_changed_file_restarts_only_its_services(self):
        with tempfile.TemporaryDirectory() as folder, mock.patch.object(stale_mounts, 'seconds', return_value=0):
            self.assertEqual(stale_mounts.stale([self.container('auth', ('bind', folder)), self.container('ai', ('bind', '/missing/x'))]),
                             ['auth'])


if __name__ == '__main__':
    unittest.main()
