import json
import re
import subprocess
import unittest
from pathlib import Path

from scope import STAGES


class GateTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        workflow = Path(".github/workflows/ci.yml").read_text()
        cls.query = workflow.split("jq -e '")[1].split("' <<<")[0]

    def test_the_gate_waits_for_every_job(self):
        workflow = Path(".github/workflows/ci.yml").read_text()
        jobs = set(re.findall(r"^  ([\w-]+):$", workflow.split("\njobs:\n")[1], re.MULTILINE)) - {"gate"}
        needs = re.search(r"^    needs: \[(changes, .*)\]$", workflow, re.MULTILINE)[1]
        self.assertEqual(set(needs.split(", ")), jobs)
        for job in jobs - {"changes"}:
            self.assertIn(f'"{job}"', self.query)

    def setUp(self):
        self.scopes = ["backend", "split", "frontend", "spec", "tools"]
        self.shards = ["backend-modules", "backend-services-a", "backend-services-b", "backend-services-c",
                       "backend-h2", "backend-pg-a", "backend-pg-b", "backend-pg-c"]
        self.stages = ["static", "rehearse", "rehearse-pgvector", "gate-a"]
        self.needs = {"changes": {"outputs": dict.fromkeys(self.scopes, "true"), "result": "success"}}
        self.needs["changes"]["outputs"].update(tested="false", stages=json.dumps(self.stages))
        self.needs.update({job: {"result": "success"} for job in self.scopes[2:]})
        self.needs.update({job: {"result": "success", "outputs": {"proof": "ok"}} for job in self.shards})
        self.needs["split"] = {"result": "success", "outputs": dict.fromkeys(self.stages, "ok")}

    def assertGate(self, passes):
        run = subprocess.run(["jq", "-e", self.query], text=True,
                             input=json.dumps(self.needs), capture_output=True)
        self.assertEqual(run.returncode, 0 if passes else 1, run.stderr)

    def test_selected_and_unselected_jobs(self):
        self.assertGate(True)
        self.needs["changes"]["outputs"].update(backend="false", split="false", spec="false")
        self.needs["spec"]["result"] = "skipped"
        for job in [*self.shards, "split"]:
            self.needs[job] = {"result": "skipped"}
        self.assertGate(True)
        self.needs[self.shards[0]]["result"] = "success"
        self.assertGate(False)

    def test_shards_and_split_are_selected_separately(self):
        self.needs["changes"]["outputs"]["split"] = "false"
        self.assertGate(False)
        split = self.needs["split"]
        self.needs["split"] = {"result": "skipped"}
        self.assertGate(True)
        self.needs["changes"]["outputs"].update(backend="false", split="true")
        self.needs["split"] = split
        self.assertGate(False)
        for job in self.shards:
            self.needs[job] = {"result": "skipped"}
        self.assertGate(True)

    def test_every_shard_requires_success_and_proof(self):
        for job in [*self.shards, "split"]:
            original = self.needs[job]
            for result in ("failure", "cancelled", "skipped", "success", None):
                with self.subTest(job=job, result=result):
                    if result is None:
                        del self.needs[job]
                    elif result == "success":
                        self.needs[job] = {"result": result}
                    else:
                        self.needs[job] = {**original, "result": result}
                    self.assertGate(False)
            self.needs[job] = original

    def test_every_split_stage_requires_proof(self):
        workflow = Path(".github/workflows/ci.yml").read_text()
        self.assertEqual(STAGES, self.stages)
        for stage in self.stages:
            with self.subTest(stage=stage):
                self.assertIn(f"      {stage}: ${{{{ steps.verify.outputs.{stage} }}}}\n", workflow)
                del self.needs["split"]["outputs"][stage]
                self.assertGate(False)
                self.needs["split"]["outputs"][stage] = "ok"

    def test_only_a_tested_merge_may_leave_out_stages(self):
        outputs = self.needs["changes"]["outputs"]
        self.needs["split"]["outputs"] = {"static": "ok"}
        outputs["stages"] = '["static"]'
        self.assertGate(False)
        outputs["tested"] = "true"
        self.assertGate(True)
        for stages in ("[]", '["rehearse"]', json.dumps(self.stages)):
            with self.subTest(stages=stages):
                outputs["stages"] = stages
                self.assertGate(False)
        outputs["stages"] = '["static"]'
        self.needs["split"]["outputs"] = {}
        self.assertGate(False)

    def test_scope_failure_and_missing_or_invalid_outputs(self):
        for result in ("failure", "cancelled", "skipped"):
            with self.subTest(result=result):
                self.needs["changes"]["result"] = result
                self.assertGate(False)
        self.needs["changes"]["result"] = "success"
        for scope in self.scopes:
            with self.subTest(scope=scope):
                del self.needs["changes"]["outputs"][scope]
                self.assertGate(False)
                self.needs["changes"]["outputs"][scope] = "unexpected"
                self.assertGate(False)
                self.needs["changes"]["outputs"][scope] = "true"

    def test_selected_non_backend_jobs_must_succeed(self):
        for job in self.scopes[2:]:
            for result in ("failure", "cancelled", "skipped", None):
                with self.subTest(job=job, result=result):
                    self.needs[job] = {"result": result}
                    self.assertGate(False)
            self.needs[job] = {"result": "success"}
