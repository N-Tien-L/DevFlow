"""Prepare private, non-executable trial records. Never grants access or runs inference."""

import json
import os
import subprocess
import tempfile
from pathlib import Path

from prepare import (
    BRIEF,
    FINGERPRINT,
    MODEL,
    ROOT,
    SRC,
    TREE,
    WORK,
    config,
    digest,
    prepare,
    require,
)
from runner import LIMIT, MARKS

ORDER = ("A1", "B1", "B2", "A2", "A3", "B3")
BRANCH = "feature/T-064-workspace-settings-and-audit-log-ui"


def git(*args):
    return subprocess.check_output(["git", "--no-optional-locks", *args], cwd=WORK)


def verify_checkout(base):
    require(git("branch", "--show-current").decode().strip() == BRANCH, "Wrong branch")
    require(git("rev-parse", "HEAD").startswith(b"e6ad9ea"), "Wrong base")
    tracked = git("ls-files", "--cached", "--others", "--exclude-standard", "-z")
    paths = set(tracked.decode().split("\0")) - {""}
    require(paths == set(base), "Checkout path drift")
    for name, (sha, executable) in base.items():
        file = WORK / name
        require(
            not file.is_symlink() and file.resolve().is_relative_to(WORK), "Unsafe path"
        )
        require(bool(file.stat().st_mode & 0o100) == executable, "Executable drift")
        require(digest(file.read_bytes()) == sha, "Checkout content drift")


def plan():
    os.umask(0o077)
    folder = Path(tempfile.mkdtemp(prefix="round1-preflight-", dir=ROOT))
    with tempfile.TemporaryDirectory(dir=folder) as temp:
        source = Path(temp) / "baseline"
        require(prepare(source) == FINGERPRINT, "Historical input mismatch")
        base = json.loads((source / "manifest.json").read_text())
        verify_checkout(base)
    rows = []
    for label in ORDER:
        context = 200000 if label.startswith("A") else 1048576
        settings = config(context)
        limits = settings["providers"]["surplus"]["models"][MODEL]["limit"]
        require(limits == {"context": context, "output": 32000}, "Limits changed")
        rows.append(
            {
                "trial": label,
                "after": rows[-1]["trial"] if rows else None,
                "branch": BRANCH,
                "tree": TREE,
                "manifest_sha256": FINGERPRINT,
                "brief_sha256": BRIEF,
                "source_scope": str(SRC) + "/**",
                "runtime": "opencode2",
                "model": settings["model"],
                "effort": "high",
                "limit": limits,
                "deadline_s": LIMIT,
                "checkpoints_s": MARKS,
                "config_sha256": digest(json.dumps(settings, sort_keys=True).encode()),
                "status": "NOT_STARTED",
            }
        )
    require(len({row["config_sha256"] for row in rows}) == 2, "Config drift")
    (folder / "trials.json").write_text(json.dumps(rows, indent=2))
    print(folder, len(base), "files verified,", len(rows), "planned trials")


if __name__ == "__main__":
    plan()
