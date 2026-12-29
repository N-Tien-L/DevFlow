"""Offline only. Never starts an assistant or sends a prompt."""

import fcntl
import json
import os
import shutil
import signal
import sqlite3
import subprocess
import tempfile
import time
from pathlib import Path

from prepare import (
    CONFIG,
    FINGERPRINT,
    HOME,
    JDK,
    MODEL,
    ROOT,
    SRC,
    WORK,
    config,
    digest,
    manifest,
    prepare,
    require,
)

LIMIT = 900
MARKS = (180, 420, 720)
HERE = Path(__file__).resolve().parent


def sandbox(run, cfg):
    home = run / "home"
    plugins = home / ".config/opencode/plugins"
    plugins.mkdir(parents=True)
    shutil.copy(CONFIG / "plugins/rtk.ts", plugins)
    shutil.copy(CONFIG / "AGENTS.md", plugins.parent)
    (plugins.parent / "opencode.json").write_text(json.dumps(cfg))
    node, server = map(Path, cfg["mcp"]["context-mode"]["command"][:2])
    require(
        server.parent == Path(cfg["plugin"][0]) and server.exists(),
        "Context Mode missing",
    )
    cmd = [
        "bwrap",
        "--die-with-parent",
        "--unshare-all",
        "--new-session",
        "--clearenv",
        "--ro-bind",
        "/usr",
        "/usr",
        "--symlink",
        "usr/bin",
        "/bin",
        "--symlink",
        "usr/lib",
        "/lib",
        "--symlink",
        "usr/lib64",
        "/lib64",
        "--dev",
        "/dev",
        "--proc",
        "/proc",
        "--tmpfs",
        "/tmp",
        "--bind",
        home,
        HOME,
        "--ro-bind",
        run / "source",
        WORK,
        "--bind",
        run / "source" / SRC,
        WORK / SRC,
        "--chdir",
        WORK,
    ]
    for path in [
        node,
        server.parent,
        JDK,
        HOME / ".local/bin/rtk",
        HOME / ".opencode/bin/opencode",
        HOME / ".opencode/bin/opencode2",
        "/etc/passwd",
        "/etc/group",
        "/etc/hosts",
        "/etc/ld.so.cache",
        "/etc/ssl/certs",
    ]:
        cmd.extend(["--ro-bind", path, path])
    for key, value in {
        "HOME": HOME,
        "JAVA_HOME": JDK,
        "XDG_CONFIG_HOME": HOME / ".config",
        "XDG_DATA_HOME": HOME / ".local/share",
        "XDG_STATE_HOME": HOME / ".local/state",
        "XDG_CACHE_HOME": HOME / ".cache",
        "OPENCODE_DISABLE_MODELS_FETCH": "1",
        "PATH": f"{HOME}/.opencode/bin:{HOME}/.local/bin:{node.parent}:/usr/bin",
    }.items():
        cmd.extend(["--setenv", key, value])
    return cmd


def supervise(cmd, run, scale=1):
    start = time.monotonic()
    events = []
    with subprocess.Popen(
        cmd,
        start_new_session=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    ) as proc:
        try:
            for mark in (*MARKS, LIMIT):
                try:
                    proc.wait(timeout=max(0, start + mark * scale - time.monotonic()))
                    break
                except subprocess.TimeoutExpired:
                    if mark == LIMIT:
                        proc.kill()
                    else:
                        events.append(
                            [
                                mark,
                                time.monotonic() - start,
                                manifest(run / "source" / SRC),
                            ]
                        )
        finally:
            if proc.poll() is None:
                proc.kill()
            proc.wait()
            (run / "observations.json").write_text(json.dumps(events))
    return proc.returncode, time.monotonic() - start, events


def dry():
    watched = [CONFIG / "opencode.jsonc", CONFIG / "sync-surplus-models.py"]
    before = [digest(f.read_bytes()) for f in watched]
    root = Path(tempfile.mkdtemp(dir=ROOT, prefix="dry-"))
    print(root, flush=True)
    configs = []
    for label, context in [("global", None), ("A", 200000), ("B", 1048576)]:
        run = root / label
        fingerprint = prepare(run)
        require(fingerprint == FINGERPRINT, "Fixture drift")
        cfg = config(context)
        cmd = sandbox(run, cfg)
        result = subprocess.run(
            cmd + ["python3", "-c", (HERE / "probe.py").read_text()],
            check=False,
            timeout=35,
            capture_output=True,
            text=True,
        )
        if result.returncode:
            raise RuntimeError(result.stderr[-500:])
        info = json.loads(result.stdout)
        print(label, info, flush=True)
        require(
            info["version"] == "opencode v2.5.1"
            and info["model"] == MODEL
            and info["limit"] == cfg["providers"]["surplus"]["models"][MODEL]["limit"]
            and set(info["variants"]) == {"low", "high", "max"},
            "Runtime mismatch",
        )
        (run / "resolved.json").write_text(json.dumps(info))
        if context:
            del cfg["providers"]["surplus"]["models"][MODEL]["limit"]["context"]
            configs.append(cfg)
        db = run / "home/.local/share/opencode/opencode.db"
        connection = sqlite3.connect(db.as_uri() + "?mode=ro", uri=True)
        require(
            connection.execute("SELECT count(*) FROM session_message").fetchone()
            == (0,),
            "Unexpected messages",
        )
        connection.close()
        log = db.parent / "log/opencode.log"
        require(
            db.is_file()
            and all(
                any(
                    "loading plugin" in line and name in line
                    for line in log.read_text().splitlines()
                )
                for name in ("rtk.ts", "context-mode")
            ),
            "Plugins",
        )
        subprocess.run(
            cmd + ["python3", "-c", (HERE / "check_mcp.py").read_text()],
            timeout=20,
            check=True,
            capture_output=True,
        )
        require(
            any((run / "home/.context-mode").rglob("context.db")), "No isolated index"
        )
        test = """
set -eu
test ! -e "$HOME/deepseek-opencode2-benchmark"
test ! -e "$HOME/.local/share/opencode/auth.json"
test ! -e scripts/benchmark/deepseek/runner.py
if touch backend/auth-impl/forbidden; then exit 8; fi
echo simulated > backend/auth-impl/src/probe
(sleep 10; echo leaked > backend/auth-impl/src/leak) &
wait
"""
        # Hold an inherited file descriptor in descendants to detect escaped processes.
        test = test.replace(
            "set -eu", "set -eu\nexec 9>backend/auth-impl/src/tree.lock\nflock -x 9"
        )
        code, elapsed, events = supervise(cmd + ["sh", "-c", test], run, 0.002)
        require(
            code == -signal.SIGKILL
            and len(events) == 3
            and (run / "source" / SRC / "probe").exists(),
            "Timeout or confinement failure",
        )
        tree_lock = run / "source" / SRC / "tree.lock"
        with tree_lock.open("r") as handle:
            for _ in range(100):
                try:
                    fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    break
                except BlockingIOError:
                    time.sleep(0.01)
            else:
                raise RuntimeError("Live descendant")
        tree_lock.unlink()
        (run / "source" / SRC / "probe").rename(run / "recovered-probe")
        (run / "dry.json").write_text(
            json.dumps(
                {
                    "elapsed": elapsed,
                    "code": code,
                    "scale": 0.002,
                    "marks": MARKS,
                    "limit": LIMIT,
                    "cleanup": True,
                }
            )
        )
        require(
            manifest(run / "source") == json.loads((run / "manifest.json").read_text()),
            "Source changed",
        )
        print("timeout", round(elapsed, 3))
    require(configs[0] == configs[1], "Confounded conditions")
    require(before == [digest(f.read_bytes()) for f in watched], "Global drift")
    print("A/B single difference, hashes and confinement OK")


if __name__ == "__main__":
    os.umask(0o077)
    ROOT.mkdir(mode=0o700, exist_ok=True)
    with (ROOT / "lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        dry()
