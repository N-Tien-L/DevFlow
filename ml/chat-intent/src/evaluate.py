"""Trains on all of train.csv and scores the held-out sets. Reported as is; nothing is tuned on it."""
import csv
import json
import time
import warnings

import numpy as np
from joblib import Parallel, delayed
from scipy.stats import binomtest
from sklearn.metrics import confusion_matrix, f1_score

from common import LABELS, ROOT
from eval_sets import SETS
from evaluate_util import route
from models import MODELS, NEURAL

rows = list(csv.DictReader((ROOT / "data/train.csv").open()))
x, y = [r["text"] for r in rows], [r["label"] for r in rows]


def run(name, seed):
    warnings.filterwarnings("ignore")
    model = MODELS[name](seed).fit(x, y)
    return name, seed, {s: list(model.predict([t for t, _ in r])) for s, r in SETS.items()}, model


def latency(model):
    """Median of single-message calls, measured after training so nothing else is running."""
    probe = [t for t, _ in SETS["challenge"]]
    model.predict(probe[:5])
    ms = []
    for t in probe:
        s = time.perf_counter()
        model.predict([t])
        ms.append((time.perf_counter() - s) * 1000)
    return float(np.median(ms))


jobs = [(n, s) for n in MODELS for s in (range(3) if n in NEURAL else [0])]
results = Parallel(8)(delayed(run)(*j) for j in jobs)
gold = {s: np.array([l for _, l in r], dtype=object) for s, r in SETS.items()}
regex = {v: {s: np.array((ROOT / f"results/{s}.regex_{v}.out").read_text().split(), dtype=object) for s in SETS}
         for v in ("before", "now")
         if all((ROOT / f"results/{s}.regex_{v}.out").exists() for s in SETS)}
rng, report = np.random.default_rng(0), {}


def ci(ok):
    b = ok[rng.integers(0, len(ok), (5000, len(ok)))].mean(1)
    return [float(q) for q in np.quantile(b, [.025, .975])]


def add(name, preds, ms=None):
    r = report[name] = {"ms": ms}
    for s, g in gold.items():
        runs = [np.array(p[s], dtype=object) for p in preds]
        ok = np.mean([route(p) == route(g) for p in runs], axis=0)
        r[s] = {"route_acc": float(ok.mean()), "route_ci": ci(ok), "n": len(g),
                "acc4": float(np.mean([(p == g).mean() for p in runs])),
                "f1_4": float(np.mean([f1_score(g, p, average="macro", labels=sorted(set(g)), zero_division=0) for p in runs])),
                "f1_3": float(np.mean([f1_score(route(g), route(p), average="macro", zero_division=0) for p in runs]))}
    p, q, g = np.array(preds[0]["challenge"], dtype=object), regex["now"]["challenge"], gold["challenge"]
    a, b = route(p) == route(g), route(q) == route(g)
    n01, n10 = int((a & ~b).sum()), int((~a & b).sum())
    r["mcnemar"] = {"model_only": n01, "regex_only": n10, "p": float(binomtest(n01, max(n01 + n10, 1), .5).pvalue)}
    r["confusion"] = confusion_matrix(g, p, labels=LABELS).tolist()
    r["errors"] = [(t, l, str(k)) for (t, l), k in zip(SETS["challenge"], p) if l != k]


for v in regex:
    add(f"regex_{v}", [regex[v]])
for name in MODELS:
    mine = [r for r in results if r[0] == name]
    add(name, [r[2] for r in mine], latency(mine[0][3]))
(ROOT / "results/heldout.json").write_text(json.dumps(report, indent=1, ensure_ascii=False))
print(f"{'':14s} challenge: 3-route acc [95% CI]  3-route F1  4-class acc / F1 | hard36  repo | ms  p vs regex")
for n, r in report.items():
    c = r["challenge"]
    print(f"{n:14s} {c['route_acc']:.3f} [{c['route_ci'][0]:.2f}-{c['route_ci'][1]:.2f}]  {c['f1_3']:.3f}   {c['acc4']:.3f} / {c['f1_4']:.3f} | "
          f"{r['hard36']['route_acc']:.3f}  {r['repo_tests']['route_acc']:.3f} | {r['ms'] or 0:.2f}  {r['mcnemar']['p']:.1e}")
