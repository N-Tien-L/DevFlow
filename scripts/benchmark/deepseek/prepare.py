"""Recover the original input without touching any live checkout."""

import hashlib
import json
import sqlite3
import subprocess
from pathlib import Path

HOME = Path.home()
ROOT = HOME / "deepseek-opencode2-benchmark"
DB = HOME / ".local/share/opencode/opencode.db"
SID = "ses_d7d6db190ffeeI2Xcp3bJZZIy5"
TREE = "31068a6de4379782bef20acbda00b8d435a45f84"
BRIEF = "0f94b38d465675091cb47da4513934a01796f761d34084f3d8c9839278d3c025"
SRC = Path("backend/auth-impl/src")
WORK = HOME / "orca/workspaces/DevFlow/t-064"
JDK = HOME / ".agents/skills/devflow-local/runs/jdk21"
CONFIG = HOME / ".config/opencode"
FINGERPRINT = "db420390ad414292755beac0cb8a253d955c5544d1b49285f4e10aa6c977af06"


def original_model():
    db = sqlite3.connect(DB.as_uri() + "?mode=ro", uri=True)
    (model,) = db.execute(
        "select json_extract(data,'$.model.id') from session_message "
        "where session_id=? and type='assistant' order by seq limit 1",
        (SID,),
    ).fetchone()
    db.close()
    return model


MODEL = original_model()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def require(ok, label):
    if not ok:
        raise RuntimeError(label)


def manifest(root):
    result = {}
    for p in sorted(root.rglob("*")):
        require(not p.is_symlink(), "Unexpected symlink")
        if p.is_file():
            result[str(p.relative_to(root))] = [
                digest(p.read_bytes()),
                bool(p.stat().st_mode & 0o100),
            ]
    return result


def prepare(run):
    run.mkdir(mode=0o700)
    db = sqlite3.connect(DB.as_uri() + "?mode=ro", uri=True)
    brief, tree = [
        db.execute(
            "select json_extract(data,?) from session_message where session_id=? and type=? order by seq limit 1",
            (field, SID, kind),
        ).fetchone()[0]
        for field, kind in [("$.text", "user"), ("$.snapshot.start", "assistant")]
    ]
    db.close()
    require(
        tree == TREE and digest(brief.encode()) == BRIEF, "Historical input mismatch"
    )
    (run / "brief").write_bytes(brief.encode())
    source = run / "source"
    source.mkdir()
    for repo in (DB.parent / "snapshot").glob("*/*"):
        git = ["git", "--git-dir=" + str(repo)]
        if (
            subprocess.run(
                git + ["cat-file", "-e", TREE], check=False, stderr=subprocess.DEVNULL
            ).returncode
            == 0
        ):
            break
    else:
        raise RuntimeError("Missing snapshot")
    require(
        subprocess.check_output(git + ["rev-parse", TREE + ":" + str(SRC)]).strip()
        == b"a00a6d972d4205442b1c49fb467ba0a028149042",
        "Auth already changed",
    )
    archive = subprocess.check_output(git + ["archive", TREE])
    subprocess.run(["tar", "-xC", source], input=archive, check=True)
    paths = manifest(source)
    for suffix in (
        "/WorkspaceErasureRequestedEvent.java",
        "/WorkspaceWriteAccessRequestedEvent.java",
        "/WorkspaceSettingsResponse.java",
        "/WorkspaceAuditSlice.java",
        "/V43__workspace_settings_and_audit_log.sql",
        "/t-064-workspace-settings-and-audit-log-ui/tasks.md",
    ):
        require(any(p.endswith(suffix) for p in paths), suffix)
    fingerprint = digest(json.dumps(paths, sort_keys=True).encode())
    (run / "manifest.json").write_text(json.dumps(paths))
    return fingerprint


def config(context=None):
    raw = (CONFIG / "opencode.jsonc").read_text()

    def field(name):
        return json.JSONDecoder().raw_decode(
            raw.split('"' + name + '":', 1)[1].lstrip()
        )[0]

    entry = field(MODEL)
    require(
        entry["limit"] == {"context": 1048576, "output": 393216},
        "Global limits changed",
    )
    if context:
        entry["limit"] = {"context": context, "output": 32000}
    package = "@opencode/ai/providers/openai-compatible"
    url = "https://api.surplusintelligence.ai/v1"
    require(
        field("package") == package and field("baseURL") == url, "Provider mismatch"
    )
    provider = {
        "name": "Surplus",
        "package": package,
        "settings": {"baseURL": url, "apiKey": "offline-placeholder"},
        "models": {MODEL: entry},
    }
    return {
        "model": "surplus/" + MODEL,
        "providers": {"surplus": provider},
        "permission": field("permission"),
        "mcp": {"context-mode": field("mcp")["context-mode"]},
        "plugin": field("plugin"),
    }
