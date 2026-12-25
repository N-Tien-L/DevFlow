"""Verify restricted Nginx TLS edge config for Gate A (T-085 design.md §5, tasks.md 5.4)."""
from pathlib import Path
import re
import unittest


class EdgeTlsConfigTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.conf = Path(__file__).resolve().parents[2].joinpath("deploy/split/nginx-tls.conf").read_text(
            encoding="utf-8"
        )

    def test_tls_only_and_security_headers(self):
        self.assertIn("listen 443 ssl;", self.conf)
        self.assertIsNone(re.search(r"\blisten\s+80\b", self.conf), "Port 80 must remain closed")
        self.assertIn("ssl_protocols TLSv1.2 TLSv1.3;", self.conf)
        self.assertIn("Strict-Transport-Security", self.conf)
        self.assertIn('Referrer-Policy "no-referrer"', self.conf)
        self.assertIn('X-Content-Type-Options "nosniff"', self.conf)

    def test_exact_oauth_and_webhook_before_generic_api(self):
        oauth_idx = self.conf.index("location = /api/v1/auth/oauth/github/callback")
        webhook_idx = self.conf.index("location = /api/v1/gitci/webhook/github")
        api_idx = self.conf.index("location ^~ /api/")
        self.assertLess(oauth_idx, api_idx)
        self.assertLess(webhook_idx, api_idx)
        oauth_block = self.conf[oauth_idx:webhook_idx]
        self.assertIn("access_log off;", oauth_block)
        webhook_block = self.conf[webhook_idx:api_idx]
        self.assertIn("X-Hub-Signature-256", webhook_block)
        self.assertIn("X-GitHub-Delivery", webhook_block)

    def test_strips_untrusted_identity_headers_and_denies_actuator_and_mcp(self):
        for header in (
            "X-DevFlow-Actor-Id",
            "X-DevFlow-User-Id",
            "X-DevFlow-Auth-Decision",
            "X-DevFlow-Actor-Assertion",
            "X-Forwarded-User",
        ):
            self.assertIn(f'proxy_set_header {header} "";', self.conf)
        self.assertIn("location ^~ /actuator {\n        return 404;", self.conf)
        self.assertIn("location ^~ /sse {\n        return 404;", self.conf)
        self.assertIn("location ^~ /mcp/ {\n        return 404;", self.conf)

    def test_ws_upgrade_preserves_origin_and_api_has_no_spa_fallback(self):
        ws_idx = self.conf.index("location = /ws")
        ws_block = self.conf[ws_idx : ws_idx + 500]
        self.assertIn("proxy_set_header Upgrade $http_upgrade;", ws_block)
        self.assertIn('proxy_set_header Connection "upgrade";', ws_block)
        self.assertIn("proxy_set_header Origin $http_origin;", ws_block)
        api_idx = self.conf.index("location ^~ /api/")
        api_block = self.conf[api_idx:ws_idx]
        self.assertNotIn("try_files", api_block)
        self.assertNotIn("index.html", api_block)
