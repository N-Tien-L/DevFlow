#!/usr/bin/env python3
"""Deterministic verification gate (Stripe Minions style) for DevFlow slices.

Enforces unbypassable post-worker checks outside the LLM:
  1. File scope boundary (tracked diff + untracked files must match --allow-glob).
  2. Frozen Acceptance Test integrity (SHA-256 manifest locked before dispatch).
  3. Anti-reward-hacking & anti-entropy diff scan (@Disabled/@Ignore, removed assertions,
     new UnsupportedOperationException / TODO stubs).
  4. JUnit XML test count verification (executed >= baseline + min_new_tests, 0 fail/err/skip),
     optionally running a Gradle/test command first.

Exit codes:
  0 = PASS (all deterministic gates succeeded)
  1 = FAIL (one or more gates failed)
  2 = Usage / environment error
"""
import argparse
import fnmatch
import hashlib
import json
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def run_cmd(cmd: list[str] | str, cwd: Path, shell: bool = False) -> tuple[int, str, str]:
    proc = subprocess.run(cmd, cwd=str(cwd), shell=shell, capture_output=True, text=True)
    return proc.returncode, proc.stdout, proc.stderr


def cmd_lock_frozen(repo: Path, files: list[str], out_path: Path) -> int:
    manifest = {"repo": str(repo.resolve()), "frozen_tests": {}}
    missing = []
    for rel in files:
        p = (repo / rel).resolve()
        if not p.is_file():
            missing.append(rel)
            continue
        manifest["frozen_tests"][rel] = sha256_file(p)
    if missing:
        print(f"ERROR: Missing frozen test files: {missing}", file=sys.stderr)
        return 2
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"Locked {len(manifest['frozen_tests'])} frozen test file(s) -> {out_path}")
    return 0


def get_changed_files(repo: Path, base_ref: str | None) -> tuple[list[str], str]:
    files: set[str] = set()
    if base_ref:
        rc, out, err = run_cmd(["git", "diff", "--name-only", base_ref], repo)
        if rc != 0:
            return [], f"git diff failed: {err.strip()}"
        files.update(line.strip() for line in out.splitlines() if line.strip())
    else:
        for extra in ([], ["--cached"]):
            rc, out, err = run_cmd(["git", "diff", "--name-only", *extra], repo)
            if rc != 0:
                return [], f"git diff failed: {err.strip()}"
            files.update(line.strip() for line in out.splitlines() if line.strip())

    rc, out, err = run_cmd(["git", "ls-files", "--others", "--exclude-standard"], repo)
    if rc != 0:
        return [], f"git ls-files failed: {err.strip()}"
    files.update(line.strip() for line in out.splitlines() if line.strip())
    return sorted(files), ""


def get_unified_diff(repo: Path, base_ref: str | None) -> str:
    cmd = ["git", "diff", "-U0"]
    if base_ref:
        cmd.append(base_ref)
    rc, out, _ = run_cmd(cmd, repo)
    return out if rc == 0 else ""


def check_scope(changed: list[str], allow_globs: list[str]) -> list[str]:
    if not allow_globs:
        return []
    violations = []
    for f in changed:
        if not any(fnmatch.fnmatch(f, g) for g in allow_globs):
            violations.append(f)
    return violations


def check_frozen(repo: Path, manifest_path: Path) -> list[str]:
    data = json.loads(manifest_path.read_text(encoding="utf-8"))
    errors = []
    for rel, expected_hash in data.get("frozen_tests", {}).items():
        p = repo / rel
        if not p.is_file():
            errors.append(f"DELETED frozen test: {rel}")
            continue
        actual = sha256_file(p)
        if actual != expected_hash:
            errors.append(f"MODIFIED frozen test (reward-hacking alert): {rel}")
    return errors


def check_diff_hygiene(diff_text: str, repo: Path, untracked: list[str]) -> list[str]:
    findings = []
    current_file = ""
    is_test_file = False

    bad_added_patterns = [
        (re.compile(r"@Disabled\b|@Ignore\b"), "Added @Disabled/@Ignore"),
        (re.compile(r"Assumptions\.assume|Assume\.assume"), "Added test assumption skip"),
        (re.compile(r"throw\s+new\s+UnsupportedOperationException"), "Added UnsupportedOperationException stub"),
        (re.compile(r"//\s*TODO\b|//\s*FIXME\b"), "Added TODO/FIXME stub"),
    ]
    removed_assert_re = re.compile(r"\b(assert[A-Z]\w*|assertThat|verify|expect)\s*\(")

    for line in diff_text.splitlines():
        if line.startswith("+++ b/"):
            current_file = line[6:].strip()
            is_test_file = ("/test/" in current_file or current_file.endswith("Test.java") or ".test." in current_file)
            continue
        if line.startswith("+") and not line.startswith("+++"):
            content = line[1:]
            for pat, label in bad_added_patterns:
                if pat.search(content):
                    findings.append(f"{label} in {current_file}: {content.strip()[:100]}")
        elif line.startswith("-") and not line.startswith("---") and is_test_file:
            content = line[1:]
            if removed_assert_re.search(content):
                findings.append(f"Removed assertion in existing test {current_file}: {content.strip()[:100]}")

    # Also scan newly added untracked source/test files for @Disabled or UnsupportedOperationException
    for rel in untracked:
        p = repo / rel
        if not p.is_file() or p.suffix not in (".java", ".ts", ".tsx", ".kt"):
            continue
        try:
            text = p.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        for idx, l in enumerate(text.splitlines(), 1):
            for pat, label in bad_added_patterns:
                if pat.search(l):
                    findings.append(f"{label} in new file {rel}:L{idx}: {l.strip()[:100]}")
    return findings


def parse_junit_dir(junit_dir: Path) -> dict:
    if not junit_dir.is_dir():
        return {"error": f"JUnit XML directory not found: {junit_dir}"}
    xml_files = sorted(junit_dir.glob("TEST-*.xml"))
    if not xml_files:
        return {"error": f"No TEST-*.xml files found in {junit_dir}"}
    total = failures = errors = skipped = 0
    suites = 0
    for xf in xml_files:
        try:
            root = ET.parse(xf).getroot()
        except ET.ParseError as e:
            return {"error": f"Malformed XML {xf.name}: {e}"}
        suite_nodes = [root] if root.tag == "testsuite" else list(root.findall("testsuite"))
        for node in suite_nodes:
            suites += 1
            total += int(node.attrib.get("tests", 0))
            failures += int(node.attrib.get("failures", 0))
            errors += int(node.attrib.get("errors", 0))
            skipped += int(node.attrib.get("skipped", 0))
    return {
        "suites": suites,
        "tests": total,
        "failures": failures,
        "errors": errors,
        "skipped": skipped,
        "executed": total - skipped,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Deterministic slice verification gate for DevFlow.")
    parser.add_argument("--slice-config", help="Path to slice-<id>.json config (prevents cross-worker flag mixups)")
    parser.add_argument("--repo", default=None, help="Repository root path")
    parser.add_argument("--lock-frozen", nargs="+", help="Lock SHA-256 of frozen acceptance test files")
    parser.add_argument("--manifest", help="Path to frozen-tests SHA-256 manifest JSON")
    parser.add_argument("--base-ref", help="Optional git base ref (default: working tree + index vs HEAD)")
    parser.add_argument("--allow-glob", action="append", default=[], help="Allowed write glob (repeatable)")
    parser.add_argument("--run-cmd", help="Optional verification command to execute (e.g. Gradle)")
    parser.add_argument("--cmd-cwd", help="Working directory for --run-cmd (default: --repo)")
    parser.add_argument("--junit-dir", help="Directory containing JUnit TEST-*.xml reports")
    parser.add_argument("--baseline-tests", type=int, default=None, help="Baseline test count (e.g. 228)")
    parser.add_argument("--min-new-tests", type=int, default=None, help="Minimum new tests required above baseline")
    parser.add_argument("--json", action="store_true", help="Output JSON summary")
    args = parser.parse_args()

    slice_id = None
    if args.slice_config:
        cfg = json.loads(Path(args.slice_config).read_text(encoding="utf-8"))
        slice_id = cfg.get("slice_id")
        if args.repo is None and cfg.get("repo"):
            args.repo = cfg["repo"]
        if args.manifest is None and cfg.get("manifest"):
            args.manifest = cfg["manifest"]
        if args.base_ref is None and cfg.get("base_ref"):
            args.base_ref = cfg["base_ref"]
        if not args.allow_glob and cfg.get("allow_globs"):
            args.allow_glob = list(cfg["allow_globs"])
        if args.run_cmd is None and cfg.get("run_cmd"):
            args.run_cmd = cfg["run_cmd"]
        if args.cmd_cwd is None and cfg.get("cmd_cwd"):
            args.cmd_cwd = cfg["cmd_cwd"]
        if args.junit_dir is None and cfg.get("junit_dir"):
            args.junit_dir = cfg["junit_dir"]
        if args.baseline_tests is None and "baseline_tests" in cfg:
            args.baseline_tests = int(cfg["baseline_tests"])
        if args.min_new_tests is None and "min_new_tests" in cfg:
            args.min_new_tests = int(cfg["min_new_tests"])

    if args.repo is None:
        args.repo = "."
    if args.baseline_tests is None:
        args.baseline_tests = 0
    if args.min_new_tests is None:
        args.min_new_tests = 0

    repo = Path(args.repo).resolve()
    if args.lock_frozen:
        if not args.manifest:
            print("ERROR: --lock-frozen requires --manifest <path>", file=sys.stderr)
            return 2
        return cmd_lock_frozen(repo, args.lock_frozen, Path(args.manifest))

    report = {"status": "PASS", "slice_id": slice_id, "checks": {}, "failures": []}

    changed, err = get_changed_files(repo, args.base_ref)
    if err:
        print(f"ERROR: {err}", file=sys.stderr)
        return 2
    rc_u, out_u, _ = run_cmd(["git", "ls-files", "--others", "--exclude-standard"], repo)
    untracked = [l.strip() for l in out_u.splitlines() if l.strip()] if rc_u == 0 else []
    report["changed_files_count"] = len(changed)

    # 1. Scope check
    if args.allow_glob:
        violations = check_scope(changed, args.allow_glob)
        report["checks"]["scope"] = {"pass": not violations, "violations": violations}
        if violations:
            report["failures"].append(f"Scope violation ({len(violations)} file(s)): {violations[:5]}")

    # 2. Frozen acceptance tests check
    if args.manifest:
        frozen_errs = check_frozen(repo, Path(args.manifest))
        report["checks"]["frozen_tests"] = {"pass": not frozen_errs, "errors": frozen_errs}
        if frozen_errs:
            report["failures"].extend(frozen_errs)

    # 3. Diff hygiene / anti-reward-hacking & anti-entropy
    diff_text = get_unified_diff(repo, args.base_ref)
    hygiene = check_diff_hygiene(diff_text, repo, untracked)
    report["checks"]["diff_hygiene"] = {"pass": not hygiene, "findings": hygiene}
    if hygiene:
        report["failures"].append(f"Diff hygiene/reward-hacking flags ({len(hygiene)}): {hygiene[:5]}")

    # 4. Optional command execution
    if args.run_cmd:
        cmd_cwd = Path(args.cmd_cwd).resolve() if args.cmd_cwd else repo
        rc, _, stderr = run_cmd(args.run_cmd, cmd_cwd, shell=True)
        report["checks"]["command"] = {"pass": rc == 0, "exit_code": rc, "cmd": args.run_cmd}
        if rc != 0:
            report["failures"].append(f"Verification command failed (exit={rc}): {stderr.strip()[:200]}")

    # 5. JUnit XML anti-false-green check
    if args.junit_dir:
        junit = parse_junit_dir(Path(args.junit_dir))
        if "error" in junit:
            report["checks"]["junit"] = {"pass": False, "error": junit["error"]}
            report["failures"].append(junit["error"])
        else:
            required = args.baseline_tests + args.min_new_tests
            ok = (
                junit["failures"] == 0
                and junit["errors"] == 0
                and junit["skipped"] == 0
                and junit["executed"] >= required
            )
            junit["baseline"] = args.baseline_tests
            junit["required_min"] = required
            junit["delta"] = junit["executed"] - args.baseline_tests
            junit["pass"] = ok
            report["checks"]["junit"] = junit
            if not ok:
                report["failures"].append(
                    f"JUnit gate failed (anti-false-green): executed={junit['executed']} "
                    f"(required>={required}, delta={junit['delta']}), "
                    f"failures={junit['failures']}, errors={junit['errors']}, skipped={junit['skipped']}"
                )

    if report["failures"]:
        report["status"] = "FAIL"

    if args.json:
        print(json.dumps(report, indent=2, ensure_ascii=False))
    else:
        print(f"=== VERIFY-SLICE RESULT: {report['status']} (changed files: {len(changed)}) ===")
        for name, res in report["checks"].items():
            mark = "PASS" if res.get("pass") else "FAIL"
            print(f"  [{mark}] {name}")
        if report["failures"]:
            print("Failures:")
            for f in report["failures"]:
                print(f"  - {f}")

    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
