"""Select CI jobs from tracked paths without passing filenames through the shell."""
import json
import os
import subprocess
from pathlib import PurePosixPath

from tested import tested

ALL = {"backend", "frontend", "spec", "split", "tools"}
BACKEND = {"backend", "split"}  # Gradle shards, and the stages that build and run the split stack.
TEXT = {".csv", ".jpg", ".json", ".md", ".patch", ".pdf", ".png", ".txt"}
EXACT = {
    # Files that a check of another area reads. test_scope.py looks for missing entries.
    "frontend/nginx.conf": {"backend", "frontend"},
    "frontend/Dockerfile.split": {"frontend", "split"},
    "frontend/src/config/features.ts": {"frontend", "split"},
    "backend/app/src/test/resources/minio/Dockerfile": BACKEND,
    "scripts/split/provision.sh": BACKEND,
    "scripts/smoke/realtime-probe.mjs": {"split", "tools"},
    "scripts/smoke/postdeploy-check.sh": {"split", "tools"},
    "deploy/split/minio/Dockerfile": BACKEND,
    "docker-compose.yml": {"backend"},
    # Files that no check reads.
    ".editorconfig": set(),
    ".env.example": set(),
    ".env.testing.example": set(),
    ".gitignore": set(),
}


STAGES = ["static", "rehearse", "rehearse-pgvector", "gate-a"]


def jobs(path):
    name = PurePosixPath(path)
    if path in EXACT:
        return EXACT[path]
    if path.startswith("openspec/"):
        # The gateway tests and the split checks compare the routes with this table.
        if path.endswith("t-085-five-service-migration/design.md"):
            return BACKEND | {"spec"}
        return {"spec"}
    if path.startswith("frontend/"):
        return {"frontend"}
    if path.startswith("backend/"):
        # The split stack contains no tests and nothing of the monolith's code.
        if path.startswith("backend/app/src/main/java/") or path.split("/")[2:4] == ["src", "test"]:
            return {"backend"}
        return BACKEND
    if path.startswith("infra/prometheus/"):
        return {"backend"}
    if path.startswith("infra/grafana/"):
        return BACKEND
    if path.startswith(("scripts/split/", "deploy/split/", "infra/split/", "compose.split.")):
        return {"split", "tools"} if path.startswith("scripts/") else {"split"}
    if path.startswith(("scripts/agents/", "scripts/benchmark/", "scripts/qa/", "scripts/smoke/",
                        ".agents/", ".claude/")):
        return {"tools"}
    if path.startswith("docs/") and name.suffix.lower() in TEXT:
        return set()
    if "/" not in path and path.endswith(".md"):
        return set()
    return ALL


def changed(base, head):
    """The changed paths, or None when the history is missing."""
    if not base or not head or not base.strip("0"):
        return None
    try:
        diff = subprocess.check_output(
            ["git", "diff", "--name-only", "--no-renames", "-z", base, head, "--"])
    except subprocess.CalledProcessError:
        return None
    return [os.fsdecode(path) for path in diff.split(b"\0") if path]


def select(paths):
    return ALL if paths is None else set().union(*map(jobs, paths))


def after_merge(selected, paths):
    """Jobs that write a cache for later pull requests. The pull request ran all the others on these files."""
    keep = {"backend", "split"}  # Split runs its static stage only.
    if "frontend/package-lock.json" in paths:
        keep.add("frontend")
    return selected & keep


if __name__ == "__main__":
    base, head = os.environ["BASE"], os.environ["HEAD_SHA"]
    paths = None if os.environ["FULL"] == "true" else changed(base, head)
    selected, stages = select(paths), STAGES
    reused = os.environ.get("MERGED") == "true" and paths is not None \
        and tested(os.environ["GITHUB_REPOSITORY"], base, head)
    if reused:
        selected, stages = after_merge(selected, paths), ["static"]
    print(f"tested={str(reused).lower()}")
    print(f"stages={json.dumps(stages)}")
    for job in sorted(ALL):
        print(f"{job}={str(job in selected).lower()}")
