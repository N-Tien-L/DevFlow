"""Expands the templates, adds typing noise and drops anything close to a held-out message."""
import csv
import random
import re
from collections import Counter

from common import ROOT, fold, load_challenge, load_repo_tests
from templates import CLASSES, SLOTS

PER_LINE = 22  # samples per template line, so every line weighs the same
SHORT = {"không": "ko", "được": "dc", "với": "vs", "gì": "j", "bao nhiêu": "bn", "vậy": "v", "rồi": "r",
         "mình": "mk", "công việc": "cv", "người": "ng", "please": "pls", "you": "u", "tasks": "task"}


def fill(template, rng):
    return re.sub(r"\{(\w+)\}", lambda m: rng.choice(SLOTS[m.group(1)]), template)


def noise(text, rng):
    if rng.random() < .30:
        text = fold(text)
    elif rng.random() < .35:
        text = text.lower()
    elif rng.random() < .5:
        text = text[0].upper() + text[1:]
    if rng.random() < .15:
        for full, short in SHORT.items():
            if rng.random() < .5:
                text = re.sub(rf"\b{full}\b", short, text)
    if rng.random() < .08 and len(text) > 8:
        i = rng.randrange(1, len(text) - 2)
        text = rng.choice([text[:i] + text[i + 1:], text[:i] + text[i + 1] + text[i] + text[i + 2:]])
    return text + rng.choice(["", "", "", "", "?", ".", "!", " ạ", " nhé"] if rng.random() < .6 else [""])


def grams(text):
    text = f" {re.sub(r'[^a-z0-9 ]', '', fold(text)).strip()} "
    return {text[i:i + 3] for i in range(len(text) - 2)}


def main():
    rng = random.Random(20261231)
    repo, hard = load_repo_tests()
    held = [grams(t) for t, _ in load_challenge() + load_challenge("human_test") + repo + hard]
    rows, seen, dropped = [], set(), 0
    for label, block in CLASSES.items():
        for line_no, line in enumerate(filter(None, block.splitlines())):
            templates, made = line.split("|"), 0
            for attempt in range(PER_LINE * 6):
                if made == PER_LINE:
                    break
                base = fill(templates[attempt % len(templates)], rng)
                # A greeting before a real request must not hide the request.
                if label != "GREETING" and rng.random() < .06:
                    base = rng.choice(["Xin chào, ", "Hello, ", "Chào bạn, ", "Hi! ", "bot ơi "]) + base
                text = noise(base, rng)
                g = grams(text)
                if any(len(g & h) / len(g | h) >= .8 for h in held if h | g):
                    dropped += 1
                    continue
                if text in seen:
                    continue
                seen.add(text)
                made += 1
                rows.append((text, label, f"{label}-{line_no}"))
    rng.shuffle(rows)
    with (ROOT / "data/train.csv").open("w", newline="") as f:
        csv.writer(f).writerows([("text", "label", "family"), *rows])
    print("train", len(rows), Counter(r[1] for r in rows), "families", len({r[2] for r in rows}), "dropped", dropped)
    print("repo", len(repo), Counter(l for _, l in repo), "hard", len(hard), Counter(l for _, l in hard))


main()
