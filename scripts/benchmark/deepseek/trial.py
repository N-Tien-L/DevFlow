"""One guarded trial. Offline test uses a synthetic client and an in-memory upstream."""

import fcntl
import http.client
import io
import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

from collect import collect
from gateway import HOST, Gateway, check_budget, credential
from prepare import (
    BRIEF,
    FINGERPRINT,
    HOME,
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
from round_one import ORDER, verify_checkout
from runner import HERE, LIMIT, MARKS, sandbox

ROUND = ROOT / "round1"
GUARD = HOME / ".agents/skills/devflow-local/guard"


def setup(run, tmp, ctx):
    require(prepare(run) == FINGERPRINT, "Fixture drift")
    verify_checkout(json.loads((run / "manifest.json").read_text()))
    cfg = config(ctx)
    require(
        cfg["model"] == "surplus/" + MODEL
        and cfg["providers"]["surplus"]["models"][MODEL]["limit"]
        == {"context": ctx, "output": 32000},
        "Config drift",
    )
    cfg["providers"]["surplus"]["settings"]["baseURL"] = "http://127.0.0.1:4183/v1"
    # Home, DB, logs and index only exist on tmpfs for the duration of the process.
    (run / "home").symlink_to(tmp, target_is_directory=True)
    cmd = sandbox(run, cfg)
    cmd.extend(["--ro-bind", tmp / "socket", "/run/inference.sock"])
    backend = run / "source/backend"
    for folder in [
        backend / ".gradle",
        backend / "build",
        *(p / "build" for p in backend.iterdir() if p.is_dir()),
    ]:
        folder.mkdir(exist_ok=True)
        scratch = tmp / "scratch" / folder.relative_to(backend)
        scratch.mkdir(parents=True)
        cmd.extend(["--bind", scratch, WORK / folder.relative_to(run / "source")])
    cache = tmp / ".gradle"
    cache.mkdir()
    for name in ("wrapper", "caches"):
        subprocess.run(["cp", "-a", ROOT / "seed" / name, cache], check=True)
    return cmd + ["python3", "-c", (HERE / "bridge.py").read_text()]


def observe(run, cmd, server):
    start = time.monotonic()
    server.deadline = start + LIMIT
    snapshots = []
    before = manifest(run / "source" / SRC)
    last = before
    marks = iter(MARKS)
    mark = next(marks)
    status = "EXITED"
    with subprocess.Popen(
        cmd,
        start_new_session=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        stdin=subprocess.DEVNULL,
    ) as process:
        try:
            while process.poll() is None:
                elapsed = time.monotonic() - start
                if elapsed >= LIMIT or server.blocked.is_set():
                    status = "TIMEOUT" if elapsed >= LIMIT else "POLICY_BLOCKED"
                    break
                current = manifest(run / "source" / SRC)
                if elapsed >= mark or current != last:
                    changed = [
                        k
                        for k in current.keys() | last.keys()
                        if current.get(k) != last.get(k)
                    ]
                    snapshots.append(
                        {
                            "at": elapsed,
                            "checkpoint": mark if elapsed >= mark else None,
                            "changed": sorted(changed),
                        }
                    )
                    last = current
                    if elapsed >= mark:
                        mark = next(marks, float("inf"))
                time.sleep(min(0.35, max(0, server.deadline - time.monotonic())))
        finally:
            if process.poll() is None:
                process.kill()
            process.wait()
            server.deadline = 0
            result = {
                "state": status,
                "exit": process.returncode,
                "wall": time.monotonic() - start,
                "events": snapshots,
                "requests": server.requests,
                "blocked": server.blocked.is_set(),
                "gateway_failure": server.failure,
                "gateway_attempts": server.attempt,
                "gateway_stage_at_stop": server.stage,
            }
            (run / "execution.json").write_text(json.dumps(result))
    return result


def extract(run, tmp):
    path = tmp / ".local/share/opencode/opencode.db"
    require(path.is_file() and path.resolve().is_relative_to(tmp), "Missing session")
    with sqlite3.connect(path.as_uri() + "?mode=ro", uri=True) as db:
        rows = db.execute(
            "select session_id,json_extract(data,'$.text') from session_message where type='user'"
        ).fetchall()
        require(
            len(rows) == 1 and digest(rows[0][1].encode()) == BRIEF,
            "Unexpected session input",
        )
        data = collect(path, rows[0][0])
        (run / "telemetry.json").write_text(json.dumps(data))
        require(
            all(
                x["model"] == MODEL and x["variant"] == "high"
                for x in data["timeline"]
                if x["kind"] == "assistant"
            ),
            "Runtime mismatch",
        )


def preflight(gate, assignment):
    """Check authorization without spending it, then recheck at consumption."""
    gate.check_grant(assignment, HERE)
    key = credential()
    check_budget(key)
    gate.consume(assignment, HERE)
    return key


def live(assignment):
    # A3 never reached inference. Its replacement has a separate grant and
    # spent marker, but occupies the original measurement slot.
    label = "A3" if assignment == "A3R1" else assignment
    require(assignment != "A3", "The original A3 authorization is spent")
    # This additional gate is mandatory even when a shell hook is unavailable.
    require(label in ORDER and Path.cwd() == WORK, "Invalid trial workspace")
    import importlib.util

    spec = importlib.util.spec_from_file_location("dispatch", GUARD / "round_gate.py")
    gate = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(gate)
    key = preflight(gate, assignment)
    run = ROUND / label
    ctx = 200000 if label.startswith("A") else 1048576
    with tempfile.TemporaryDirectory(dir="/dev/shm") as memory:
        tmp = Path(memory)
        with Gateway(
            tmp / "socket",
            key,
            0,
            lambda: http.client.HTTPSConnection(HOST, timeout=300),
        ) as server:
            try:
                cmd = setup(run, tmp, ctx)
                # Resolve metadata separately so probes cannot warm the worker DB.
                with tempfile.TemporaryDirectory(dir=ROOT) as stage:
                    probe = Path(stage) / "control"
                    require(prepare(probe) == FINGERPRINT, "Probe fixture drift")
                    args = sandbox(probe, config(ctx))
                    probe_result = subprocess.run(
                        args + ["python3", "-c", (HERE / "probe.py").read_text()],
                        check=True,
                        timeout=35,
                        capture_output=True,
                    )
                    info = json.loads(probe_result.stdout)
                    require(
                        info["version"] == "opencode v2.5.1"
                        and info["model"] == MODEL
                        and info["limit"] == {"context": ctx, "output": 32000}
                        and "high" in info["variants"],
                        "Runtime drift",
                    )
                    (run / "resolved.json").write_text(json.dumps(info))
                msg = (run / "brief").read_text()
                require(digest(msg.encode()) == BRIEF, "Brief changed")
                cmd += [
                    "opencode2",
                    "run",
                    "--standalone",
                    "--model",
                    "surplus/" + MODEL + "#high",
                    "--title",
                    "Workspace Auth",
                    "--format",
                    "json",
                    msg,
                ]
                threading.Thread(target=server.serve_forever, daemon=True).start()
                result = observe(run, cmd, server)
                extract(run, tmp)
                require(
                    not result["blocked"] and len(result["requests"]) > 0,
                    "Blocked or no requests",
                )
            finally:
                (run / "home").unlink(missing_ok=True)


def offline():
    class Fake:
        def request(self, method, path, body, headers):
            require(json.loads(body)["tools"] == [], "Delegation exposed")

        def getresponse(self):
            stream = io.BytesIO(b"data: [DONE]\n\n")
            stream.status = 200
            return stream

        def close(self):
            pass

    with (
        tempfile.TemporaryDirectory(dir=ROOT) as folder,
        tempfile.TemporaryDirectory(dir="/dev/shm") as mem,
    ):
        tmp = Path(mem)
        run = Path(folder) / "dry"
        with Gateway(
            tmp / "socket", "placeholder", time.monotonic() + 90, Fake
        ) as server:
            cmd = setup(run, tmp, 200000)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            client = f"""import urllib.request,json
payload=dict(model={MODEL!r},reasoning_effort='high',stream=True,max_tokens=32000,tools=[{{'function':{{'name':'task'}}}}])
url='http://127.0.0.1:4183/v1/chat/completions'
assert urllib.request.urlopen(url,json.dumps(payload).encode(),timeout=4).read().strip()==b'data: [DONE]'
payload['model']='different'
try: urllib.request.urlopen(url,json.dumps(payload).encode(),timeout=4)
except OSError: pass
else: raise AssertionError()
"""
            subprocess.run(cmd + ["python3", "-c", client], check=True, timeout=15)
            require(
                server.blocked.is_set() and len(server.requests) == 1,
                "Wrong model allowed",
            )
            require(
                server.failure["attempt"] == 2
                and server.failure["stage"] == "request_model"
                and not server.failure["sent"]
                and server.failure["status"] is None,
                "Pre-send error incorrectly attributed to earlier HTTP 200",
            )
            server.shutdown()
            print("Sandbox gateway accepted synthetic high and blocked alternate model")


if __name__ == "__main__":
    os.umask(0o077)
    with (ROOT / "lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if sys.argv[1:] == ["--offline"]:
            offline()
        elif len(sys.argv) == 2:
            live(sys.argv[1])
