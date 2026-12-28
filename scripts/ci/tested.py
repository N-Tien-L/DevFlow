"""Decide whether a push to develop holds exactly the files that its pull request tested."""
import json
import subprocess


def github(path):
    return json.loads(subprocess.check_output(["gh", "api", path], text=True, timeout=30))


def tested(repo, before, pushed, api=github):
    """Any doubt or error means no, and the push is then checked like a pull request."""
    try:
        commit = api(f"repos/{repo}/commits/{pushed}")
        if [parent["sha"] for parent in commit["parents"]] != [before]:
            return False  # Not one squash commit on the previous tip.
        pulls = [pull for pull in api(f"repos/{repo}/commits/{pushed}/pulls")
                 if pull["merged_at"] and pull["merge_commit_sha"] == pushed and pull["base"]["ref"] == "develop"]
        if len(pulls) != 1:
            return False
        head = pulls[0]["head"]["sha"]
        # A run of the same head for another base tested other files. Runs do not name closed pull requests.
        if [pull["number"] for pull in api(f"repos/{repo}/commits/{head}/pulls")
                if pull["head"]["sha"] == head] != [pulls[0]["number"]]:
            return False
        # The run tested head merged into develop. That is head itself once head contains develop.
        if api(f"repos/{repo}/compare/{before}...{head}")["behind_by"] != 0:
            return False
        if api(f"repos/{repo}/commits/{head}")["commit"]["tree"]["sha"] != commit["commit"]["tree"]["sha"]:
            return False
        runs = [run for run in api(f"repos/{repo}/actions/workflows/ci.yml/runs"
                                   f"?head_sha={head}&event=pull_request&per_page=100")["workflow_runs"]
                if run["conclusion"] != "skipped"]  # Edits of the title or body.
        return bool(runs) and max(runs, key=lambda run: run["run_number"])["conclusion"] == "success"
    except (subprocess.SubprocessError, OSError, ValueError, LookupError, TypeError):
        return False
