import unittest
from history import check


class HistoryTests(unittest.TestCase):
    def test_reject_invalid_histories(self):
        roots = ['app', 'service-auth', 'service-board', 'service-gitci', 'service-ai', 'service-notification']
        files = [f'backend/{root}/src/main/resources/db/migration/V{i}__init.sql'
                 for i, root in enumerate(roots, 1)]
        current = dict.fromkeys(files, b'a')
        old = {files[0]: b'a'}
        check(old, current)
        for invalid in [{**current, files[0]: b'b'}, dict.fromkeys(files[:-1], b'a'),
                        {**current, files[-1].replace('V6', 'V1'): b'x'},
                        {**current, files[-1].replace('V6', 'V8'): b'x'},
                        {**current, files[-1].replace('V6', 'sub/V7'): b'x'},
                        {**current, files[-1].replace('service-notification', 'gateway').replace('V6', 'V7'): b'x'}]:
            with self.subTest(paths=list(invalid)), self.assertRaises(ValueError):
                check(old, invalid)
