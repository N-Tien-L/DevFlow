"""Usage: predict.py "message" ...   Without arguments it reads one message per line."""
import sys

import joblib

from common import ROOT

model = joblib.load(ROOT / "model/intent_svm.joblib")
for text in sys.argv[1:] or map(str.strip, sys.stdin):
    if text:
        scores = sorted(zip(model.decision_function([text])[0], model.classes_), reverse=True)
        print(f"{scores[0][1]:15s} {text}    (margin {scores[0][0] - scores[1][0]:.2f}, next {scores[1][1]})", flush=True)
