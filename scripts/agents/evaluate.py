"""Print a read-only agent exercise or score a JSON response from stdin."""
import json
import sys

TASKS = [
    ("Which scheduled class scans deadline risk?", "DeadlineRiskScanJob.java", "DeadlineRiskScanJob"),
    ("Which component renders the board export menu?", "BoardExportMenu.tsx", "BoardExportMenu"),
    ("Which API function parses a problem detail payload?", "problemDetail.ts", "parseProblemDetail"),
]

if len(sys.argv) == 1:
    print("Use only repository sources. Return a JSON array in order, one object per question")
    print('with keys "file" (repo-relative path) and "symbol" (exact identifier).')
    for question, _, _ in TASKS:
        print(question)
elif sys.argv[1:] == ["--score"]:
    import subprocess
    from pathlib import Path

    answers = json.load(sys.stdin)
    if not isinstance(answers, list) or len(answers) != len(TASKS):
        raise SystemExit("Expected one answer per question")
    tracked = set(subprocess.check_output(["git", "ls-files", "-z"]).decode().split("\0"))
    score = 0
    for answer, (question, filename, symbol) in zip(answers, TASKS):
        paths = [p for p in tracked if p.endswith("/" + filename)]
        ok = (len(paths) == 1 and isinstance(answer, dict)
              and answer.get("file") == paths[0] and answer.get("symbol") == symbol
              and symbol in Path(paths[0]).read_text())
        print("PASS" if ok else "MISS", question)
        score += int(ok)
    print(f"Correct {score}/{len(TASKS)}")
    raise SystemExit(int(score != len(TASKS)))
else:
    raise SystemExit(__doc__)
