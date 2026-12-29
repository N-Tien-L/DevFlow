"""Run a fresh, sandboxed Gradle check. A green build alone never awards PASS."""

import json
import os
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path

from prepare import FINGERPRINT, ROOT, SRC, WORK, config, digest, manifest, require
from runner import sandbox


def verify(run):
    base = json.loads((run / "manifest.json").read_text())
    require(
        digest(json.dumps(base, sort_keys=True).encode()) == FINGERPRINT,
        "Untrusted baseline",
    )
    current = manifest(run / "source")
    changes = sorted(
        k for k in set(base) | set(current) if base.get(k) != current.get(k)
    )
    require(all(k.startswith(str(SRC) + "/") for k in changes), "POLICY_BLOCKED")
    dest = Path(tempfile.mkdtemp(dir=ROOT, prefix="verify-"))
    subprocess.run(
        ["cp", "-a", "--reflink=auto", run / "source", dest / "source"], check=True
    )
    cmd = sandbox(dest, config())
    backend = dest / "source/backend"
    cache = dest / "home/.gradle"
    cache.mkdir()
    seed = ROOT / "seed"
    for name in ("wrapper", "caches"):
        if not (seed / name).exists():
            seed.mkdir(exist_ok=True)
            subprocess.run(
                ["cp", "-a", "--reflink=auto", Path.home() / ".gradle" / name, seed],
                check=True,
            )
        subprocess.run(
            ["cp", "-a", "--reflink=auto", ROOT / "seed" / name, cache], check=True
        )
    for folder in [
        backend / ".gradle",
        backend / "build",
        *(p / "build" for p in backend.iterdir() if p.is_dir()),
    ]:
        folder.mkdir(exist_ok=True)
        cmd.extend(["--bind", folder, WORK / folder.relative_to(dest / "source")])
    cmd.extend(
        [
            "--ro-bind",
            dest / "source" / SRC,
            WORK / SRC,
            "--chdir",
            WORK / "backend",
            "./gradlew",
            "--offline",
            "--no-daemon",
            "--no-build-cache",
            ":verifyModuleBoundaries",
            ":auth-impl:test",
        ]
    )
    print(dest, flush=True)
    start = time.monotonic()
    result = subprocess.run(
        cmd, check=False, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=600
    )
    counts = dict.fromkeys(["tests", "failures", "errors", "skipped"], 0)
    for file in (backend / "auth-impl/build/test-results/test").glob("TEST-*.xml"):
        suite = ET.parse(file).getroot()
        for k in counts:
            counts[k] += int(suite.attrib[k])
    report = {
        "seconds": time.monotonic() - start,
        "exit": result.returncode,
        "counts": counts,
        "changed": len(changes),
        "implementation": any(k.startswith(str(SRC) + "/main/") for k in changes),
        "tests_changed": any(k.startswith(str(SRC) + "/test/") for k in changes),
        "review_required": True,
    }
    print(report)
    (dest / "gate.json").write_text(json.dumps(report))
    if result.returncode and not changes:
        print(result.stdout.decode(errors="replace")[-1200:])
    require(result.returncode == 0 and counts["tests"] > 0, "Gate failed")


if __name__ == "__main__":
    import sys

    os.umask(0o077)
    verify(Path(sys.argv[1]).resolve())
