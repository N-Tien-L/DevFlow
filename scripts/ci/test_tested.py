import copy
import subprocess
import unittest

from tested import tested

BASE = {
    "commits/new": {"parents": [{"sha": "old"}], "commit": {"tree": {"sha": "t"}}},
    "commits/new/pulls": [
        {"number": 7, "merged_at": "x", "merge_commit_sha": "new", "base": {"ref": "develop"}, "head": {"sha": "head"}},
        {"number": 8, "merged_at": None, "merge_commit_sha": "y", "base": {"ref": "develop"}, "head": {"sha": "z"}}],
    "commits/head/pulls": [{"number": 7, "head": {"sha": "head"}}, {"number": 9, "head": {"sha": "later"}}],
    "compare/old...head": {"behind_by": 0},
    "commits/head": {"commit": {"tree": {"sha": "t"}}},
    "actions/workflows/ci.yml/runs?head_sha=head&event=pull_request&per_page=100": {"workflow_runs": [
        {"run_number": 3, "conclusion": "skipped"}, {"run_number": 2, "conclusion": "success"},
        {"run_number": 1, "conclusion": "cancelled"}]},
}
RUNS = next(key for key in BASE if key.startswith("actions"))


class TestedTests(unittest.TestCase):
    def ask(self, data):
        return tested("o/r", "old", "new", lambda path: data[path.removeprefix("repos/o/r/")])

    def test_same_files_with_a_green_run(self):
        self.assertTrue(self.ask(BASE))

    def test_any_doubt_runs_everything(self):
        def change(name, edit):
            data = copy.deepcopy(BASE)
            edit(data)
            with self.subTest(name):
                self.assertFalse(self.ask(data))

        change("several commits", lambda d: d["commits/new"].update(parents=[{"sha": "other"}]))
        change("merge commit", lambda d: d["commits/new"]["parents"].append({"sha": "x"}))
        change("direct push", lambda d: d.update({"commits/new/pulls": []}))
        change("not merged", lambda d: d["commits/new/pulls"][0].update(merged_at=None))
        change("merged elsewhere", lambda d: d["commits/new/pulls"][0].update(base={"ref": "main"}))
        change("head shared by two pull requests", lambda d: d["commits/head/pulls"][1].update(head={"sha": "head"}))
        change("develop moved on", lambda d: d["compare/old...head"].update(behind_by=1))
        change("other files", lambda d: d["commits/head"]["commit"]["tree"].update(sha="u"))
        change("no run", lambda d: d[RUNS].update(workflow_runs=[]))
        for conclusion in ("failure", "cancelled", None):
            change(f"latest run {conclusion}", lambda d: d[RUNS]["workflow_runs"].append(
                {"run_number": 4, "conclusion": conclusion}))
        for key in BASE:
            change(f"no answer for {key}", lambda d: d.pop(key))
            change(f"unexpected answer for {key}", lambda d: d.update({key: None}))

    def test_failed_request(self):
        def api(path):
            raise subprocess.CalledProcessError(1, "gh")
        self.assertFalse(tested("o/r", "old", "new", api))


if __name__ == "__main__":
    unittest.main()
