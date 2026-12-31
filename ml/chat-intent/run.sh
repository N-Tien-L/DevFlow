#!/usr/bin/env bash
# Rebuilds the data, trains, and scores everything. Takes about four minutes. Needs uv and a JDK 21+ (JAVA_HOME).
set -euo pipefail
cd "$(dirname "$0")"
sha256sum -c data/challenge.sha256
uv sync -q
py=.venv/bin/python
$py src/build_dataset.py
$py src/eval_sets.py
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
$py src/instrument.py "$tmp/ChatIntentClassifier.java"
"$JAVA_HOME/bin/javac" -d "$tmp" "$tmp/ChatIntentClassifier.java" src/RegexBaseline.java src/RegexExplicit.java
for f in results/*.in; do
  "$JAVA_HOME/bin/java" -cp "$tmp" io.devflow.ai.internal.RegexBaseline "$f" "${f%.in}.regex_now.out"
  "$JAVA_HOME/bin/java" -cp "$tmp" io.devflow.ai.internal.RegexExplicit "$f" "${f%.in}.regex_explicit.out"
done
$py src/train.py
$py src/crossval.py
$py src/hybrid.py
$py src/audit.py
$py src/evaluate.py
$py src/figures.py
