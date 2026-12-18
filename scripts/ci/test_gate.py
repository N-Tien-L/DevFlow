import json
import subprocess
import unittest
from pathlib import Path


class GateTests(unittest.TestCase):
    def test_gate(self):
        workflow = Path(".github/workflows/ci.yml").read_text()
        query = workflow.split("jq -e '")[1].split("' <<<")[0]
        for selected, result, passes in [
            ("true", "success", True), ("false", "skipped", True),
            ("true", "failure", False), ("true", "cancelled", False),
            ("true", "skipped", False), ("", "skipped", False),
        ]:
            with self.subTest(selected=selected, result=result):
                outputs = dict.fromkeys(["backend", "frontend", "spec", "tools"], selected)
                needs = {job: {"result": result} for job in outputs}
                needs["changes"] = {"outputs": outputs, "result": "success"}
                run = subprocess.run(["jq", "-e", query], text=True,
                                     input=json.dumps(needs), capture_output=True)
                self.assertEqual(run.returncode, 0 if passes else 1, run.stderr)
