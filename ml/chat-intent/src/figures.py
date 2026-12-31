import json

import matplotlib.pyplot as plt
import numpy as np
from matplotlib.colors import LinearSegmentedColormap

from common import LABELS, ROOT

INK, MUTED, GRID, BASE = "#191919", "#666666", "#e7e7e7", "#c2c2c2"
plt.rcParams.update({"font.family": "DejaVu Sans", "font.size": 10, "text.color": INK, "xtick.color": MUTED, "ytick.color": MUTED})
hybrid = json.loads((ROOT / "results/hybrid.json").read_text())
held = json.loads((ROOT / "results/heldout.json").read_text())

titles = {"challenge": "Tập khoá trước", "hard36": "Câu khó của audit", "repo_tests": "Test có sẵn của repo", "human": "Người thật viết"}
series = [("regex", "Regex hiện tại", "#257de0"), ("model", "Model (SVM)", "#f47230"), ("hybrid", "Kết hợp", "#00b894")]
fig, ax = plt.subplots(figsize=(8.4, 4.1), dpi=180)
for i, (key, label, color) in enumerate(series):
    for j, s in enumerate(hybrid):
        r = hybrid[s][key]
        pos = j + (i - 1) * .27
        ax.bar(pos, r["acc"] * 100, .25, color=color, label=label if j == 0 else None, zorder=2)
        ax.errorbar(pos, r["acc"] * 100, [[(r["acc"] - r["ci"][0]) * 100], [(r["ci"][1] - r["acc"]) * 100]], color=INK, lw=1, capsize=2, zorder=3)
        ax.text(pos, r["ci"][1] * 100 + 1.5, f"{r['acc'] * 100:.1f}".replace(".", ","), ha="center", fontsize=9)
ax.set_xticks(range(len(hybrid)), [f"{titles[s]}\n(n = {hybrid[s]['n']})" for s in hybrid])
ax.set_ylim(0, 112)
ax.set_yticks(range(0, 101, 20))
ax.set_ylabel("Định tuyến đúng (%)", color=MUTED)
ax.grid(axis="y", color=GRID, lw=.8, zorder=0)
ax.spines[["top", "right", "left"]].set_visible(False)
ax.spines["bottom"].set_color(BASE)
ax.tick_params(length=0)
ax.legend(frameon=False, ncol=3, loc="lower center", bbox_to_anchor=(.5, 1.0))
fig.tight_layout()
fig.savefig(ROOT / "results/routing_accuracy.png")

cm = np.array(held["svm_word_char"]["confusion"])
fig, ax = plt.subplots(figsize=(5.6, 4.2), dpi=180)
ax.imshow(cm, cmap=LinearSegmentedColormap.from_list("blue", ["#ffffff", "#cce3fd", "#338ced", "#0e3d7e"]))
for i in range(4):
    for j in range(4):
        ax.text(j, i, cm[i, j], ha="center", va="center", color="#ffffff" if cm[i, j] > cm.max() / 2 else INK)
ax.set_xticks(range(4), [l.replace("_", "\n") for l in LABELS], fontsize=8)
ax.set_yticks(range(4), [l.replace("_", "\n") for l in LABELS], fontsize=8)
ax.set_xlabel("Model đoán", color=MUTED)
ax.set_ylabel("Nhãn đúng", color=MUTED)
ax.tick_params(length=0)
ax.spines[:].set_visible(False)
fig.tight_layout()
fig.savefig(ROOT / "results/confusion.png")
