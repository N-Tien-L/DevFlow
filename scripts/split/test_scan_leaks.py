import io
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).parent))
import scan_leaks


class LeakScanTests(unittest.TestCase):
    def test_reports_the_secret_name_without_its_value(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            root.joinpath('admin').write_text('a' * 64 + '\n')
            root.joinpath('broker').write_text('default_user = devflow\ndefault_pass = ' + 'b' * 64 + '\n')
            root.joinpath('smoke-private.der').write_bytes(bytes(range(256)))
            root.joinpath('logs').mkdir()
            values = scan_leaks.secret_values(root)
        self.assertEqual({'a' * 64: 'admin', 'b' * 64: 'broker'}, values)

        leaks = scan_leaks.find_leaks(values, {'auth logs': 'password=' + 'b' * 64, 'ai metadata': 'devflow'})
        self.assertEqual(['broker in auth logs'], leaks)
        self.assertNotIn('b' * 64, ''.join(leaks))

    def test_redacts_every_secret_from_diagnostics(self):
        output = io.StringIO()
        scan_leaks.redact({'a' * 64: 'admin'}, io.StringIO('url=postgres://x:' + 'a' * 64 + '@db\nplain\n'), output)
        self.assertEqual('url=postgres://x:[REDACTED:admin]@db\nplain\n', output.getvalue())

    def test_source_label_never_repeats_a_secret(self):
        values = {'a' * 64: 'admin'}
        self.assertEqual('auth', scan_leaks.source_label(values, 'auth', 'c' * 64))
        self.assertEqual('c' * 12, scan_leaks.source_label(values, 'x-' + 'a' * 64, 'c' * 64))
