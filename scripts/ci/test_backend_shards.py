import re
import tempfile
import unittest
from pathlib import Path

from backend_shards import SERVICE_SHARDS, app_plan, module_reports, read_results, verify_app


class BackendShardTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def source(self, package, name, body):
        path = self.root / package / f"{name}.java"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f"package {package};\n{body}", encoding="utf-8")

    def report(self, task, name, case='<testcase name="test"/>', **counts):
        path = self.root / "app/build/test-results" / task / f"TEST-{name}.xml"
        path.parent.mkdir(parents=True, exist_ok=True)
        attributes = {"tests": 1, "skipped": 0, "failures": 0, "errors": 0, **counts}
        values = " ".join(f'{key}="{value}"' for key, value in attributes.items())
        case = case.replace("<testcase ", f'<testcase classname="{name}" ')
        path.write_text(f'<testsuite name="display label" {values}>{case}</testsuite>', encoding="utf-8")
        return path

    def test_postgres_assignment_resolves_transitive_support_inheritance(self):
        self.source("io.devflow.integration", "MultiModulePostgresSupport",
                    "abstract class MultiModulePostgresSupport { Object db = new PostgreSQLContainer<>(); }")
        self.source("io.devflow.gitci", "Shared",
                    "abstract class Shared extends MultiModulePostgresSupport {}")
        self.source("io.devflow.gitci", "ContainerCase", "class ContainerCase extends Shared {}")
        self.source("io.devflow.board", "UsesPg", "class UsesPg { Object db = new PostgreSQLContainer<>(); }")
        self.source("io.devflow.auth", "UsesH2", "class UsesH2 {}")
        self.source("io.devflow.auth", "UsesPg", "class UsesPg extends Shared {}")
        self.assertEqual(app_plan(self.root), {
            "app-pg-a": {"io.devflow.board.UsesPg"},
            "app-pg-b": {"io.devflow.gitci.ContainerCase"},
            "app-pg-c": {"io.devflow.auth.UsesPg"},
        })

    def test_unknown_postgres_package_fails(self):
        self.source("io.devflow.future", "UsesPg", "class UsesPg { Object db = new PostgreSQLContainer<>(); }")
        with self.assertRaisesRegex(ValueError, "PostgreSQL"):
            app_plan(self.root)

    def test_app_coverage_includes_nested_and_future_classes(self):
        general = "io.devflow.auth.NewTest"
        pg_a = "io.devflow.board.UsesPg"
        pg_b = "io.devflow.gitci.UsesPg"
        nested = f"{pg_a}$Nested"
        plan = {"app-pg-a": {pg_a}, "app-pg-b": {pg_b}}
        inventory = self.root / "app/build/ci-app-test-inventory.txt"
        inventory.parent.mkdir(parents=True)
        inventory.write_text("\n".join([general, pg_a, nested, pg_b]), encoding="utf-8")
        self.report("test", general)
        self.assertEqual(verify_app(self.root, "app-h2", plan).tests, 1)
        (self.root / f"app/build/test-results/test/TEST-{general}.xml").unlink()
        self.report("test", pg_a)
        with self.assertRaisesRegex(ValueError, "missing 1, unexpected 0"):
            verify_app(self.root, "app-pg-a", plan)
        self.report("test", nested)
        self.assertEqual(verify_app(self.root, "app-pg-a", plan).tests, 2)
        self.report("test", pg_b)
        with self.assertRaisesRegex(ValueError, "missing 0, unexpected 1"):
            verify_app(self.root, "app-pg-a", plan)

    def test_rejects_empty_or_misnamed_reports_and_unexpected_skips(self):
        directory = self.root / "app/build/test-results/test"
        with self.assertRaisesRegex(ValueError, "No test reports"):
            read_results(directory)
        path = self.report("test", "FutureTest", '<testcase name="test"><failure>raw log</failure></testcase>',
                           failures=1)
        self.report("test", "EmptySuite", "", tests=0)
        self.assertEqual(read_results(directory).failures, 1)
        renamed = path.rename(directory / "TEST-different.xml")
        with self.assertRaisesRegex(ValueError, "Unexpected JUnit test class"):
            read_results(directory)
        renamed.unlink()
        self.report("test", "FutureTest", '<testcase name="test"><skipped/></testcase>', skipped=1)
        self.assertEqual(read_results(directory, (("FutureTest", "test"),)).skipped, 1)
        with self.assertRaisesRegex(ValueError, "Unexpected skipped"):
            read_results(directory)

    def test_missing_non_app_module_report_fails(self):
        tests = self.root / "future-module/src/test/java"
        tests.mkdir(parents=True)
        (tests / "FutureTest.java").touch()
        with self.assertRaisesRegex(ValueError, "No test reports"):
            list(module_reports(self.root))

    def test_a_shared_report_does_not_stand_in_for_the_tests_of_a_module(self):
        module = self.root / "service-notification"
        sources = module / "src/test/java/io/devflow/split"
        sources.mkdir(parents=True)
        for name, body in {
            "BoardTest": "class BoardTest { @Test void works() {} }",
            "Cases": "abstract class Cases { @ParameterizedTest void works(int n) {} }",
            "InheritedTest": "class InheritedTest extends Cases {}",
            "OuterTest": "class OuterTest { @Nested class Inner { @org.junit.jupiter.api.Test void works() {} } }",
            "Fixture": "/** Not a {@code @Test}. */ class Fixture { String text = \"@Test\"; @TestOnly int n; }",
        }.items():
            (sources / f"{name}.java").write_text(f"package io.devflow.split;\n{body}", encoding="utf-8")
        auth = self.root / "service-auth/src/test/java"
        auth.mkdir(parents=True)

        def report(project, name):
            path = self.root / project / f"build/test-results/test/TEST-{name}.xml"
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('<testsuite tests="1" skipped="0" failures="0" errors="0">'
                            f'<testcase classname="{name}" name="test"/></testsuite>', encoding="utf-8")

        report("service-auth", "io.devflow.split.ManagementMetricsTest")
        report("service-notification", "io.devflow.split.ManagementMetricsTest")
        with self.assertRaisesRegex(ValueError, "service-notification: 3 of 3 test classes have no report: "
                                                "io.devflow.split.BoardTest, io.devflow.split.InheritedTest, "):
            list(module_reports(self.root, "services-b"))
        report("service-notification", "io.devflow.split.BoardTest")
        report("service-notification", "io.devflow.split.InheritedTest")
        with self.assertRaisesRegex(ValueError, "1 of 3 .*OuterTest"):
            list(module_reports(self.root, "services-b"))
        report("service-notification", "io.devflow.split.OuterTest$Inner")
        self.assertEqual([len(result.classes) for _, result in module_reports(self.root, "services-b")], [1, 4])

    def test_every_project_belongs_to_one_shard(self):
        for name in ("common", "service-new", "service-auth", "service-notification", "app"):
            path = self.root / name / "build/test-results/test/TEST-SomeTest.xml"
            path.parent.mkdir(parents=True)
            path.write_text('<testsuite tests="1" skipped="0" failures="0" errors="0">'
                            '<testcase classname="SomeTest" name="test"/></testsuite>', encoding="utf-8")
        self.assertEqual([name for name, _ in module_reports(self.root)], ["common", "service-new"])
        self.assertEqual([name for name, _ in module_reports(self.root, "services-b")], ["service-auth", "service-notification"])
        with self.assertRaisesRegex(ValueError, "No test reports"):
            list(module_reports(self.root, "services-a"))

    def test_gradle_and_the_workflows_use_the_same_shards(self):
        repo = Path(__file__).resolve().parents[2]
        gradle = (repo / "backend/build.gradle.kts").read_text(encoding="utf-8")
        declared = {shard: set(re.findall(r'"([\w-]+)"', names))
                    for shard, names in re.findall(r'"(services-\w)" to setOf\((.*?)\)', gradle)}
        self.assertEqual(declared, SERVICE_SHARDS)
        for shard in SERVICE_SHARDS:
            self.assertIn(f"shard: {shard}\n", (repo / ".github/workflows/ci.yml").read_text(encoding="utf-8"))
