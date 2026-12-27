import json
import os
from pathlib import Path
import tempfile
import unittest
import uuid
import zlib

import recovery

E1, E2, E3, E4 = (str(uuid.UUID(int=n)) for n in range(1, 5))


class FakeStack:
    def __init__(self, running=(), leftovers=(), restore_state=''):
        self.running_services, self.leftovers, self.statements = list(running), list(leftovers), []
        self.restore_state, self.composed = restore_state, []

    def running(self):
        return self.running_services

    def project_resources(self):
        return self.leftovers

    def sql(self, owner, statement):
        self.statements.append((owner, statement))
        return self.restore_state if 'shobj_description' in statement else ''

    def compose(self, *args):
        self.composed.append(args)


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


class ReconcileTests(unittest.TestCase):
    def test_only_unaccounted_confirmed_deliveries_are_missing(self):
        confirmed = {'board': [(E1, 'notification'), (E2, 'notification'), (E2, 'ai')],
                     'gitci': [(E3, 'board'), (E4, 'ai')], 'ai': []}
        accounted = {'board': {E3}, 'ai': {E4}, 'notification': {E1, E2}}
        self.assertEqual(recovery.find_missing(confirmed, accounted), [('board', E2, 'ai')])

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

    def test_resume_requires_a_verified_restore(self):
        for state in ('', recovery.RESTORE_PENDING):
            with self.subTest(state=state):
                stack = FakeStack(running=['postgres'], restore_state=state)
                with self.assertRaisesRegex(recovery.Refused, 'verified restore'):
                    recovery.resume(stack, 'alice', 'r')
                self.assertEqual(stack.composed, [])
                self.assertFalse([s for _, s in stack.statements if 'UPDATE' in s or 'INSERT' in s])

    def test_resume_starts_a_verified_restore(self):
        stack = FakeStack(running=['postgres'], restore_state=recovery.RESTORE_VERIFIED)
        recovery.resume(stack, 'alice', 'r')
        self.assertEqual([args[0] for args in stack.composed], ['up'])


if __name__ == '__main__':
    unittest.main()
