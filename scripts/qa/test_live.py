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


class Providers(unittest.TestCase):
    def test_live_modules_import(self):
        import auth_fixture
        import challenge
        import delivery
        import edge
        import mobile_inbox
        import receivers
        self.assertTrue(all((auth_fixture.Auth, challenge.verify, delivery.run,
                             edge.edge, mobile_inbox.verify, receivers.run)))

    def test_notification_writes_need_opt_in(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(live, "STATE", Path(directory)), \
                patch.object(live, "command", return_value="abc") as cmd, patch("os.umask"), \
                patch("sys.argv", ["live.py", "notifications", "--receivers-only"]):
            self.assertEqual(live.main(), 1)
            report = json.loads(next(Path(directory).glob("*/summary.json")).read_text())
            self.assertTrue(report["checks"]["notifications"].startswith("BLOCKED"))
            cmd.assert_called_once_with("git", "rev-parse", "--verify", "HEAD")

    def test_signed_local_delivery_is_pinned_to_lab(self):
        import delivery
        import hmac
        lab = unittest.mock.Mock(base="https://devflow.localhost:28443")
        lab.session.post.return_value.status_code = 204
        link = {"repository": {"id": "fixture", "callbackUrl": "https://example.invalid"},
                "webhookSecret": "fixture"}
        delivery.send(lab, link, {"id": 1}, "workflow_run", {"action": "completed"}, "repeat")
        args, kwargs = lab.session.post.call_args
        self.assertEqual(args[0], lab.base + "/api/v1/gitci/webhook/github?repositoryId=fixture")
        self.assertFalse(kwargs["allow_redirects"])
        self.assertEqual(kwargs["headers"]["X-GitHub-Delivery"], "repeat")
        self.assertEqual(kwargs["headers"]["X-Hub-Signature-256"],
                         "sha256=" + hmac.digest(b"fixture", kwargs["data"], "sha256").hex())

    def test_provider_fixture_removes_stub_endpoints(self):
        import auth_fixture
        import shutil
        src = live.QA.parents[1] / "backend/service-auth/src/test/java/io/devflow/split/AuthSplitHttpIntegrationTest.java"
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / src.name
            shutil.copyfile(src, path)
            auth_fixture.adapt(path, Path(directory), 1234567)
            text = path.read_text()
            self.assertNotIn("--devflow.turnstile.siteverify-url=", text)
            self.assertNotIn("--devflow.oauth.github.token-url=", text)
            self.assertNotIn("--devflow.oauth.github.api-base-url=", text)
            self.assertIn("PREBOUND_GITHUB = 1234567L", text)
