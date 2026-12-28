"""Select CI jobs from tracked paths without passing filenames through the shell."""
import os
import subprocess
from pathlib import PurePosixPath

ALL = {"backend", "frontend", "spec", "tools"}
APP = {"backend", "frontend"}


def jobs(path):
    name = PurePosixPath(path)
    if path.startswith("openspec/"):
        return {"spec"}
    if path in {"frontend/Dockerfile.split", "frontend/src/config/features.ts"}:
        return APP  # The split job compares both with the route matrix.
    if path.startswith("frontend/"):
        if path.startswith("frontend/src/api/") and ".test." not in name.name:
            return APP
        return {"frontend"}
    if path.startswith("backend/"):
        if "/src/main/" in path and ("/api/" in path or name.name.endswith(
                ("Controller.java", "Request.java", "Response.java", "Dto.java"))):
            return APP
        return {"backend"}
    if path.startswith(("scripts/agents/", "scripts/benchmark/", ".agents/", ".claude/")):
        return {"tools"}
    if path.startswith("docs/") and name.suffix.lower() in {".md", ".png", ".jpg", ".pdf"}:
        return set()
    if "/" not in path and path.endswith(".md"):
        return set()
    return ALL


def select(base, head, full):
    if full or not base or not head or not base.strip("0"):
        return ALL
    try:
        diff = subprocess.check_output(
            ["git", "diff", "--name-only", "--no-renames", "-z", base, head, "--"])
    except subprocess.CalledProcessError:
        return ALL
    selected = set()
    for path in diff.split(b"\0"):
        if path:
            selected.update(jobs(os.fsdecode(path)))
    return selected


if __name__ == "__main__":
    selected = select(os.environ["BASE"], os.environ["HEAD_SHA"], os.environ["FULL"] == "true")
    for job in sorted(ALL):
        print(f"{job}={str(job in selected).lower()}")
