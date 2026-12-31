"""Regex first, model only when no regex rule matched."""
import csv
import json
import warnings

import numpy as np
from scipy.stats import binomtest

from common import LABELS, ROOT
from eval_sets import SETS
from evaluate_util import route
from models import MODELS

warnings.filterwarnings("ignore")
rows = list(csv.DictReader((ROOT / "data/train.csv").open()))
model = MODELS["svm_word_char"]().fit([r["text"] for r in rows], [r["label"] for r in rows])
rng, out = np.random.default_rng(0), {}
for name, data in SETS.items():
    x, y = [t for t, _ in data], np.array([l for _, l in data], dtype=object)
    p = model.predict(x)
    e = np.array((ROOT / f"results/{name}.regex_explicit.out").read_text().split(), dtype=object)
    regex, hybrid = np.where(e == "DEFAULT", "PROJECT_QA", e), np.where(e == "DEFAULT", p, e)
    out[name] = {"n": len(x), "asked_model": float((e == "DEFAULT").mean())}
    print(f"\n{name}: model asked for {(e == 'DEFAULT').mean():.0%}")
    for k, v in (("regex", regex), ("model", p), ("hybrid", hybrid)):
        ok = route(v) == route(y)
        b = ok[rng.integers(0, len(ok), (5000, len(ok)))].mean(1)
        out[name][k] = {"acc": float(ok.mean()), "ci": [float(q) for q in np.quantile(b, [.025, .975])],
                        "recall": {l: float((v[y == l] == l).mean()) for l in LABELS if (y == l).any()}}
        print(f"  {k:7s} {ok.mean():.3f} [{out[name][k]['ci'][0]:.2f}-{out[name][k]['ci'][1]:.2f}]", {k2[:6]: round(v2, 2) for k2, v2 in out[name][k]["recall"].items()})
    a, b = route(hybrid) == route(y), route(regex) == route(y)
    n1, n2 = int((a & ~b).sum()), int((~a & b).sum())
    out[name]["mcnemar"] = {"hybrid_only": n1, "regex_only": n2, "p": float(binomtest(n1, max(n1 + n2, 1), .5).pvalue)}
    print("  McNemar", out[name]["mcnemar"])
    out[name]["errors"] = [[t, l, h, r] for t, l, h, r in zip(x, y, hybrid, e) if route(np.array([h], dtype=object))[0] != route(np.array([l], dtype=object))[0]]
    for err in out[name]["errors"]:
        print("   ", err)
(ROOT / "results/hybrid.json").write_text(json.dumps(out, indent=1, ensure_ascii=False))
