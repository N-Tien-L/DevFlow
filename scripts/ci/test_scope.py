import re
import subprocess
import unittest
from pathlib import Path
from unittest.mock import patch

from scope import ALL, BACKEND, EXACT, after_merge, changed, jobs, select


class ScopeTests(unittest.TestCase):
    def test_paths(self):
        for path, expected in {
            "README.md": set(), "docs/report.md": set(), "docs/reviews/a/junit.csv": set(), "docs/run.sh": ALL,
            ".env.example": set(), ".env.testing.example": set(), ".gitignore": set(), ".gitattributes": ALL,
            "openspec/changes/a/tasks.md": {"spec"},
            "openspec/changes/t-085-five-service-migration/design.md": BACKEND | {"spec"},
            "openspec/changes/archive/2027-01-01-t-085-five-service-migration/design.md": BACKEND | {"spec"},
            "frontend/src/style.css": {"frontend"}, "frontend/src/api/auth.ts": {"frontend"},
            "frontend/nginx.conf": {"backend", "frontend"},
            "frontend/src/config/features.ts": {"frontend", "split"},
            "frontend/Dockerfile.split": {"frontend", "split"},
            "backend/auth-impl/src/main/java/LoginController.java": BACKEND,
            "backend/auth-impl/src/test/java/LoginTest.java": {"backend"},
            "backend/app/src/main/java/App.java": {"backend"},
            "backend/app/src/main/resources/db/migration/V9.sql": BACKEND,
            "backend/app/src/test/resources/minio/Dockerfile": BACKEND,
            "backend/service-auth/src/main/resources/db/migration/V50__owned.sql": BACKEND,
            "backend/gateway/build.gradle.kts": BACKEND, "backend/split/testing/A.java": BACKEND,
            "docker-compose.yml": {"backend"}, "docker-compose.test.yml": ALL,
            "infra/prometheus/prometheus.yml": {"backend"}, "infra/split/prometheus.yml": {"split"},
            "infra/grafana/provisioning/datasources/a.yml": BACKEND,
            "compose.split.yml": {"split"}, "deploy/split/nginx-tls.conf": {"split"},
            "deploy/split/minio/Dockerfile": BACKEND,
            "scripts/split/check.sh": {"split", "tools"}, "scripts/split/provision.sh": BACKEND,
            "scripts/qa/live.py": {"tools"}, "scripts/smoke/smoke-test.sh": {"tools"},
            "scripts/smoke/realtime-probe.mjs": {"split", "tools"},
            "scripts/agents/search.py": {"tools"}, ".agents/rules/a.md": {"tools"},
            ".github/workflows/ci.yml": ALL, "scripts/ci/scope.py": ALL, "unknown": ALL,
        }.items():
            with self.subTest(path=path):
                self.assertEqual(jobs(path), expected)

    def test_exact_paths_exist(self):
        for path in EXACT:
            self.assertTrue(Path(path).is_file(), path)

    def test_files_named_by_a_check_select_it(self):
        """A check that names a file of the repository must run when that file changes."""
        tracked = subprocess.check_output(["git", "ls-files", "-z"], text=True).split("\0")
        outside = [path for path in tracked if path.startswith(("frontend/", "openspec/", "infra/", "deploy/",
                   "docs/", "scripts/", "compose.", "docker-compose."))]
        readers = {path: Path(path).read_text(errors="ignore") for path in tracked
                   if path.startswith("backend/") and ("/src/test/" in path or path.endswith(".kts"))
                   or re.fullmatch(r"scripts/split/[^/]+\.(sh|py)", path)}
        names = set(outside)
        for reader, text in readers.items():
            text = re.sub(r"^\s*(//|\*|#).*", "", text, flags=re.MULTILINE)  # Comments read nothing.
            job = "backend" if reader.startswith("backend/") else "split"
            for path in names & set(re.findall(r"[\w.-]+(?:/[\w.-]+)*", re.sub(r"(\.\./)+", " ", text))):
                with self.subTest(reader=reader, path=path):
                    self.assertIn(job, jobs(path))

    @patch("scope.subprocess.check_output")
    def test_ranges(self, diff):
        self.assertEqual(select(None), ALL)
        self.assertIsNone(changed("0"*40, "b"))
        self.assertIsNone(changed("", "b"))
        diff.assert_not_called()
        diff.return_value = b"backend/a\0docs/a.md\0frontend/x\ny\0openspec/y\0"
        self.assertEqual(select(changed("a", "b")), ALL - {"tools"})
        self.assertIn("--no-renames", diff.call_args.args[0])
        diff.side_effect = subprocess.CalledProcessError(128, "git")
        self.assertIsNone(changed("a", "b"))
        self.assertEqual(select([]), set())

    def test_after_merge_keeps_the_jobs_that_write_a_cache(self):
        self.assertEqual(after_merge(ALL, ["a"]), {"backend", "split"})
        self.assertEqual(after_merge({"frontend", "spec"}, ["frontend/a"]), set())
        self.assertEqual(after_merge({"frontend"}, ["frontend/package-lock.json"]), {"frontend"})
