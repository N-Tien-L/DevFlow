import contextlib
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import urllib.error

import e2e_account as account
import e2e_stack
import preflight

AI = dict(AI_PROVIDER="openai", OPENAI_API_KEY="k", OPENAI_BASE_URL="http://172.17.0.1:8000/v1/")


class PlanTest(unittest.TestCase):
    def test_ai_settings_reach_the_split_names(self):
        env, secrets, _ = e2e_stack.plan(AI, "local")
        self.assertEqual(env["DEVFLOW_AI_PROVIDER"], "openai")
        self.assertEqual(env["OPENAI_BASE_URL"], "http://172.17.0.1:8000")
        self.assertEqual(env["DEVFLOW_AI_OFFLINE"], "false")
        self.assertEqual(secrets, {"ai_provider_key": "k"})

    def test_values_stay_out_of_the_report(self):
        settings = dict(AI, BREVO_SMTP_LOGIN="login", BREVO_SMTP_KEY="smtp-secret", BREVO_MAIL_FROM="a@b.c",
                        GITHUB_OAUTH_TEST_CLIENT_ID="id", GITHUB_OAUTH_TEST_CLIENT_SECRET="oauth-secret")
        env, secrets, report = e2e_stack.plan(settings, "real")
        self.assertEqual(env["DEVFLOW_SMTP"], "true")
        self.assertEqual(secrets["auth_github_client"], "oauth-secret")
        for value in ("smtp-secret", "oauth-secret", "login"):
            self.assertNotIn(value, str(report))

    def test_missing_ai_key_or_mail_blocks(self):
        with self.assertRaises(e2e_stack.Blocked):
            e2e_stack.plan(dict(AI_PROVIDER="openai"), "local")
        with self.assertRaises(e2e_stack.Blocked):
            e2e_stack.plan(AI, "real")


class Sandbox(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.enterContext(patch.object(e2e_stack, "STATE", self.root))
        self.enterContext(patch.dict(os.environ, {"PATH": os.environ["PATH"]}, clear=True))
        self.out = self.enterContext(contextlib.redirect_stdout(io.StringIO()))
        self.demo = self.enterContext(patch.object(e2e_stack, "demo"))
        self.enterContext(patch("os.umask"))

    def cli(self, *args):
        with patch("sys.argv", ["e2e_stack.py", *args, "--repo", str(self.root),
                                "--env-file", str(self.root / "settings")]):
            return e2e_stack.main()


class ConfigTests(Sandbox):
    def test_dotenv_literals(self):
        path = self.root / "settings"
        path.write_text("export KEY=abc#123\nS=don't\nB='a  # b'\n#P=1\n")
        self.assertEqual(e2e_stack.read_env(path), {"KEY": "abc#123", "S": "don't", "B": "a  # b"})

    def test_dotenv_comments_after_literals(self):
        path = self.root / "settings"
        path.write_text("OPENAI_BASE_URL=http://172.17.0.1:8000/v1  # proxy\nKEY='a # b' # hint\n")
        self.assertEqual(e2e_stack.read_env(path), {"OPENAI_BASE_URL": AI["OPENAI_BASE_URL"].rstrip("/"),
                                                    "KEY": "a # b"})

    def test_revision_hashes_binary_untracked_contents(self):
        def git(*args):
            subprocess.run(["git", "-C", self.root, *args], check=True, capture_output=True)
        git("init")
        git("-c", "user.name=test", "-c", "user.email=test@example.org", "commit", "--allow-empty", "-m", "base")
        path = self.root / "frontend" / "new file"
        path.parent.mkdir()
        path.write_bytes(b"\xff")
        before = e2e_stack.revision(self.root)
        path.write_bytes(b"\xfe")
        self.assertNotEqual(before, e2e_stack.revision(self.root))

    def test_control_commands_do_not_need_settings(self):
        for command in ("status", "stop"):
            self.assertEqual(self.cli(command), 0)
            self.assertEqual(self.demo.call_args.args[-1], command)

    def test_reject_unsafe_ai_urls_before_start(self):
        for url in ("http://example.org", "http://127.0.0.1:9000", "https://a@b.org",
                    "https://a.org:99999", "https://a.org/?x", "http://169.254.169.254:80"):
            with self.subTest(url=url), self.assertRaises(e2e_stack.Blocked):
                e2e_stack.plan(dict(AI, OPENAI_BASE_URL=url), "local")

    def test_redirect_and_proxy_are_disabled(self):
        with patch.dict(os.environ, HTTPS_PROXY="http://example.org"):
            handlers = e2e_stack.opener().handlers
        self.assertFalse(any(isinstance(h, urllib.request.ProxyHandler) for h in handlers))
        redirects = [h for h in handlers if isinstance(h, urllib.request.HTTPRedirectHandler)]
        self.assertEqual(len(redirects), 1)
        self.assertIsNone(redirects[0].redirect_request(None, None, 302, "", {}, "https://example.org"))

    def test_secret_with_header_controls_rejected(self):
        with self.assertRaises(e2e_stack.Blocked):
            e2e_stack.plan(dict(AI, OPENAI_API_KEY="invalid key"), "local")

    def test_github_overlays_only_with_explicit_binding_files(self):
        env, _, _, _ = e2e_stack.configuration(AI, "local")
        self.assertNotIn("DEVFLOW_GITHUB_APP", env)
        enabled = dict(AI, DEVFLOW_GITHUB_APP="true", DEVFLOW_GITHUB_LOGS="true")
        with self.assertRaises(e2e_stack.Blocked):
            e2e_stack.configuration(enabled, "local")
        folder = self.root / "secrets"
        folder.mkdir()
        for name in ("gitci_github_app", "gitci_github_app_key", "gitci_github_logs"):
            (folder / name).write_text("synthetic")
        env, _, _, config = e2e_stack.configuration(enabled, "local")
        self.assertEqual(env["DEVFLOW_GITHUB_APP"], "true")
        self.assertEqual(env["DEVFLOW_GITHUB_LOGS"], "true")
        self.assertNotIn("DEVFLOW_CI_MEMORY", env)
        (folder / "gitci_github_logs").write_text("new")
        self.assertNotEqual(e2e_stack.configuration(enabled, "local")[-1], config)

    def test_host_probe_both_providers_and_unusable_response(self):
        for settings, field, header in [(AI, "data", "authorization"),
                                        (dict(GEMINI_API_KEY="k"), "models", "x-goog-api-key")]:
            env, secrets, _ = e2e_stack.plan(settings, "local")
            with patch.object(e2e_stack, "opener") as opener:
                client = opener.return_value
                client.open.return_value = io.BytesIO(json.dumps({field: [{}]}).encode())
                e2e_stack.probe_ai(env, secrets["ai_provider_key"])
                req = client.open.call_args.args[0]
                self.assertIn(header, {h.lower() for h in req.headers})
                self.assertNotIn("?", req.full_url)
                client.open.return_value = io.BytesIO(b"{}")
                with self.assertRaises(e2e_stack.Blocked):
                    e2e_stack.probe_ai(env, "k")

    def test_real_and_local_smtp_are_distinct(self):
        with patch.object(e2e_stack, "runtime_matches", side_effect=[True, False]) as matches:
            with self.assertRaises(e2e_stack.Blocked):
                e2e_stack.verify_mail("local")
            self.assertIn("MAIL_HOST=mailpit", matches.call_args.args[1])
            self.assertEqual(matches.call_args.args[0], "notification")

    def test_ambiguous_or_public_port_is_rejected(self):
        for binding in ("0.0.0.0:8444", "127.0.0.1:8444\n127.0.0.1:8445"):
            with patch.object(e2e_stack, "docker", return_value=binding), self.assertRaises(e2e_stack.Blocked):
                e2e_stack.published("web", 443)

    def test_testing_only_matches_provider_and_browser(self):
        (self.root / ".env").write_text("OPENAI_API_KEY=ignored")
        testing = self.root / ".env.testing"
        testing.write_text("AI_PROVIDER=openai\nGEMINI_API_KEY=other\n")
        self.assertFalse(preflight.check("ai", self.root, testing_only=True))
        testing.write_text("OPENAI_API_KEY=only\n")
        self.assertFalse(preflight.check("ai", self.root, testing_only=True))
        testing.write_text("GITHUB_OAUTH_TEST_CLIENT_ID=x\nGITHUB_OAUTH_TEST_CLIENT_SECRET=y")
        self.assertTrue(preflight.check("oauth", self.root, testing_only=True))


class StackTests(Sandbox):
    def setUp(self):
        super().setUp()
        self.states = {s: "Up (healthy)" for s in
                       "web gateway auth board gitci ai notification minio mailpit postgres redis rabbitmq".split()}
        self.enterContext(patch.object(e2e_stack, "running", return_value=self.states))
        self.enterContext(patch.object(e2e_stack, "published", create=True,
                                       side_effect=lambda service, port: {443: 8444, 8025: 8027, 9000: 9001}[port]))
        self.networks = self.enterContext(patch.object(e2e_stack, "networks", create=True,
                                                      return_value=[(True, "10.213.86.0/24")]))
        self.enterContext(patch.object(e2e_stack, "revision", return_value={"commit": "abc"}))
        self.enterContext(patch.object(e2e_stack, "runtime_matches", create=True, return_value=True))
        self.probe = self.enterContext(patch.object(e2e_stack, "probe_ai", create=True))
        self.enterContext(patch.object(e2e_stack, "has_data", create=True, return_value=True))
        (self.root / "mail").write_text("local")
        (self.root / "settings").write_text("GEMINI_API_KEY=fake")
        self.layout = dict(DEVFLOW_EDGE_PORT="8444", DEVFLOW_STORAGE_PORT="9001", DEVFLOW_INBOX_PORT="8027",
                           DEVFLOW_APPS_PREFIX="10.213.86")

    def record(self):
        env, secrets, _ = e2e_stack.plan(dict(GEMINI_API_KEY="fake"), "local")
        build = dict(commit="abc", layout=self.layout, config=e2e_stack.fingerprint(env, secrets))
        (self.root / "build.json").write_text(json.dumps(build))

    def test_detect_ports_and_reject_mismatch(self):
        self.record()
        for overrides in ({}, {"DEVFLOW_EDGE_PORT": "8444"}):
            with patch.dict(os.environ, overrides):
                self.assertEqual(self.cli("check"), 0)
                self.assertIn("READY https://devflow.localhost:8444", self.out.getvalue())
        with patch.dict(os.environ, DEVFLOW_EDGE_PORT="8443"):
            self.assertEqual(self.cli("check"), 2)
        self.assertEqual(self.probe.call_count, 2)

    def test_old_record_blocks_without_reading_settings(self):
        (self.root / "build.json").write_text('{"commit":"abc"}')
        with patch.object(e2e_stack, "read_env") as read:
            self.assertEqual(self.cli("check"), 2)
            read.assert_not_called()
        self.assertIn(":8444", self.out.getvalue())

    def test_stale_key_or_model_blocks(self):
        self.record()
        for data in ("GEMINI_API_KEY=rotated-secret", "GEMINI_API_KEY=fake\nGEMINI_MODEL=rotated-secret"):
            (self.root / "settings").write_text(data)
            self.assertEqual(self.cli("check"), 2)
        self.probe.assert_not_called()
        self.assertNotIn("rotated-secret", self.out.getvalue())

    def test_missing_infra_blocks(self):
        self.record()
        for service in ("minio", "mailpit", "rabbitmq", "redis", "postgres"):
            with patch.dict(self.states, {service: "Up (unhealthy)"}):
                self.assertEqual(self.cli("check"), 2)
        self.probe.assert_not_called()

    def test_running_project_does_not_bypass_port_or_subnet_guard(self):
        with self.assertRaises(e2e_stack.Blocked):
            e2e_stack.check_ports()
        with patch.dict(os.environ, self.layout):
            self.assertEqual(e2e_stack.check_ports(), self.layout)
            self.networks.return_value.append((False, "10.213.0.0/16"))
            with self.assertRaises(e2e_stack.Blocked):
                e2e_stack.check_ports()

    def test_busy_inbox_checked_even_with_running_web(self):
        del self.states["mailpit"]
        with patch.dict(os.environ, self.layout), patch("socket.socket") as socket:
            socket.return_value.__enter__.return_value.bind.side_effect = OSError()
            with self.assertRaisesRegex(e2e_stack.Blocked, "8027"):
                e2e_stack.check_ports()

    def test_config_or_jar_drift_blocks_no_build_before_mutation(self):
        self.record()
        with patch.dict(os.environ, self.layout), patch.object(e2e_stack, "jars", return_value={"service": "new"}):
            self.assertEqual(self.cli("up", "--no-build"), 2)
            (self.root / "settings").write_text("GEMINI_API_KEY=new")
            self.assertEqual(self.cli("up", "--no-build"), 2)
        self.demo.assert_not_called()

    def test_edit_during_build_leaves_no_record(self):
        with patch.dict(os.environ, self.layout), patch.object(e2e_stack, "jars", return_value={}), \
                patch.object(e2e_stack, "revision", side_effect=[{"commit": "a"}, {"commit": "b"}]):
            self.assertEqual(self.cli("up"), 2)
        self.assertFalse((self.root / "build.json").exists())
        self.assertEqual([c.args[-1] for c in self.demo.call_args_list], ["build"])

    def test_local_up_then_no_build_preserve_safe_record(self):
        with patch.dict(os.environ, self.layout), patch.object(e2e_stack, "jars", return_value={"j": "hash"}), \
                patch.object(e2e_stack, "write_secrets", return_value=False):
            self.assertEqual(self.cli("up"), 0)
            self.assertNotIn("fake", (self.root / "build.json").read_text())
            self.assertEqual(self.cli("up", "--no-build"), 0)
        self.assertEqual([c.args[-1] for c in self.demo.call_args_list],
                         ["build", "init", "up", "seed", "init", "up", "seed"])

    def test_existing_volume_requires_marker_and_no_build_requires_record(self):
        with patch.dict(os.environ, self.layout):
            self.assertEqual(self.cli("up", "--no-build"), 2)
            (self.root / "mail").unlink()
            self.assertEqual(self.cli("up"), 2)
        self.demo.assert_not_called()


class AccountTests(Sandbox):
    def setUp(self):
        super().setUp()
        self.enterContext(patch.object(account, "STATE", self.root))
        self.enterContext(patch.object(e2e_stack, "verify_mail", return_value=None))
        self.enterContext(patch.object(e2e_stack, "check_ports", return_value={
            "DEVFLOW_EDGE_PORT": "8444", "DEVFLOW_INBOX_PORT": "8027"}))
        self.enterContext(patch.object(account.ssl, "create_default_context"))
        self.api = self.enterContext(patch.object(account, "api"))
        self.imap = self.enterContext(patch.object(account, "mailed_token"))
        (self.root / "mail").write_text("local")
        self.saved = self.root / "accounts/owner.json"

    def run_account(self, *flags):
        with patch("sys.argv", ["e2e_account.py", "owner", "--env-file", str(self.root / "unused"), *flags]):
            return account.main()

    def test_local_resume_then_login_only(self):
        with patch.object(account, "local_token", create=True,
                          side_effect=[urllib.error.URLError("private"), "token"]) as local:
            self.assertEqual(self.run_account(), 2)
            self.assertFalse(json.loads(self.saved.read_text())["verified"])
            self.assertNotIn("private", self.out.getvalue())
            self.api.return_value = {"accessToken": "sample"}
            self.assertEqual(self.run_account(), 0)
            self.assertTrue(json.loads(self.saved.read_text())["verified"])
            self.assertEqual(self.run_account(), 0)
            self.assertEqual(local.call_args.args[0], "8027")
        self.imap.assert_not_called()
        self.assertEqual([c.args[2].split("/")[-1] for c in self.api.call_args_list],
                         ["register", "verify-email", "login", "login"])
        self.assertEqual(self.api.call_args.args[0], "https://devflow.localhost:8444")
        self.assertNotIn("verified", self.api.call_args.args[3])

    def test_legacy_verified_ai_reuses_existing_workspace(self):
        self.saved.parent.mkdir()
        self.saved.write_text('{"email":"user@example.org","password":"pw"}')
        self.api.side_effect = [{"accessToken": "sample"}, [{"id": "id", "name": "E2E owner", "role": "OWNER"}],
                                {"columns": ["todo", "done"], "tasks": ["t"]}]
        self.assertEqual(self.run_account("--check-ai"), 0)
        self.assertEqual(self.api.call_count, 3)
        self.assertIsNone(self.api.call_args_list[1].args[3])

    def test_local_inbox_filters_exact_recipient(self):
        messages = {"messages": [{"To": [{"Address": "other@example.org"}], "ID": "wrong"},
                                  {"To": [{"Address": "me@example.org"}], "ID": "right"}]}
        with patch.object(e2e_stack, "opener") as opener:
            client = opener.return_value
            client.open.side_effect = [io.BytesIO(json.dumps(messages).encode()),
                                       io.BytesIO(b'{"Text":"/verify-email?token=abc_DEF-123"}')]
            self.assertEqual(account.local_token("8027", "me@example.org"), "abc_DEF-123")
            self.assertEqual(client.open.call_args.args[0], "http://127.0.0.1:8027/api/v1/message/right")

    def test_interrupted_verification_does_not_consume_token_twice(self):
        with patch.object(account, "local_token", return_value="token") as local:
            self.api.side_effect = [{}, OSError("lost response"), {"accessToken": "sample"}]
            self.assertEqual(self.run_account(), 2)
            self.assertEqual(self.run_account(), 0)
        self.assertTrue(json.loads(self.saved.read_text())["verified"])
        local.assert_called_once()

    def test_real_registration_scoped_to_alias_and_imap_failure_private(self):
        (self.root / "mail").write_text("real")
        (self.root / "unused").write_text("TEST_EMAIL_ADDRESS=box@example.org\nTEST_EMAIL_APP_PASSWORD=fake")
        self.imap.side_effect = account.imaplib.IMAP4.error("sensitive")
        self.assertEqual(self.run_account("--mail", "real"), 2)
        self.assertNotIn("sensitive", self.out.getvalue())
        payload = self.api.call_args.args[3]
        self.assertRegex(payload["email"], r"^box\+e2e-owner-[a-f0-9]{6}@example\.org$")
        self.assertEqual(self.run_account("--mail", "real"), 2)
        self.api.assert_called_once()

    def test_real_mail_requires_opt_in(self):
        (self.root / "mail").write_text("real")
        self.assertEqual(self.run_account(), 2)
        self.api.assert_not_called()
        self.imap.assert_not_called()


if __name__ == "__main__":
    unittest.main()
