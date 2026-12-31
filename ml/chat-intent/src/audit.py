"""Is the held-out score inflated? Compares accuracy with how close each message is to the training data."""
import csv
import json
import re
import warnings

import numpy as np

from common import ROOT, fold
from eval_sets import SETS
from evaluate_util import route
from models import MODELS

warnings.filterwarnings("ignore")
rows = list(csv.DictReader((ROOT / "data/train.csv").open()))
model = MODELS["svm_word_char"]().fit([r["text"] for r in rows], [r["label"] for r in rows])


def grams(t):
    t = f" {re.sub(r'[^a-z0-9 ]', '', fold(t)).strip()} "
    return {t[i:i + 3] for i in range(len(t) - 2)}


train = [grams(r["text"]) for r in rows]
out = {}
for name, data in SETS.items():
    x, y = [t for t, _ in data], np.array([l for _, l in data], dtype=object)
    p = model.predict(x)
    regex = np.array((ROOT / f"results/{name}.regex_now.out").read_text().split(), dtype=object)
    sim = np.array([max(len(g & h) / len(g | h) for h in train) for g in map(grams, x)])
    # Trust the regex when it names a specific route, because it only does so on an explicit phrase.
    hybrid = np.where(regex != "PROJECT_QA", regex, p)
    ok = {"regex": route(regex) == route(y), "model": route(p) == route(y), "hybrid": route(hybrid) == route(y)}
    out[name] = {k: float(v.mean()) for k, v in ok.items()}
    print(f"\n{name}: n={len(x)} median similarity {np.median(sim):.2f}  " + "  ".join(f"{k} {v.mean():.3f}" for k, v in ok.items()))
    for lo, hi in ((0, .35), (.35, .5), (.5, 1.01)):
        m = (sim >= lo) & (sim < hi)
        if m.any():
            print(f"  similarity {lo:.2f}-{hi:.2f}: n={m.sum():3d}  regex {ok['regex'][m].mean():.3f}  model {ok['model'][m].mean():.3f}  hybrid {ok['hybrid'][m].mean():.3f}")
    if name == "repo_tests":
        for l in sorted(set(y)):
            print("  ", l, "model", round(ok["model"][y == l].mean(), 3), "hybrid", round(ok["hybrid"][y == l].mean(), 3))
        for t, l, k, h in zip(x, y, p, hybrid):
            if route(np.array([k], dtype=object))[0] != l:
                print("   miss:", t, "|", l, "->", k, "| hybrid", h)
(ROOT / "results/audit.json").write_text(json.dumps(out, indent=1))
