"""Replay DevFlow tests on a disposable copy of a committed revision."""
import argparse
import csv
import json
import os
from pathlib import Path
import shutil
import subprocess as sp
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
DOC = ROOT / "docs/reviews/2026-12-28-t085"
PATCH = dict(p0="p0-review-tests", p1="p1-repro", bulk="bulk-state",
             followup="followup-tests", mobile="mobile-inbox-404")
BASE = dict(p0="f3c4b1d7", bulk="f3c4b1d7", p1="454dac80", followup="f5c2b5b5", mobile="a73cba4")
MODES = ("quick", "backend", "web", "split-ui", "gate", "load", "all", *PATCH)
FILTERS = {
    "p0": {"service-board": ["BoardAttachmentSplitIntegrationTest.review*"],
           "gateway": ["GatewayStompRelayIntegrationTest.review*"],
           "service-notification": ["ChatWebhookDeliveryIntegrationTest.review*"]},
    "p1": {"service-board": ["BoardRecurringSplitIntegrationTest.healthyScheduleBeyondScanWindow",
                             "BoardRecurringSplitIntegrationTest.oneUnansweredScheduleDoesNotStopOthersAndLeavesNoDecisionBehind"],
           "service-gitci": ["GitCiSplitHttpIntegrationTest.throttleDelayStartsAtResponse",
                             "GitCiSplitHttpIntegrationTest.countsOnlyRequestsThatGitHubAnsweredAndWaitsAsLongAsTheMonolith"],
           "gateway": ["GatewayChatIntegrationTest.replacementDuringDelivery",
                       "GatewayChatIntegrationTest.aNewQuestionInTheSameConversationReplacesTheAnswer"]},
    "bulk": {"service-board": ["BoardAutomationSplitIntegrationTest.theLargestBulkEditWithRulesFitsTheBudget"]},
    "followup": {"service-board": ["BoardGitEventHintsTest"],
                 "service-ai": ["AiDeadlineRiskIntegrationTest.repeatedCappedScansKeepSelectingTheSameHighRiskTasks",
                                "AiCiSummaryProviderIntegrationTest.compareUncertainGaugeWithSqlCount"]},
    "load": {"app": ["CiWorkflowWebhookHttpIntegrationTest.sustainsOneHundredCompletedFailuresPerMinuteForTenMinutesWithSlowGitHub"]},
}
MINIMUM = {"p0": 6, "p1": 6, "followup": 11}


def junit(src, output):
    rows = []
    for path in sorted((src / "backend").glob("*/build/test-results/test/TEST-*.xml")):
        suite = ET.parse(path).getroot()
        cases = suite.findall("testcase")
        counts = [sum(c.find(k) is not None for c in cases) for k in ("failure", "error", "skipped")]
        if [len(cases), *counts] != [int(suite.get(k)) for k in ("tests", "failures", "errors", "skipped")]:
            raise ValueError("JUnit counts disagree")
        rows.append([path.parts[-5], path.stem[5:], len(cases), *counts])
    with output.open("w") as f:
        writer = csv.writer(f)
        writer.writerow(["module", "suite", "tests", "failed", "errors", "skipped"])
        writer.writerows(rows)
    return dict(zip(("tests", "failed", "errors", "skipped"),
                    (sum(row[i] for row in rows) for i in range(2, 6))))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=MODES, nargs="?", default="quick")
    parser.add_argument("--ref", default="HEAD", help="Commit or 'baseline' for historical regression patches")
    parser.add_argument("--repo", type=Path, default=Path.cwd(), help="Local checkout to test")
    parser.add_argument("--prepare", action="store_true", help="Only extract and check patches")
    parser.add_argument("--keep", action="store_true", help="Retain source copy and XML for local diagnosis")
    args = parser.parse_args()
    mode = args.mode
    if mode == "gate":
        from preflight import check
        if not args.prepare and not check("gate", Path.cwd()):
            return 2
    repo = args.repo.resolve()
    if args.ref == "baseline" and mode not in BASE:
        parser.error("baseline needs a regression mode")
    ref = BASE[mode] if args.ref == "baseline" else args.ref
    if mode == "mobile" and not (repo / "__tests__/m006-inbox.test.tsx").is_file():
        parser.error("mobile requires --repo pointing to a DevFlow-mobile checkout")
    sha = sp.check_output(["git", "-C", repo, "rev-parse", "--verify", "--end-of-options",
                           ref + "^{commit}"], text=True).strip()
    os.umask(0o077)
    results = Path.home() / ".local/state/devflow-qa/runs"
    results.mkdir(exist_ok=True, parents=True)
    run = Path(tempfile.mkdtemp(prefix=mode + "-", dir=results))
    src = run / "source"
    src.mkdir()
    print(f"{mode} {sha}\nResults: {run}", flush=True)
    info = dict(mode=mode, revision=sha, prepared=False, steps=[], status="ERROR")
    env = {k: v for k, v in os.environ.items() if k in {
        "HOME", "PATH", "USER", "LANG", "JAVA_HOME", "GRADLE_USER_HOME", "DOCKER_HOST",
        "DOCKER_CONTEXT", "XDG_RUNTIME_DIR", "DOCKER_CONFIG", "TMPDIR", "TZ", "CI"}}
    env["COMPOSE_PROJECT_NAME"] = "qa-" + run.name
    started = time.monotonic()

    def step(name, command, folder=".", **extra):
        with (run / (name + ".log")).open("wb") as log:
            rc = sp.run(command, cwd=src / folder, env={**env, **extra},
                        stdout=log, stderr=sp.STDOUT).returncode
        info["steps"].append(dict(name=name, exit=rc))
        print(f"{name} exit={rc}", flush=True)
        return rc == 0

    try:
        with sp.Popen(["git", "-C", repo, "archive", sha], stdout=sp.PIPE) as archive:
            sp.run(["tar", "-x", "-C", src], stdin=archive.stdout, check=True)
            if archive.wait():
                raise RuntimeError("git archive failed")
        if mode in PATCH:
            patch = DOC / (PATCH[mode] + ".patch")
            if not step("patch-check", ["git", "apply", "--check", patch]) or not step(
                    "patch", ["git", "apply", patch]):
                info["status"] = "PATCH_CONFLICT"
                return 2
        info["prepared"] = True
        if args.prepare:
            info["status"] = "PREPARED"
            return 0
        ok = True
        if mode in ("quick", "all"):
            for group in ("ci", "split"):
                ok &= step(group, [sys.executable, "-m", "unittest", "discover", "-s", "scripts/" + group])
            ok &= step("spec", ["openspec", "validate", "--all", "--strict"])
        if mode in ("web", "split-ui", "all"):
            installed = step("npm", ["npm", "ci"], "frontend")
            ok &= installed
            if installed:
                ok &= step("lint", ["npm", "run", "lint"], "frontend")
                ok &= step("vitest", ["npm", "test", "--", "--maxWorkers=2"], "frontend",
                           VITE_SPLIT_STACK="true" if mode == "split-ui" else "")
                ok &= step("build", ["npm", "run", "build"], "frontend", VITE_SPLIT_STACK="true")
        if mode == "mobile":
            ok &= step("npm", ["npm", "ci", "--ignore-scripts"]) and step("jest", [
                "npm", "test", "--", "--runInBand", "--forceExit", "__tests__/m006-inbox.test.tsx",
                "-t", "shows only the alert"])
        if mode in FILTERS or mode in ("backend", "gate", "all"):
            workers = 1 if mode in ("bulk", "load") else 2
            cmd = ["./gradlew", "--continue", "--no-build-cache", f"--max-workers={workers}",
                   ":verifyModuleBoundaries"]
            if mode == "gate":
                cmd.append(":splitBootJars")
            elif mode in FILTERS:
                for module, tests in FILTERS[mode].items():
                    cmd.append(f":{module}:test")
                    for test in tests:
                        cmd += ["--tests", "*" + test]
            else:
                cmd.append("check")
            built = step("gradle", cmd, "backend", DEVFLOW_T025_LOAD_TEST="true" if mode == "load" else "false")
            ok &= built
            if mode == "gate":
                if built:
                    ok &= step("gate", ["bash", "scripts/split/gate_a_smoke.sh"])
            else:
                counts = info["junit"] = junit(src, run / "junit.csv")
                print(counts)
                ok &= counts["tests"] - counts["skipped"] >= MINIMUM.get(mode, 1)
                ok &= not (counts["errors"] or counts["failed"])
                if mode in FILTERS:
                    ok &= not counts["skipped"]
        info["status"] = "PASS" if ok else "FAIL"
        return 0 if ok else 1
    finally:
        info["seconds"] = round(time.monotonic() - started, 2)
        (run / "summary.json").write_text(json.dumps(info, indent=2) + "\n")
        if not args.keep:
            shutil.rmtree(src)
        print(info["status"])


if __name__ == "__main__":
    sys.exit(main())
