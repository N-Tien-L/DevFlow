"""Route app tests and verify coverage without publishing raw Gradle test output."""

import argparse
import re
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path
from xml.etree import ElementTree


PG_DOMAINS = {
    "app-pg-a": {"board"},
    "app-pg-b": {"ai", "config", "gitci", "notification", "schema"},
    "app-pg-c": {"auth", "integration"},
}
# backend/build.gradle.kts has the same list. A project that is in no list belongs to "modules".
SERVICE_SHARDS = {
    "services-a": {"service-board"},
    "services-b": {"service-auth", "service-notification"},
    "services-c": {"service-ai", "service-gitci"},
}
PG_SUPPORT = {"CiMultiModuleTestBase", "GitCiPostgresSupport", "MultiModulePostgresSupport"}
XML_RESULTS = "build/test-results"
JAVA_CLASS_NAME = re.compile(r"[\w.$]+")
TEST_ANNOTATION = re.compile(r"@(?:[\w.]+\.)?(?:Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate)\b")
LOAD_TEST = (
    "io.devflow.gitci.internal.CiWorkflowWebhookHttpIntegrationTest",
    "sustainsOneHundredCompletedFailuresPerMinuteForTenMinutesWithSlowGitHub()",
)


def read_source(path):
    """The code of a Java file without its comments and strings."""
    return re.sub(r'/\*.*?\*/|"(?:\\.|[^"\\])*"|//[^\n]*', " ", path.read_text(encoding="utf-8"), flags=re.S)


def app_plan(source_root):
    classes = {}
    by_simple_name = defaultdict(set)
    for path in sorted(source_root.rglob("*.java")):
        source = read_source(path)
        package = re.search(r"\bpackage\s+([\w.]+)\s*;", source)
        declaration = re.search(
            rf"\b(abstract\s+)?class\s+{re.escape(path.stem)}\b(?:\s+extends\s+([\w.]+))?",
            source,
        )
        if not package or not declaration:
            continue  # The H2 complement still runs other test source types.
        name = f"{package[1]}.{path.stem}"
        parents = set(re.findall(r"\bimport\s+([\w.]+)\s*;", source))
        direct_pg = path.stem in PG_SUPPORT or re.search(r"\bnew\s+(?:[\w.]+\.)?PostgreSQLContainer\b", source)
        classes[name] = (bool(declaration[1]), declaration[2], parents, bool(direct_pg))
        by_simple_name[path.stem].add(name)

    def postgres(name, seen):
        _, parent, imports, direct_pg = classes[name]
        if direct_pg or not parent:
            return direct_pg
        if name in seen:
            raise ValueError("Circular app test inheritance")
        options = by_simple_name[parent]
        candidates = {parent, f"{name.rsplit('.', 1)[0]}.{parent}"} | (options & imports)
        hits = candidates & classes.keys()
        if not hits and len(options) == 1:
            hits = options
        return any(postgres(candidate, seen | {name}) for candidate in hits)

    plan = {shard: set() for shard in PG_DOMAINS}
    for name, (abstract, _, _, _) in classes.items():
        if abstract or not postgres(name, set()):
            continue
        match = next((shard for shard, domains in PG_DOMAINS.items()
                      if any(name.startswith(f"io.devflow.{domain}.") for domain in domains)), None)
        if match is None:
            raise ValueError("PostgreSQL app class has no configured shard domain")
        plan[match].add(name)
    return plan


@dataclass
class Results:
    classes: set = field(default_factory=set)
    tests: int = 0
    failures: int = 0
    skipped: int = 0


def read_results(directory, allowed_skips=()):
    results = Results()
    for path in sorted(directory.glob("TEST-*.xml")):
        suite = ElementTree.parse(path).getroot()
        name = path.stem.removeprefix("TEST-")
        if suite.tag != "testsuite" or not JAVA_CLASS_NAME.fullmatch(name):
            raise ValueError("Invalid JUnit test suite")
        cases = suite.findall("testcase")
        if any(case.get("classname") != name for case in cases):
            raise ValueError("Unexpected JUnit test class")
        counts = [suite.get(field, "") for field in ("tests", "skipped", "failures", "errors")]
        if not all(count.isascii() and count.isdecimal() for count in counts):
            raise ValueError("Invalid JUnit test counts")
        total, declared_skips, declared_failures, errors = map(int, counts)
        skipped = sum(case.find("skipped") is not None for case in cases)
        if skipped and any(case.find("skipped") is not None and
                           (name, case.get("name")) not in allowed_skips for case in cases):
            raise ValueError("Unexpected skipped test")
        failures = sum(case.find("failure") is not None or case.find("error") is not None for case in cases)
        if (total != len(cases) or declared_skips != skipped or declared_failures + errors != failures):
            raise ValueError("Inconsistent JUnit test counts")
        if not cases:
            continue
        results.classes.add(name)
        results.tests += len(cases)
        results.failures += failures
        results.skipped += skipped
    if not results.classes:
        raise ValueError("No test reports")
    return results


def verify_app(backend, shard, plan):
    report_root = backend / "app" / XML_RESULTS
    discovery = (report_root.parent / "ci-app-test-inventory.txt").read_text(encoding="utf-8").splitlines()
    if not discovery or len(set(discovery)) != len(discovery) or not all(map(JAVA_CLASS_NAME.fullmatch, discovery)):
        raise ValueError("Invalid app test inventory")
    assigned = set().union(*plan.values())
    owners = {name.split("$", 1)[0] for name in discovery}
    if sum(map(len, plan.values())) != len(assigned) or assigned - owners:
        raise ValueError("Invalid PostgreSQL app class inventory")
    selected = owners - assigned if shard == "app-h2" else plan[shard]
    expected = {name for name in discovery if name.split("$", 1)[0] in selected}
    actual = read_results(report_root / "test", (LOAD_TEST,) if shard == "app-pg-b" else ())
    if expected != actual.classes:
        missing = len(expected - actual.classes)
        unexpected = len(actual.classes - expected)
        raise ValueError(f"App class coverage mismatch (missing {missing}, unexpected {unexpected})")
    return actual


def test_classes(source_root):
    """The top-level classes under a test source root that have tests of their own, of a nested class or of a parent."""
    found = {}
    for path in sorted(source_root.rglob("*.java")):
        source = read_source(path)
        package = re.search(r"\bpackage\s+([\w.]+)\s*;", source)
        declaration = re.search(
            rf"\b(abstract\s+)?(?:class|interface|record)\s+{re.escape(path.stem)}\b(?:\s+extends\s+(?:[\w.]+\.)?(\w+))?",
            source)
        if declaration:
            found[path.stem] = (f"{package[1]}.{path.stem}" if package else path.stem, bool(declaration[1]),
                                declaration[2], bool(TEST_ANNOTATION.search(source)))

    def tested(name, seen=()):
        if name not in found or name in seen:
            return False
        _, _, parent, own = found[name]
        return own or tested(parent, (*seen, name))

    return {name for simple, (name, abstract, _, _) in found.items() if not abstract and tested(simple)}


def verify_module(project, results):
    """A shared test alone must not stand in for the tests of a module that never ran."""
    expected = test_classes(project / "src/test/java")
    missing = expected - {name.split("$", 1)[0] for name in results.classes}
    if missing:
        raise ValueError(f"{project.name}: {len(missing)} of {len(expected)} test classes have no report: "
                         + ", ".join(sorted(missing)[:5]))
    return results


def module_reports(backend, shard="modules"):
    services = set().union(*SERVICE_SHARDS.values())
    projects = [backend / name for name in sorted(SERVICE_SHARDS[shard])] if shard in SERVICE_SHARDS else [
        project for project in (backend, *sorted(backend.iterdir())) if project.name not in services | {"app"}]
    for project in projects:
        directory = project / XML_RESULTS / "test"
        if shard in SERVICE_SHARDS or directory.is_dir() or any((project / "src/test/java").rglob("*.java")):
            yield project.name, verify_module(project, read_results(directory))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("backend", type=Path)
    parser.add_argument("action", choices=["prepare", "modules", *SERVICE_SHARDS, "app-h2", *PG_DOMAINS])
    parser.add_argument("--plan-dir", type=Path)
    args = parser.parse_args()
    module_shards = {"modules", *SERVICE_SHARDS}
    try:
        plan = app_plan(args.backend / "app/src/test/java") if args.action not in module_shards else {}
        if args.action == "prepare":
            args.plan_dir.mkdir(parents=True, exist_ok=True)
            for shard, names in plan.items():
                if not names:
                    raise ValueError("Empty PostgreSQL app shard")
                (args.plan_dir / shard).write_text("\n".join(sorted(names)) + "\n", encoding="utf-8")
            return 0

        reports = list(module_reports(args.backend, args.action)) if args.action in module_shards else [
            (args.action, verify_app(args.backend, args.action, plan))
        ]
        print("| Group | Suites | Tests | Skipped | Failed |")
        print("|---|---:|---:|---:|---:|")
        for name, result in reports:
            print(f"| {name} | {len(result.classes)} | {result.tests} | {result.skipped} | {result.failures} |")
        if not reports or any(result.failures or result.skipped == result.tests for _, result in reports):
            raise ValueError("A test group failed or ran no tests")
    except (ElementTree.ParseError, OSError):
        print("Test inventory is missing or unreadable.")
        return 1
    except ValueError as error:
        print(error)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
