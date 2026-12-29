import hashlib
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import uuid
import zlib

import recovery

E1, E2, E3, E4 = (str(uuid.UUID(int=n)) for n in range(1, 5))


class FakeStack:
    """Answers a query by the first key found in it, and keeps the database comment like PostgreSQL."""
    hosted = False

    def __init__(self, running=(), leftovers=(), answers=None):
        self.running_services, self.leftovers, self.statements = list(running), list(leftovers), []
        self.answers, self.composed, self.comment = answers or {}, [], ''

    def running(self):
        return self.running_services

    def project_resources(self):
        return self.leftovers

    def sql(self, owner, statement):
        self.statements.append((owner, statement))
        if statement.startswith('COMMENT ON DATABASE'):
            self.comment = statement.split("'")[1]
            return ''
        if 'shobj_description' in statement:
            return self.comment
        return next((answer for key, answer in self.answers.items() if key in statement), '')

    def compose(self, *args, **_):
        self.composed.append(args)

    def set_login(self, allowed):
        self.composed.append(('login', allowed))


class ArchiveTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.key = self.write_key('key', 'a' * 64)
        self.dump = self.root / 'auth.dump'
        self.dump.write_bytes(b'CANARY-ROW' * 100)

    def write_key(self, name, value, mode=0o600):
        path = self.root / name
        path.write_text(value + '\n')
        path.chmod(mode)
        return path

    def seal(self, name='set'):
        target = self.root / name
        recovery.seal({'set_id': 'x'}, {'auth.dump': self.dump}, self.key, target)
        return target

    def open(self, target, key=None):
        work = Path(tempfile.mkdtemp(dir=self.root))
        return recovery.open_set(target, key or self.key, work), work

    def test_round_trip_is_encrypted(self):
        target = self.seal()
        self.assertNotIn(b'CANARY-ROW', (target / 'data.enc').read_bytes())
        manifest, work = self.open(target)
        self.assertEqual(manifest['set_id'], 'x')
        self.assertEqual((work / 'auth.dump').read_bytes(), self.dump.read_bytes())

    def test_tampered_archive_and_wrong_key_are_refused_before_extraction(self):
        target = self.seal()
        with self.assertRaisesRegex(recovery.Refused, 'authentication'):
            self.open(target, self.write_key('other', 'b' * 64))
        data = bytearray((target / 'data.enc').read_bytes())
        data[len(data) // 2] ^= 1
        (target / 'data.enc').write_bytes(data)
        with self.assertRaisesRegex(recovery.Refused, 'authentication'):
            self.open(target)

    def test_existing_set_is_never_overwritten(self):
        target = self.seal()
        before = (target / 'data.enc').read_bytes()
        with self.assertRaisesRegex(recovery.Refused, 'already exists'):
            self.seal()
        self.assertEqual((target / 'data.enc').read_bytes(), before)

    def test_key_file_must_be_private_and_long(self):
        for path in (self.write_key('short', 'abc'), self.write_key('open', 'c' * 64, 0o644)):
            with self.assertRaises(recovery.Refused):
                recovery.load_key(path)


class HistoryTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for owner in recovery.OWNERS:
            folder = self.root / f'backend/service-{owner}/src/main/resources/db/migration'
            folder.mkdir(parents=True)
            (folder / f'V9__{owner}.sql').write_bytes(b'\xef\xbb\xbfSELECT 1;\r\nSELECT 2;\n')
        checksum = zlib.crc32(b'SELECT 1;SELECT 2;')
        checksum -= (1 << 32) if checksum >= 1 << 31 else 0
        self.databases = {owner: {'history': [{'version': '9', 'script': f'V9__{owner}.sql',
                                               'checksum': checksum, 'success': True}]}
                          for owner in recovery.OWNERS}

    def test_matching_history_passes(self):
        recovery.check_history(self.databases, self.root)

    def test_mismatched_history_is_refused(self):
        for change in ({'checksum': 1}, {'version': '10'}, {'success': False}):
            with self.subTest(change=change):
                databases = json.loads(json.dumps(self.databases))
                databases['gitci']['history'][0].update(change)
                with self.assertRaisesRegex(recovery.Refused, 'gitci'):
                    recovery.check_history(databases, self.root)
        del self.databases['ai']
        with self.assertRaises(recovery.Refused):
            recovery.check_history(self.databases, self.root)

    def test_only_a_public_host_may_keep_the_migrations_of_a_newer_release(self):
        newer = {'version': '12', 'script': 'V12__later.sql', 'checksum': 5, 'success': True}
        self.databases['gitci']['history'].append(newer)
        with self.assertRaisesRegex(recovery.Refused, 'gitci'):
            recovery.check_history(self.databases, self.root)
        with mock.patch('sys.stdout'):
            recovery.check_history(self.databases, self.root, allow_newer=True)
        for change in ({'success': False}, {'version': '8'}):  # Failed, or slipped in below the newest known one.
            self.databases['gitci']['history'][1] = {**newer, **change}
            with self.subTest(change=change), self.assertRaisesRegex(recovery.Refused, 'gitci'):
                recovery.check_history(self.databases, self.root, allow_newer=True)


class ReconcileTests(unittest.TestCase):
    def test_only_unaccounted_confirmed_deliveries_are_missing(self):
        confirmed = {'board': [(E1, 'notification'), (E2, 'notification'), (E2, 'ai')],
                     'gitci': [(E3, 'board'), (E4, 'ai')], 'ai': []}
        accounted = {'board': {E3}, 'ai': {E4}, 'notification': {E1, E2}}
        self.assertEqual(recovery.find_missing(confirmed, accounted), [('board', E2, 'ai')])

    def test_a_task_removal_that_gitci_never_received_is_published_again(self):
        def stack(receipts):
            return FakeStack(answers={"d.status = 'CONFIRMED'": f'{E1}|gitci|CONFIRMED|1',
                                      "consumer = 'gitci'": receipts})
        self.assertIn(('board', E1, 'gitci'), recovery.find_unsettled(stack(''))[0])
        self.assertNotIn(('board', E1, 'gitci'), recovery.find_unsettled(stack(E1))[0])

    def test_a_failed_sibling_keeps_its_parent_failed(self):
        for producer in ('board', 'gitci', 'ai'):
            sql = recovery.requeue_sql(producer, [(E1, 'notification')], 'alice', 'r', E4)
            parents = [line for line in sql.split(';') if "SET status = 'PENDING'" in line and '_deliveries d' not in line]
            self.assertTrue(parents)
            for statement in parents:
                self.assertIn("status = 'QUARANTINED'", statement)

    def test_an_exhausted_publish_lease_is_requeued(self):
        stack = FakeStack(answers={'attempt_count >= 5': f'{E1}|notification|PENDING|1'})
        missing, orphans = recovery.find_unsettled(stack)
        self.assertIn(('board', E1, 'notification'), missing)
        self.assertEqual(orphans, [])
        self.assertIn("status = 'PENDING' AND d.attempt_count >= 5",
                      recovery.requeue_sql('board', [(E1, 'notification')], 'alice', 'r', E4))

    def test_a_delivery_without_its_source_row_is_closed_and_not_requeued(self):
        stack = FakeStack(answers={'git_domain_event_outbox': f'{E1}|board|CONFIRMED|0\n{E2}|board|PENDING|0'})
        missing, orphans = recovery.find_unsettled(stack)
        self.assertEqual(missing, [])
        self.assertEqual(orphans, [(E1, 'board'), (E2, 'board')])
        sql = recovery.close_orphans_sql(orphans, 'alice', 'r', E4)
        self.assertIn('RECONCILE_SOURCE_DELETED', sql)
        self.assertIn("status = 'QUARANTINED'", sql)

    def test_giving_up_a_deleted_source_needs_consent(self):
        stack = FakeStack(answers={'git_domain_event_outbox': f'{E1}|board|CONFIRMED|0'})
        with self.assertRaisesRegex(recovery.Refused, 'accept-source-loss'):
            recovery.reconcile(stack, apply=True, operator='alice', reason='r')
        self.assertFalse([s for _, s in stack.statements if 'UPDATE' in s])

    def test_two_sources_with_one_id_are_refused(self):
        stack = FakeStack(answers={'git_domain_event_outbox': f'{E1}|board|CONFIRMED|2'})
        with self.assertRaisesRegex(recovery.Refused, 'Ambiguous'):
            recovery.find_unsettled(stack)

    def test_unknown_destination_fails_closed(self):
        with self.assertRaises(recovery.Refused):
            recovery.find_missing({'board': [(E1, 'auth')]}, {})

    def test_requeue_keeps_identity_and_audits(self):
        sql = recovery.requeue_sql('board', [(E1, 'ai')], 'alice', 'broker lost', E4)
        for fragment in ("SET LOCAL ROLE board_runtime", "status = 'PENDING'", "status = 'CONFIRMED'",
                         'split_transport_replay_audit', 'RECONCILE_REQUEUED', E1, 'split_transport_outbox'):
            self.assertIn(fragment, sql)
        for column in ('sequence_number', 'DELETE', 'INSERT INTO split_transport_deliveries'):
            self.assertNotIn(column, sql)
        gitci = recovery.requeue_sql('gitci', [(E1, 'ai')], 'alice', 'broker lost', E4)
        for table in ('git_domain_event_outbox', 'ci_failure_event_outbox', 'split_ci_task_failed_intents'):
            self.assertIn(table, gitci)

    def test_requeue_rejects_injected_values(self):
        with self.assertRaises(ValueError):
            recovery.requeue_sql('board', [("'; DROP TABLE x;--", 'ai')], 'alice', 'r', E4)
        with self.assertRaises(recovery.Refused):
            recovery.requeue_sql('board', [(E1, 'ai')], "a'b", 'r', E4)

    def test_apply_is_refused_while_services_run(self):
        stack = FakeStack(running=['postgres', 'board'])
        with self.assertRaisesRegex(recovery.Refused, 'board'):
            recovery.reconcile(stack, apply=True, operator='alice', reason='r')
        self.assertEqual(stack.statements, [])

    def test_dry_run_only_reads(self):
        stack = FakeStack(running=['postgres', 'board'])
        self.assertEqual(recovery.reconcile(stack, apply=False, operator='alice', reason='r'), [])
        self.assertTrue(stack.statements)
        self.assertFalse([s for _, s in stack.statements if 'UPDATE' in s or 'INSERT' in s])


class TargetTests(unittest.TestCase):
    def test_non_empty_target_is_refused(self):
        with self.assertRaisesRegex(recovery.Refused, 'not empty'):
            recovery.require_empty_target(FakeStack(leftovers=['volume:p_pgdata']))
        recovery.require_empty_target(FakeStack())

    def test_a_restore_must_not_find_existing_owner_databases(self):
        stack = FakeStack(answers={'pg_database': 'devflow_auth'})
        with self.assertRaisesRegex(recovery.Refused, 'already holds'):
            recovery.require_no_owner_databases(stack)
        recovery.require_no_owner_databases(FakeStack())


class BackupTests(unittest.TestCase):
    def test_the_stopped_containers_start_again_without_compose(self):
        stack = FakeStack(running=['postgres', 'web', 'gateway', 'auth'], answers={'pg_database_size': '1'})
        stack.check_mounted_key = stack.settle = lambda *_: None
        stack.containers = lambda services: [name + '-id' for name in services]
        stack.start_again = lambda containers: stack.composed.append(('start_again', *sorted(containers)))
        with tempfile.TemporaryDirectory() as temp, \
                mock.patch.object(recovery, 'load_key', return_value=b'k'), \
                mock.patch.object(recovery, 'read_gitci_key', return_value=b'g'), \
                mock.patch.object(recovery, '_require_no_sessions', side_effect=recovery.Refused('busy')), \
                mock.patch('sys.stdout'), self.assertRaisesRegex(recovery.Refused, 'busy'):
            recovery.backup(stack, Path(temp) / 'set', None)
        self.assertEqual([args[0] for args in stack.composed], ['stop', 'login', 'login', 'start_again'])
        self.assertEqual(stack.composed[-1][1:], ('auth-id', 'gateway-id'))

    def test_starting_again_waits_for_health_and_names_what_is_not(self):
        answers = iter(['/p-auth-1 starting\n/p-gateway-1 healthy\n', '/p-auth-1 healthy\n/p-gateway-1 healthy\n'])
        with mock.patch.dict(os.environ, COMPOSE_PROJECT_NAME='p', SPLIT_SECRETS='/nowhere'), \
                mock.patch.object(recovery.subprocess, 'run', return_value=mock.Mock(returncode=0)) as run, \
                mock.patch.object(recovery.time, 'sleep'), \
                mock.patch.object(recovery.subprocess, 'check_output', side_effect=lambda *_, **__: next(answers)):
            recovery.Stack().start_again(['a', 'b'])
            self.assertEqual(run.call_args.args[0], ['docker', 'start', 'a', 'b'])
            self.assertTrue(run.call_args.kwargs['start_new_session'])
            run.return_value.returncode = 1
            with self.assertRaisesRegex(recovery.Refused, 'could not start'):
                recovery.Stack().start_again(['a'])
        with mock.patch.dict(os.environ, COMPOSE_PROJECT_NAME='p', SPLIT_SECRETS='/nowhere'), \
                mock.patch.object(recovery.subprocess, 'run', return_value=mock.Mock(returncode=0)), \
                mock.patch.object(recovery.time, 'monotonic', side_effect=[0, 161]), \
                mock.patch.object(recovery.subprocess, 'check_output', return_value='/p-auth-1 unhealthy\n'), \
                self.assertRaisesRegex(recovery.Refused, 'p-auth-1'):
            recovery.Stack().start_again(['a'])


class PublicHostTests(unittest.TestCase):
    """Backup and restore of compose.split.hosted.yml, with everything but Docker being real."""
    COMMIT, OTHER = 'a' * 40, 'b' * 40

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.key = self.folder / 'key'
        self.key.write_text('k' * 40)
        self.key.chmod(0o600)
        (self.folder / 'gitci_key').write_text('g')
        facts = {'history': [], 'counts': {}, 'contents': {}, 'inventory': {}, 'privileges': ''}
        self.commit, self.allowed, self.volume = self.COMMIT, [], [b'files']
        for name, value in (('facts', lambda *_: facts), ('_require_no_sessions', lambda *_: None),
                            ('checkout_commit', lambda: self.commit), ('resume', mock.Mock()),
                            ('check_history', lambda _, allow_newer=False: self.allowed.append(allow_newer)),
                            ('object_facts', lambda _, path: {'present': True, 'objects': 1, 'sha256': Path(path).read_text(),
                                                              'attachments_without_object': 0})):
            patch = mock.patch.object(recovery, name, value)
            patch.start()
            self.addCleanup(patch.stop)
        for stream in ('stdout', 'stderr'):
            patch = mock.patch('sys.' + stream)
            patch.start()
            self.addCleanup(patch.stop)

    def stack(self, hosted=True, leftovers=()):
        test = self

        class Stack(FakeStack):
            def compose(self, *args, stdout=None, **options):
                self.composed.append(args)
                if 'pg_dump' in args:
                    stdout.write(b'dump')
                return mock.Mock(stdout=b'8\t/data' if 'du' in args else b'')

            def volume_tar(self, *args, stdout=None, **_):
                self.composed.append(('volume', args[0]))
                if stdout:
                    stdout.write(test.volume.pop(0))

        Stack.hosted = hosted
        stack = Stack(['postgres', *recovery.RELEASED], leftovers, {'pg_database_size': '4096'})
        stack.secrets, stack.project = self.folder, 'p'
        stack.check_mounted_key = stack.settle = lambda *_: None
        stack.containers = lambda services: list(services)
        stack.start_again = lambda containers: stack.composed.append(('start_again', *containers))
        return stack

    def backup(self, **options):
        stack = self.stack()
        recovery.backup(stack, self.folder / 'set', self.key, **options)
        return stack

    def restore(self, **options):
        stack = self.stack(**options)
        recovery.restore(stack, self.folder / 'set', self.key, False, 'operator', 'reason')
        return stack

    def test_a_backup_closes_the_door_and_the_storage_before_it_copies(self):
        composed = self.backup().composed
        stop = composed.index(('stop', *recovery.RELEASED))
        self.assertLess(stop, composed.index(('volume', '-cf')))
        self.assertIn(('start_again', *recovery.RELEASED), composed)
        self.assertEqual((self.folder / 'set/commit').read_text(), self.COMMIT + '\n')

    def test_a_set_is_only_restored_with_its_own_commit(self):
        self.backup()
        self.commit, self.volume = self.OTHER, [b'files']
        with self.assertRaisesRegex(recovery.Refused, f'git checkout --detach {self.COMMIT}'):
            self.restore()
        self.commit = self.COMMIT
        self.restore()
        recovery.resume.assert_called_once()

    def test_containers_of_another_release_are_not_backed_up(self):
        stack = self.stack()
        stack.compose = lambda *args, **_: mock.Mock(stdout=b'id')
        with mock.patch.object(recovery.subprocess, 'check_output', return_value='devflow-split-board:0123456789ab sha256:1\n'), \
                self.assertRaisesRegex(recovery.Refused, 'devflow-split-board:0123456789ab'):
            recovery.release_facts(stack)
        with mock.patch.object(recovery.subprocess, 'check_output', return_value='devflow-split-board:aaaaaaaaaaaa sha256:1\n'):
            self.assertEqual(recovery.release_facts(stack),
                             {'commit': self.COMMIT, 'images': {'devflow-split-board:aaaaaaaaaaaa': 'sha256:1'}})

    def test_different_attachments_after_a_restore_keep_the_services_down(self):
        self.backup()
        self.volume = [b'other']
        with self.assertRaisesRegex(recovery.Refused, 'attachments differ'):
            self.restore()
        recovery.resume.assert_not_called()

    def test_the_demo_stack_accepts_no_newer_migration_and_no_attachments(self):
        self.backup()
        self.allowed.clear()
        with self.assertRaisesRegex(recovery.Refused, 'hosted.sh'):
            self.restore(hosted=False)
        self.assertEqual(self.allowed, [False])

    def test_too_little_space_stops_nothing(self):
        with mock.patch.object(recovery.shutil, 'disk_usage', return_value=mock.Mock(free=1 << 20)):
            stack = self.stack()
            with self.assertRaisesRegex(recovery.Refused, 'MiB free'):
                recovery.backup(stack, self.folder / 'set', self.key)
            self.assertFalse([args for args in stack.composed if args[0] in ('stop', 'login')])
            self.assertFalse((self.folder / 'set').exists())
        self.backup()
        with mock.patch.object(recovery.shutil, 'disk_usage', return_value=mock.Mock(free=1 << 20)):
            stack = self.stack()
            with self.assertRaisesRegex(recovery.Refused, 'MiB free'):
                recovery.restore(stack, self.folder / 'set', self.key, False, 'operator', 'reason')
            self.assertEqual(stack.composed, [])

    def test_plain_dumps_stay_in_the_private_directory_and_leftovers_are_removed(self):
        stack = self.stack()
        stack.secrets = self.folder / 'secrets'
        (self.folder / 'tmp/crashed').mkdir(parents=True)
        self.addCleanup(setattr, tempfile, 'tempdir', tempfile.tempdir)
        recovery.private_temp(stack)
        self.assertEqual(tempfile.gettempdir(), str(self.folder / 'tmp'))
        self.assertEqual((list((self.folder / 'tmp').iterdir()), (self.folder / 'tmp').stat().st_mode & 0o777), ([], 0o700))


    def test_main_uses_the_private_directory_on_a_public_host_only(self):
        for hosted in (True, False):
            with self.subTest(hosted=hosted), mock.patch.object(recovery, 'Stack') as stack, \
                    mock.patch.object(recovery, 'project_lock') as lock, mock.patch.object(recovery, 'handle_signals'), \
                    mock.patch.object(recovery, 'private_temp') as private, mock.patch.object(recovery, 'run', return_value=0) as run:
                stack.return_value.hosted = hosted
                calls = mock.Mock()
                for name, one in (('lock', lock.return_value.__enter__), ('private', private), ('run', run)):
                    calls.attach_mock(one, name)
                recovery.main(['reopen'])
                self.assertEqual([call[0] for call in calls.mock_calls], ['lock', *(['private'] if hosted else []), 'run'])

    def test_a_set_names_its_commit_before_it_is_complete(self):
        def seal(*_, **__):
            self.assertTrue((self.folder / 'set/commit').exists())
            raise recovery.Refused('sealed')
        with mock.patch.object(recovery, 'seal', seal), self.assertRaisesRegex(recovery.Refused, 'sealed'):
            self.backup()

    def test_reopening_lets_only_locked_out_services_in(self):
        stack = self.stack()
        stack.answers['NOT rolcanlogin'] = 'board_runtime\nai_migration'
        recovery.reopen(stack)
        self.assertEqual(stack.statements[-1], ('postgres', 'ALTER ROLE board_runtime LOGIN; ALTER ROLE ai_migration LOGIN;'))
        stack = self.stack()
        recovery.reopen(stack)
        self.assertNotIn('ALTER', str(stack.statements))
        for state, refused in (('pending', True), ('verified', True), ('reconciled', True), ('started', False)):
            stack = self.stack()
            stack.comment = f'devflow-split-restore:{state}:1:2:3'
            with self.subTest(state=state):
                if refused:
                    self.assertRaisesRegex(recovery.Refused, 'not complete', recovery.reopen, stack)
                else:
                    recovery.reopen(stack)

    def test_the_stage_is_noted_for_a_public_host(self):
        stack = self.stack()
        stack.secrets = self.folder / 'secrets'
        recovery.save_record(stack, 'verified', '1', '2', '3')
        self.assertEqual((self.folder / 'restoring-stage').read_text(), 'verified\n')


class ResumeTests(unittest.TestCase):
    """The record is single use and bound to the restored data and the GitCI key."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.key = Path(temp.name) / 'gitci_key'
        self.key.write_text('k' * 44)
        self.stack = FakeStack(running=['postgres'])
        self.stack.secrets = Path(temp.name)
        self.digest = 'f' * 64
        patcher = mock.patch.object(recovery, 'state_digest', lambda stack: self.digest)
        patcher.start()
        self.addCleanup(patcher.stop)

    def record(self, state):
        key = hashlib.sha256(self.key.read_bytes()).hexdigest()
        recovery.save_record(self.stack, state, 'set-1', self.digest, key)

    def assert_refused(self, message):
        self.stack.composed.clear()
        with self.assertRaisesRegex(recovery.Refused, message):
            recovery.resume(self.stack, 'alice', 'r')
        self.assertEqual(self.stack.composed, [])

    def test_missing_or_pending_record_is_refused(self):
        self.assert_refused('verified restore')
        self.record('pending')
        self.assert_refused('verified restore')

    def test_verified_record_starts_the_stack_once(self):
        self.record('verified')
        recovery.resume(self.stack, 'alice', 'r')
        self.assertEqual([args[:2] for args in self.stack.composed], [('login', True), ('up', '-d')])
        self.assert_refused('verified restore')

    def test_changed_data_or_key_is_refused(self):
        self.record('verified')
        self.digest = 'e' * 64
        self.assert_refused('changed since')
        self.digest = 'f' * 64
        self.key.write_text('x' * 44)
        self.assert_refused('gitci_key')

    def test_a_resume_interrupted_before_startup_can_be_repeated_on_the_same_data(self):
        self.record('verified')
        with mock.patch.object(recovery, 'reconcile', side_effect=recovery.Refused('stopped')):
            with self.assertRaises(recovery.Refused):
                recovery.resume(self.stack, 'alice', 'r')
        good, self.digest = self.digest, 'e' * 64
        self.assert_refused('changed since')
        self.digest = good
        recovery.resume(self.stack, 'alice', 'r')

    def test_changes_after_reconciliation_are_refused(self):
        self.record('reconciled')
        self.digest = 'e' * 64
        self.assert_refused('changed since')

    def test_a_failed_startup_stops_services_and_ends_the_restore(self):
        self.record('verified')

        def compose(*args, **_):
            self.stack.composed.append(args)
            if args[0] == 'up':
                raise recovery.Refused('unhealthy')
        with mock.patch.object(self.stack, 'compose', compose), mock.patch('sys.stderr'):
            with self.assertRaisesRegex(recovery.Refused, 'unhealthy'):
                recovery.resume(self.stack, 'alice', 'r')
        self.assertEqual([args[0] for args in self.stack.composed], ['login', 'up', 'stop', 'login'])
        self.assertEqual(self.stack.composed[-1], ('login', False))
        self.assert_refused('verified restore')


class OperatorCommandTests(unittest.TestCase):
    ATTEMPT = '6f1c1b0e-0000-4000-8000-000000000001'

    def resolve(self, provisioned):
        """Return the docker arguments and what the two token files held during the call."""
        with tempfile.TemporaryDirectory() as temp:
            secrets, given = Path(temp) / 'secrets', Path(temp) / 'given'
            secrets.mkdir()
            given.write_text('from the caller')
            if provisioned:
                (secrets / 'replay_token').write_text('provisioned')
            seen = []

            class Stack(FakeStack):
                project = 'operator-test'

                def compose(self, *args, **_):
                    mounts = [value.split(':') for flag, value in zip(args, args[1:]) if flag == '-v']
                    seen.append((args, {target: Path(source).read_text() for source, target, _ in mounts}))
                    return subprocess.CompletedProcess(args, 3, b'noise\nCI_SUMMARY outcome=DENIED_403\n', b'')
            stack = Stack()
            stack.secrets = secrets
            args = recovery.argparse.Namespace(action='resolve', attempt=self.ATTEMPT, decision='pay-again',
                                               operator='tester', reason='checked usage', token_file=str(given))
            self.assertEqual(recovery.ci_summaries(stack, args), 3)
            return seen[0]

    def test_the_callers_token_is_never_the_provisioned_one(self):
        args, files = self.resolve(provisioned=True)
        self.assertEqual(files, {'/run/secrets/replay_token': 'provisioned',
                                 '/run/replay/operator_token': 'from the caller'})
        self.assertIn('SPLIT_OPERATOR_REPLAY_TOKEN_FILE=/run/secrets/replay_token', args)
        self.assertEqual(args[args.index('ci-summaries'):][:6],
                         ('ci-summaries', 'resolve', '--attempt', self.ATTEMPT, '--decision', 'pay-again'))
        self.assertEqual(args[args.index('--token-file') + 1], '/run/replay/operator_token')

    def test_without_a_provisioned_token_the_service_gets_none(self):
        args, files = self.resolve(provisioned=False)
        self.assertEqual(files, {'/run/replay/operator_token': 'from the caller'})
        self.assertFalse([arg for arg in args if 'SPLIT_OPERATOR_REPLAY_TOKEN_FILE' in str(arg)])

    def test_only_operator_commands_accept_the_web_overlay(self):
        for command, expected in ((['replay', 'ai', '--event-id', self.ATTEMPT, '--operator', 'a', '--reason', 'b',
                                    '--token-file', '/x'], True),
                                  (['ci-summaries', 'list'], True), (['reconcile'], False),
                                  (['backup', '/x', '--key-file', '/y'], False), (['restore', '--resume'], False)):
            with self.subTest(command=command[0]), mock.patch.object(recovery, 'Stack') as stack, \
                    mock.patch.object(recovery, 'run', return_value=0), \
                    mock.patch.object(recovery, 'project_lock'), mock.patch.object(recovery, 'handle_signals'):
                stack.return_value.hosted = False
                recovery.main(command)
                stack.return_value.check_policy.assert_called_once_with(allow_web=expected)


class SafetyTests(unittest.TestCase):
    def test_only_one_operation_per_project(self):
        name = 'recovery-test-' + uuid.uuid4().hex[:8]
        with recovery.project_lock(name):
            with self.assertRaisesRegex(recovery.Refused, 'Another recovery operation'):
                with recovery.project_lock(name):
                    pass
        with recovery.project_lock(name):
            pass

    def test_a_termination_signal_runs_cleanup(self):
        script = (f'import sys, tempfile, time\nsys.path.insert(0, {str(Path(recovery.__file__).parent)!r})\n'
                  'import recovery\nrecovery.handle_signals()\n'
                  'with tempfile.TemporaryDirectory() as temp:\n'
                  '    print(temp, flush=True)\n    time.sleep(30)\n')
        process = subprocess.Popen([sys.executable, '-c', script], stdout=subprocess.PIPE, text=True)
        folder = process.stdout.readline().strip()
        self.assertTrue(Path(folder).is_dir())
        process.send_signal(signal.SIGTERM)
        process.communicate(timeout=10)
        self.assertNotEqual(process.returncode, 0)
        self.assertFalse(Path(folder).exists())

    def test_a_first_signal_during_cleanup_does_not_cut_it_short(self):
        script = (f'import sys, time\nsys.path.insert(0, {str(Path(recovery.__file__).parent)!r})\n'
                  'import recovery\nrecovery.handle_signals()\n'
                  'with recovery.uninterrupted():\n'
                  '    print("cleaning", flush=True)\n    time.sleep(1)\n    print("cleaned", flush=True)\n'
                  'print("continued", flush=True)\n')
        process = subprocess.Popen([sys.executable, '-c', script], stdout=subprocess.PIPE, text=True)
        self.assertEqual(process.stdout.readline(), 'cleaning\n')
        process.send_signal(signal.SIGTERM)
        output, _ = process.communicate(timeout=10)
        self.assertEqual(output, 'cleaned\n')
        self.assertEqual(process.returncode, 128 + signal.SIGTERM)

    def test_database_errors_never_reach_the_output(self):
        failed = subprocess.CompletedProcess([], 1, b'', b'COPY users, line 1: "canary@example.com"')
        with mock.patch.dict(os.environ, {'COMPOSE_PROJECT_NAME': 'p', 'SPLIT_SECRETS': '/nonexistent'}), \
                mock.patch.object(recovery.subprocess, 'run', return_value=failed):
            with self.assertRaises(recovery.Refused) as refused:
                recovery.Stack().compose('exec', '-T', 'postgres', 'pg_restore', '-d', 'devflow_auth')
        self.assertNotIn('canary', str(refused.exception))
        self.assertIn('pg_restore', str(refused.exception))

    def test_isolation_rejects_grants_that_the_source_also_had(self):
        good = ['db|ai_runtime|t|f|f', 'db|ai_migration|t|f|f', 'db|public|f|f|f',
                'schema|public|ai_runtime|t|f', 'table|history|flyway_schema_history|ai_migration|ai_runtime|t|f|f|f|f|f|f',
                'table|public|jobs|ai_migration|ai_runtime|t|t|t|t|f|f|f',
                'sequence|public|s|ai_migration|ai_migration|t|t|t', 'sequence|public|s|ai_migration|ai_runtime|t|t|f']
        recovery.check_isolation(good, 'ai')
        for bad in ('sequence|public|s|ai_migration|ai_runtime|t|t|t', 'sequence|public|s|ai_migration|public|t|f|f',
                    'db|board_runtime|t|f|f', 'db|ai_runtime|t|t|f', 'db|ai_runtime|t|f|t',
                    'schema|public|ai_runtime|t|t', 'table|public|jobs|ai_migration|ai_runtime|t|t|t|t|t|f|f',
                    'table|history|flyway_schema_history|ai_migration|ai_runtime|t|f|t|f|f|f|f'):
            with self.subTest(bad=bad):
                with self.assertRaisesRegex(recovery.Refused, 'isolation'):
                    recovery.check_isolation(good + [bad], 'ai')


if __name__ == '__main__':
    unittest.main()
