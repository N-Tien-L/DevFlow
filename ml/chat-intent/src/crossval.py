"""Model selection: 5-fold cross-validation grouped by template family. Never reads a held-out set."""
import csv
import json
import sys
import time
import warnings

import numpy as np
from joblib import Parallel, delayed
from sklearn.metrics import confusion_matrix, f1_score
from sklearn.model_selection import StratifiedGroupKFold

from common import LABELS, ROOT
from models import MODELS

rows = list(csv.DictReader((ROOT / "data/train.csv").open()))
x, y, g = (np.array([r[k] for r in rows], dtype=object) for k in ("text", "label", "family"))
folds = list(StratifiedGroupKFold(5, shuffle=True, random_state=0).split(x, y, g))


def run(name, k):
    warnings.filterwarnings("ignore")
    tr, te = folds[k]
    return name, k, MODELS[name]().fit(list(x[tr]), list(y[tr])).predict(list(x[te]))


names = sys.argv[1:] or list(MODELS)
start, preds = time.time(), {n: np.empty(len(x), dtype=object) for n in names}
for name, k, pred in Parallel(8)(delayed(run)(n, k) for n in names for k in range(5)):
    preds[name][folds[k][1]] = pred
out = {}
for name, p in preds.items():
    f1 = [f1_score(y[te], p[te], average="macro") for _, te in folds]
    out[name] = {"acc": float((p == y).mean()), "f1": float(np.mean(f1)), "f1_sd": float(np.std(f1)),
                 "confusion": confusion_matrix(y, p, labels=LABELS).tolist()}
    print(f"{name:14s} acc {out[name]['acc']:.3f}  macroF1 {np.mean(f1):.3f} ± {np.std(f1):.3f}")
(ROOT / "results/crossval.json").write_text(json.dumps(out, indent=1))
best = max(out, key=lambda n: out[n]["f1"])
print(best, LABELS, *out[best]["confusion"], sep="\n")
fam = {f: (preds[best][g == f] == y[g == f]).mean() for f in set(g)}
for f, a in sorted(fam.items(), key=lambda t: t[1])[:12]:
    i = np.where((g == f) & (preds[best] != y))[0][:3]
    print(f"{a:.2f} {f:18s}", " | ".join(f"{x[j]} -> {preds[best][j][:5]}" for j in i))
print(f"{time.time() - start:.0f}s")
