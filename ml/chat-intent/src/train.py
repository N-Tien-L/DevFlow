"""Trains the selected model on all of train.csv and saves it to model/intent_svm.joblib."""
import csv
import time

import joblib

from common import ROOT
from models import MODELS

rows = list(csv.DictReader((ROOT / "data/train.csv").open()))
start = time.perf_counter()
model = MODELS["svm_word_char"]().fit([r["text"] for r in rows], [r["label"] for r in rows])
seconds = time.perf_counter() - start
path = ROOT / "model/intent_svm.joblib"
path.parent.mkdir(exist_ok=True)
joblib.dump(model, path)
print(f"{len(rows)} messages, {model[-1].coef_.size + model[-1].intercept_.size} learned weights, "
      f"{seconds:.2f}s, {path.stat().st_size / 1e6:.2f} MB -> {path.relative_to(ROOT)}")
