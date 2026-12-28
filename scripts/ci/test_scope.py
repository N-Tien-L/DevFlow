import unittest
from unittest.mock import patch

from scope import ALL, APP, jobs, select


class ScopeTests(unittest.TestCase):
    def test_paths(self):
        for path in ("compose.split.yml", "scripts/split/check.sh", "backend/gateway/build.gradle.kts",
                     "backend/service-auth/src/main/resources/db/migration/V50__owned.sql"):
            self.assertIn("backend", jobs(path))
        for path, expected in {
            "README.md": set(), "docs/report.md": set(), "docs/run.sh": ALL,
            "openspec/changes/a/tasks.md": {"spec"},
            "frontend/src/style.css": {"frontend"},
            "frontend/src/api/auth.test.ts": {"frontend"},
            "frontend/src/api/auth.ts": APP,
            "frontend/src/config/features.ts": APP, "frontend/Dockerfile.split": APP,
            "backend/auth-impl/src/main/java/LoginController.java": APP,
            "backend/auth-api/src/main/java/example/api/User.java": APP,
            "backend/auth-impl/src/main/java/LoginService.java": {"backend"},
            "backend/app/src/main/resources/db/migration/V9.sql": {"backend"},
            "scripts/agents/search.py": {"tools"}, ".agents/rules/a.md": {"tools"},
            ".github/workflows/ci.yml": ALL, "scripts/ci/scope.py": ALL,
            "unknown": ALL,
        }.items():
            with self.subTest(path=path):
                self.assertEqual(jobs(path), expected)

    @patch("scope.subprocess.check_output")
    def test_ranges(self, diff):
        self.assertEqual(select("a", "b", True), ALL)
        self.assertEqual(select("0"*40, "b", False), ALL)
        diff.assert_not_called()
        diff.return_value = b"backend/a\0docs/a.md\0frontend/x\ny\0openspec/y\0"
        self.assertEqual(select("a", "b", False), APP | {"spec"})
        self.assertIn("--no-renames", diff.call_args.args[0])
