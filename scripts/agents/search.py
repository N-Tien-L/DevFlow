"""Rank tracked DevFlow sources locally. Run from the repository root."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import sqlite3
import subprocess

import numpy as np
from fastembed import TextEmbedding

MODEL = "BAAI/bge-small-en-v1.5"
CASES = [
    ("scheduled scan for deadline risk", "DeadlineRiskScanJob.java"),
    ("export board menu UI", "BoardExportMenu.tsx"),
    ("parse API problem detail errors", "problemDetail.ts"),
]


def sources():
    listing = subprocess.check_output(["git", "ls-files", "-z", "--",
                                       "backend/*/src/main/*.java", "frontend/src/*.ts",
                                       "frontend/src/*.tsx"])
    root = Path.cwd()
    for name in listing.decode().split("\0"):
        path = Path(name)
        if not path.is_file() or path.resolve() != root / path or ".test." in name:
            continue
        code = path.read_text()
        declarations = re.findall(r"^\s*(?:export |public |private |protected |static |async |default |final |abstract )+([^{};\n]{1,110})", code, re.M)
        label = re.sub(r"([a-z])([A-Z])", r"\1 \2", path.stem)
        summary = label + " " + name + " " + " ".join(declarations)[:650]
        yield name, summary


def index(model):
    files = dict(sources())
    if not files:
        raise SystemExit("Run from the DevFlow repository root.")
    cache = Path.home() / ".cache/devflow-search"
    cache.mkdir(mode=0o700, parents=True, exist_ok=True)
    database = hashlib.sha256(f"{Path.cwd()}:{MODEL}".encode()).hexdigest()
    with sqlite3.connect(cache / database, timeout=60) as db:
        db.execute("CREATE TABLE IF NOT EXISTS vectors (digest TEXT PRIMARY KEY, data BLOB)")
        keys = [hashlib.sha256(s.encode()).hexdigest() for s in files.values()]
        vectors = dict(db.execute("SELECT digest,data FROM vectors"))
        missing = {k: s for k, s in zip(keys, files.values()) if k not in vectors}
        if missing:
            for k, v in zip(missing, model.embed(list(missing.values()), batch_size=16), strict=True):
                vectors[k] = v.astype(np.float32).tobytes()
            db.executemany("INSERT OR IGNORE INTO vectors VALUES (?,?)", [(k, vectors[k]) for k in missing])
        return list(files), np.stack([np.frombuffer(vectors[k], dtype=np.float32) for k in keys])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("query", nargs="?")
    parser.add_argument("--benchmark", action="store_true")
    args = parser.parse_args()
    if not args.benchmark and not args.query:
        parser.error("Supply a query or --benchmark")
    os.umask(0o077)
    model = TextEmbedding(MODEL, threads=3)
    names, matrix = index(model)
    cases = CASES if args.benchmark else [(args.query, None)]
    hits = 0
    for query, expected in cases:
        scores = matrix @ next(model.query_embed(query))
        ranked = [names[i] for i in np.argsort(-scores)[:5]]
        if expected:
            found = expected in [Path(n).name for n in ranked]
            hits += int(found)
            print("PASS" if found else "MISS", query, "->", ranked[0])
        else:
            print(*ranked, sep="\n")
    if args.benchmark:
        print(f"Recall@5 {hits}/{len(cases)} across {len(names)} files")
        raise SystemExit(int(hits != len(cases)))


if __name__ == "__main__":
    main()
