import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import live


class Checks(unittest.TestCase):
    def test_credentials_are_data(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / ".env").write_text("export TOKEN='abc # xyz'\n")
            (root / ".devflow-oauth.env").write_text("NAME=$(whoami)\n")
            self.assertEqual(live.credentials(root, "TOKEN", "NAME"), ["abc # xyz", "$(whoami)"])
            with self.assertRaises(live.Blocked):
                live.credentials(root, "UNKNOWN")

    def test_webhook_is_pinned(self):
        with patch.object(live, "credentials", return_value=["https://discord.com.invalid/api/webhooks/1/a"]), \
                patch.object(live, "get") as request:
            with self.assertRaises(live.Blocked):
                live.discord(unittest.mock.Mock())
            request.assert_not_called()

    def test_failure_is_private_and_does_not_stop_other_checks(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(live, "STATE", Path(directory)), \
                patch.object(live, "web", side_effect=ValueError("private data")), \
                patch.object(live, "mail"), patch.object(live, "command", return_value="abc"), \
                patch("sys.argv", ["live.py", "web", "mail"]), patch("os.umask"):
            self.assertEqual(live.main(), 1)
            text = next(Path(directory).glob("*/summary.json")).read_text()
            self.assertNotIn("private data", text)
            result = json.loads(text)["checks"]
            self.assertEqual(result["web"], "FAIL ValueError")
            self.assertEqual(result["mail"], "PASS")
            self.assertEqual(result["device"], "NOT RUN")
