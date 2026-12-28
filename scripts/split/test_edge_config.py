"""Verify restricted Nginx TLS edge config for Gate A (T-085 design.md §5, tasks.md 5.4)."""
from pathlib import Path
import re
import unittest


STRIPPED_HEADERS = (
    "X-DevFlow-Actor-Id",
    "X-DevFlow-User-Id",
    "X-DevFlow-Workspace-Id",
    "X-DevFlow-Auth-Decision",
    "X-DevFlow-Actor-Assertion",
    "X-DevFlow-Caller-Service",
    "X-DevFlow-Assertion-Id",
    "X-DevFlow-Deadline-Epoch-Ms",
    "X-Forwarded-User",
    "X-Auth-User",
    "X-User-Id",
)


class EdgeTlsConfigTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.conf = Path(__file__).resolve().parents[2].joinpath("deploy/split/nginx-tls.conf").read_text(
            encoding="utf-8"
        )

    def _location_block(self, header_line: str) -> str:
        start = self.conf.index(header_line)
        brace_open = self.conf.index("{", start)
        depth = 0
        for idx in range(brace_open, len(self.conf)):
            ch = self.conf[idx]
            if ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    return self.conf[start : idx + 1]
        raise AssertionError(f"Unclosed location block: {header_line}")

    def test_web_image_hides_exactly_the_closed_routes(self):
        """A route that is opened later must also come back in the UI, and the other way round."""
        root = Path(__file__).resolve().parents[2]
        self.assertIn("ENV VITE_SPLIT_STACK=true\n", root.joinpath("frontend/Dockerfile.split").read_text(encoding="utf-8"))
        features = {
            "DELETE /api/v1/auth/me": "accountDeletion",
            "DELETE /api/v1/workspaces/{workspaceId}": "workspaceDeletion",
            "DELETE /api/v1/boards/{boardId}": "boardDeletion",
            "DELETE /api/v1/columns/{columnId}": "columnDeletion",
            "DELETE /api/v1/tasks/{taskId}": "taskDeletion",
            "GET /api/v1/audit-logs": "auditLog",
            "GET /api/v1/audit-logs/export": "auditLog",
        }
        # The change folder moves to archive/ when T-085 is finished.
        changes = root / "openspec/changes"
        design, = [*changes.glob("t-085-five-service-migration/design.md"),
                   *changes.glob("archive/*-t-085-five-service-migration/design.md")]
        design = design.read_text(encoding="utf-8")
        rows = re.findall(r"^\| \w+ \| (\w+) \| `(/[^`]+)` \| (\w+) \|$", design, re.MULTILINE)
        status = {f"{method} {path}": state for method, path, state in rows}
        closed = {route for route, state in status.items() if state == "Closed"}
        # Closed routes that the UI does not call: health checks and the two old webhook receivers.
        self.assertEqual({route for route in closed - features.keys() if not route.endswith("/health")},
                         {"POST /api/v1/gitci/webhooks/ci", "POST /api/v1/gitci/webhooks/git"})
        self.assertIn(len(closed & {"GET /api/v1/audit-logs", "GET /api/v1/audit-logs/export"}), (0, 2))
        source = root.joinpath("frontend/src/config/features.ts").read_text(encoding="utf-8")
        hidden = set(re.findall(r"'(\w+)'", source[source.index("new Set"):source.index("]);")]))
        self.assertEqual(hidden, {feature for route, feature in features.items() if route in closed})

    def test_tls_only_and_security_headers(self):
        self.assertIn("listen 443 ssl;", self.conf)
        self.assertIsNone(re.search(r"\blisten\s+80\b", self.conf), "Port 80 must remain closed")
        self.assertIn("ssl_protocols TLSv1.2 TLSv1.3;", self.conf)
        self.assertIn("Strict-Transport-Security", self.conf)
        self.assertIn('Referrer-Policy "no-referrer"', self.conf)
        self.assertIn('X-Content-Type-Options "nosniff"', self.conf)

    def test_storage_gets_signed_requests_and_reviewed_headers_only(self):
        storage = self.conf[self.conf.index("listen 9000;"):]
        block = storage[storage.index("location ^~ /devflow-attachments/"):storage.index("location / {")]
        self.assertIn("proxy_pass_request_headers off;", block)
        self.assertEqual(set(re.findall(r"proxy_set_header (\S+)", block)),
                         {"Host", "Content-Type", "Range", "Origin", "Access-Control-Request-Method",
                          "Access-Control-Request-Headers"})
        self.assertIn("if ($storage_request = refused) {\n            return 403;", block)
        self.assertIn("return 404;", storage[storage.index("location / {"):])
        self.assertEqual(self.conf.count("http://minio:9000"), 1)
        self.assertIn("log_format edge", self.conf)
        self.assertIn("access_log /var/log/nginx/access.log edge;", self.conf[self.conf.index("# Attachment storage"):])

    def test_policy_allows_the_storage_origin_for_uploads_and_previews_only(self):
        [policy] = re.findall(r'add_header Content-Security-Policy "([^"]+)"', self.conf)
        directives = dict(part.strip().split(" ", 1) for part in policy.split(";"))
        self.assertEqual(directives["connect-src"], "'self' ${DEVFLOW_STORAGE_ORIGIN}")
        self.assertEqual(directives["img-src"],
                         "'self' data: blob: https://avatars.githubusercontent.com ${DEVFLOW_STORAGE_ORIGIN}")
        self.assertEqual(self.conf.count("DEVFLOW_STORAGE_ORIGIN"), 2)
        for directive in ("default-src", "script-src", "frame-src"):
            self.assertNotIn("STORAGE", directives[directive])

    def test_logs_never_hold_a_query_string(self):
        """Verification, reset and invitation links carry their secret in the query."""
        [log_format] = re.findall(r"log_format edge (.+?);", self.conf, re.S)
        for variable in ("$request ", "$request\"", "$request_uri", "$args", "$query_string", "$http_referer"):
            self.assertNotIn(variable, log_format)
        self.assertIn("$request_path", log_format)
        self.assertEqual(["/var/log/nginx/access.log edge", "off", "/var/log/nginx/access.log edge"],
                         re.findall(r"access_log (.+?);", self.conf))
        # Lower levels quote the whole request line, for example when the gateway is down.
        self.assertEqual(["/var/log/nginx/error.log crit"] * 2, re.findall(r"error_log (.+?);", self.conf))

    def test_exact_oauth_and_webhook_before_generic_api(self):
        oauth_idx = self.conf.index("location = /api/v1/auth/oauth/github/callback")
        webhook_idx = self.conf.index("location = /api/v1/gitci/webhook/github")
        api_idx = self.conf.index("location ^~ /api/")
        self.assertLess(oauth_idx, api_idx)
        self.assertLess(webhook_idx, api_idx)
        oauth_block = self._location_block("location = /api/v1/auth/oauth/github/callback")
        self.assertIn("access_log off;", oauth_block)
        webhook_block = self._location_block("location = /api/v1/gitci/webhook/github")
        self.assertIn("X-Hub-Signature-256", webhook_block)
        self.assertIn("X-GitHub-Delivery", webhook_block)

    def test_only_ai_answers_get_the_longer_timeout(self):
        """The gateway gives a model answer 60 s, so the edge must wait longer than that."""
        ai = self._location_block("location ^~ /api/v1/ai/")
        self.assertIn("proxy_read_timeout 65s;", ai)
        self.assertIn("proxy_send_timeout 65s;", ai)
        self.assertIn("proxy_read_timeout 15s;", self._location_block("location ^~ /api/ {"))

    def test_webhook_location_limits_requests_and_drops_credentials(self):
        """GitHub sends no session, so none may travel with an anonymous write."""
        block = self._location_block("location = /api/v1/gitci/webhook/github")
        self.assertIn("client_max_body_size 1m;", block)
        for header in ("Cookie", "Authorization"):
            self.assertIn(f'proxy_set_header {header} "";', block)
        zones = dict(re.findall(r"limit_req_zone \$binary_remote_addr zone=(\w+):\d+m rate=(\d+)r/s;", self.conf))
        self.assertEqual({"webhook", "mcp"}, set(zones))
        self.assertEqual(2, self.conf.count("limit_req_zone "))
        zone, rate = "webhook", zones["webhook"]
        self.assertLess(self.conf.index("limit_req_zone"), self.conf.index("server {"))
        # The refill of one peer in GitCI. GitCI limits all peers together as well.
        self.assertEqual("5", rate)
        self.assertRegex(block, rf"limit_req zone={zone} burst=\d+ nodelay;")
        self.assertIn("limit_req_status 429;", block)
        # Signed-in requests keep their own limits in the services. Only the two MCP paths have one here as well.
        self.assertEqual(["mcp", "mcp", "webhook"], sorted(re.findall(r"limit_req zone=(\w+)", self.conf)))

    def test_mcp_paths_are_not_buffered_and_have_their_own_limits(self):
        stream = self._location_block("location = /sse {")
        message = self._location_block("location = /mcp/message {")
        for block in (stream, message):
            self.assertIn("proxy_buffering off;", block)
            self.assertIn("proxy_cache off;", block)
            self.assertRegex(block, r"limit_req zone=mcp burst=\d+ nodelay;")
            self.assertIn("limit_req_status 429;", block)
            # Only the access token signs in here, so a browser session never travels along.
            self.assertIn('proxy_set_header Cookie "";', block)
            self.assertNotIn("proxy_set_header Authorization", block)
            self.assertNotIn("access_log", block)
        # One address cannot take all the streams of the gateway, which holds 256.
        self.assertIn("limit_conn_zone $binary_remote_addr zone=mcp_streams:10m;", self.conf)
        [streams] = re.findall(r"limit_conn mcp_streams (\d+);", self.conf)
        self.assertLess(int(streams), 256)
        self.assertIn("limit_conn mcp_streams", stream)
        self.assertIn("limit_conn_status 429;", stream)
        # The gateway ends a stream after 45 s without a heartbeat, and gives a message 60 s.
        self.assertIn("proxy_read_timeout 60s;", stream)
        self.assertIn("proxy_read_timeout 65s;", message)
        self.assertIn("send_timeout 30s;", stream)
        self.assertIn("client_max_body_size 64k;", message)

    def test_only_the_mcp_and_webhook_paths_have_limits_at_the_edge(self):
        for loc in ("location ^~ /api/ {", "location ^~ /api/v1/ai/", "location = /ws"):
            block = self._location_block(loc)
            self.assertNotIn("limit_", block)
            self.assertNotIn("proxy_buffering", block)

    def test_every_proxied_location_strips_all_untrusted_identity_headers(self):
        proxied_locations = (
            "location = /api/v1/auth/oauth/github/callback",
            "location = /api/v1/gitci/webhook/github",
            "location ^~ /api/ {",
            "location ^~ /api/v1/ai/",
            "location = /ws",
            "location = /sse {",
            "location = /mcp/message {",
        )
        for loc in proxied_locations:
            block = self._location_block(loc)
            for header in STRIPPED_HEADERS:
                self.assertIn(
                    f'proxy_set_header {header} "";',
                    block,
                    f"{loc} must explicitly strip {header} (Nginx drops server-level proxy_set_header)",
                )
        self.assertIn("location ^~ /actuator {\n        return 404;", self.conf)
        # Everything next to the two MCP paths stays closed.
        self.assertIn("location ^~ /sse {\n        return 404;", self.conf)
        self.assertIn("location ^~ /mcp/ {\n        return 404;", self.conf)

    def test_ws_upgrade_preserves_origin_without_erasing_empty_and_api_has_no_spa_fallback(self):
        ws_block = self._location_block("location = /ws")
        self.assertIn("proxy_set_header Upgrade $http_upgrade;", ws_block)
        self.assertIn('proxy_set_header Connection "upgrade";', ws_block)
        self.assertNotIn("proxy_set_header Origin $http_origin;", ws_block)
        self.assertIn('if ($http_origin ~* "^null$")', ws_block)
        api_block = self._location_block("location ^~ /api/ {")
        self.assertNotIn("try_files", api_block)
        self.assertNotIn("index.html", api_block)

    def test_proxied_locations_look_up_the_gateway_again(self):
        # A literal upstream is resolved once at startup and breaks when the gateway container is replaced.
        self.assertIn("resolver 127.0.0.11 valid=10s ipv6=off;", self.conf)
        self.assertIn("set $gateway http://gateway:8080;", self.conf)
        self.assertEqual(re.findall(r"proxy_pass (\S+);", self.conf), ["$gateway"] * 7 + ["$storage"])

    def test_content_security_policy_allows_only_self_and_turnstile(self):
        policies = re.findall(r'add_header Content-Security-Policy "([^"]+)" always;', self.conf)
        self.assertEqual(len(policies), 1)
        rules = {name: values for name, *values in (rule.split() for rule in policies[0].split(";") if rule.strip())}
        turnstile = "https://challenges.cloudflare.com"
        self.assertEqual(rules["default-src"], ["'self'"])
        self.assertEqual(rules["script-src"], ["'self'", turnstile])
        self.assertEqual(rules["frame-src"], [turnstile])
        # Uploads go straight to attachment storage, the one other origin.
        self.assertEqual(rules["connect-src"], ["'self'", "${DEVFLOW_STORAGE_ORIGIN}"])
        for closed in ("object-src", "frame-ancestors"):
            self.assertEqual(rules[closed], ["'none'"])
        for own in ("base-uri", "form-action"):
            self.assertEqual(rules[own], ["'self'"])
