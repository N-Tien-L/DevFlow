"""Fail postdeploy-check.sh on writes, login/refresh paths, unlisted requests or Set-Cookie.

Runs the real shell script against a local stub HTTP server and inspects every
request it made (T-085 task 11.1: GET-only pre-issued credential probes).
"""
import json
import os
from pathlib import Path
import subprocess
import sys
import threading
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

SCRIPT = Path(__file__).resolve().with_name("postdeploy-check.sh")
ALLOWED_GET = (
    "/api/v1/auth/health",
    "/api/v1/boards/health",
    "/api/v1/gitci/health",
    "/api/v1/ai/health",
    "/api/v1/notifications/health",
    "/actuator/health",
    "/api/v1/auth/me",
    "/api/v1/auth/workspaces",
    "/api/v1/notifications/unread-count",
    "/api/v1/auth/providers",
)


class _Stub(BaseHTTPRequestHandler):
    requests = []
    set_cookie = False
    split = False

    def log_message(self, *args):
        pass

    def _handle(self):
        type(self).requests.append((self.command, self.path, dict(self.headers)))
        if self.path == "/actuator/health":
            self._send(404, b"{}")
            return
        if self.path == "/api/v1/auth/me":
            if self.headers.get("Authorization") != "Bearer test-token":
                self._send(401, b"{}")
                return
            self._send(200, json.dumps({"email": "smoke@example.com"}).encode())
            return
        if self.path == "/api/v1/auth/workspaces":
            self._send(200, json.dumps([{"id": str(uuid.uuid4())}]).encode())
            return
        if self.path.startswith("/api/v1/workspaces/") and self.path.endswith("/boards?size=5"):
            self._send(200, b"[]")
            return
        if self.path == "/api/v1/notifications/unread-count":
            self._send(200, b'{"count":0}')
            return
        if self.path == "/api/v1/auth/providers":
            self._send(200, b'{"github":{"enabled":true}}')
            return
        if self.split and self.path.endswith("/health") and self.path != "/api/v1/ai/health":
            self._send(404, b'{"code":"ROUTE_CLOSED"}')
            return
        if self.path.endswith("/health"):
            self._send(200, b'{"status":"UP"}')
            return
        self._send(404, b"{}")

    def _send(self, status, body):
        self.send_response(status)
        if self.set_cookie:
            self.send_header("Set-Cookie", "devflow_session=abc; Path=/")
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    do_GET = _handle
    do_POST = _handle
    do_PUT = _handle
    do_PATCH = _handle
    do_DELETE = _handle
    do_HEAD = _handle
    do_OPTIONS = _handle


class PostDeployCheckTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        _Stub.requests = []
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), _Stub)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.url = f"http://127.0.0.1:{cls.server.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()

    def setUp(self):
        _Stub.requests = []
        _Stub.set_cookie = False
        _Stub.split = False

    def run_script(self, *options, **env):
        full = {"PATH": os.environ["PATH"], "HOME": os.environ.get("HOME", "/tmp")}
        full.update(env)
        return subprocess.run(["bash", str(SCRIPT), "--api-url", self.url, *options],
                              env=full, text=True, capture_output=True, timeout=60)

    def test_only_get_requests_on_the_audited_allowlist(self):
        run = self.run_script(SMOKE_ACCESS_TOKEN="test-token",
                              SMOKE_EXPECT_EMAIL="smoke@example.com",
                              SMOKE_EXPECT_GITHUB_OAUTH="1")
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        self.assertTrue(_Stub.requests)
        for method, path, _headers in _Stub.requests:
            with self.subTest(method=method, path=path):
                self.assertEqual(method, "GET")
                self.assertFalse(path.split("?")[0] in ("/api/v1/auth/login", "/api/v1/auth/refresh",
                                                         "/api/v1/auth/logout", "/api/v1/auth/register"))
                if path.startswith("/api/v1/workspaces/"):
                    self.assertRegex(path, r"^/api/v1/workspaces/[0-9a-f-]{36}/boards\?size=5$")
                else:
                    self.assertIn(path, ALLOWED_GET)
        self.assertNotIn("POST", {method for method, _, _ in _Stub.requests})

    def test_split_stack_keeps_its_module_health_routes_private(self):
        _Stub.split = True
        run = self.run_script("--split", SMOKE_ACCESS_TOKEN="test-token")
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        for method, path, _headers in _Stub.requests:
            self.assertEqual(method, "GET")
            self.assertTrue(path in ALLOWED_GET or path.startswith("/api/v1/workspaces/"), path)
        self.assertNotEqual(self.run_script(SMOKE_ACCESS_TOKEN="test-token").returncode, 0)
        _Stub.split = False
        opened = self.run_script("--split", SMOKE_ACCESS_TOKEN="test-token")
        self.assertNotEqual(opened.returncode, 0)
        self.assertIn("P1-02", opened.stdout)

    def test_rejects_legacy_login_credentials(self):
        run = self.run_script(SMOKE_ACCESS_TOKEN="test-token",
                              SMOKE_LOGIN_EMAIL="smoke@example.com",
                              SMOKE_LOGIN_PASSWORD="secret")
        self.assertNotEqual(run.returncode, 0)
        self.assertIn("P0-02", run.stdout)
        self.assertNotIn("POST", {method for method, _, _ in _Stub.requests})

    def test_fails_when_server_sets_a_cookie(self):
        _Stub.set_cookie = True
        run = self.run_script(SMOKE_ACCESS_TOKEN="test-token")
        self.assertNotEqual(run.returncode, 0)
        self.assertIn("Set-Cookie", run.stdout + run.stderr)

    def test_fails_without_preissued_token(self):
        run = self.run_script()
        self.assertNotEqual(run.returncode, 0)
        self.assertIn("P0-04", run.stdout)
        self.assertFalse(any(path == "/api/v1/auth/me" for _, path, _ in _Stub.requests))
        for method, *_ in _Stub.requests:
            self.assertEqual(method, "GET")


if __name__ == "__main__":
    unittest.main()
