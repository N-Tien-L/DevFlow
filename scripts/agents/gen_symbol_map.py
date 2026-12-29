#!/usr/bin/env python3
"""Generate a compact AST-based symbol map for Java/TypeScript modules using ast-grep.
Designed for the orchestrator to embed into 3-tier task briefs (0 extra worker tools, 0 USD).
"""
import argparse
import json
import os
import subprocess
import sys
from pathlib import Path

JAVA_PATTERNS = [
    ("type", "public class $NAME { $$$ }"),
    ("type", "class $NAME { $$$ }"),
    ("type", "public interface $NAME { $$$ }"),
    ("type", "public record $NAME($$$) { $$$ }"),
    ("type", "public enum $NAME { $$$ }"),
    ("method", "public $RET $NAME($$$) { $$$ }"),
    ("method", "$RET $NAME($$$);"),
]

TS_PATTERNS = [
    ("type", "export interface $NAME { $$$ }"),
    ("type", "export type $NAME = $BODY"),
    ("type", "export class $NAME { $$$ }"),
    ("fn", "export function $NAME($$$) { $$$ }"),
    ("fn", "export const $NAME = ($$$) => $BODY"),
]


def run_ast_grep(lang: str, pattern: str, target: str) -> list[dict]:
    cmd = ["ast-grep", "run", "-l", lang, "-p", pattern, "--json=compact", target]
    proc = subprocess.run(cmd, capture_output=True, text=True)
    if proc.returncode not in (0, 1) or not proc.stdout.strip():
        return []
    try:
        return json.loads(proc.stdout)
    except json.JSONDecodeError:
        return []


def first_signature_line(text: str) -> str:
    for line in text.splitlines():
        s = line.strip()
        if s and not s.startswith("//") and not s.startswith("/*") and not s.startswith("*"):
            return s.rstrip("{").strip()
    return text.splitlines()[0].strip() if text else ""


def collect_symbols(paths: list[str], lang: str, max_methods_per_file: int) -> dict[str, list[tuple[int, str, str]]]:
    patterns = JAVA_PATTERNS if lang == "java" else TS_PATTERNS
    by_file: dict[str, dict[int, tuple[str, str]]] = {}
    for target in paths:
        if not os.path.exists(target):
            continue
        for kind, pat in patterns:
            for m in run_ast_grep(lang, pat, target):
                fpath = m.get("file", "")
                line = m.get("range", {}).get("start", {}).get("line", 0) + 1
                sig = first_signature_line(m.get("text", ""))
                if not sig or len(sig) > 160:
                    sig = sig[:157] + "..."
                by_file.setdefault(fpath, {})
                if line not in by_file[fpath]:
                    by_file[fpath][line] = (kind, sig)

    result: dict[str, list[tuple[int, str, str]]] = {}
    for fpath in sorted(by_file.keys()):
        items = sorted((ln, k, s) for ln, (k, s) in by_file[fpath].items())
        types = [x for x in items if x[1] == "type"]
        others = [x for x in items if x[1] != "type"][:max_methods_per_file]
        merged = sorted(types + others, key=lambda x: x[0])
        if merged:
            result[fpath] = merged
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate compact symbol map for Orchestrator briefs.")
    parser.add_argument("paths", nargs="+", help="Directories or files to scan")
    parser.add_argument("--lang", choices=["java", "typescript"], default="java")
    parser.add_argument("--max-methods", type=int, default=12, help="Max methods per file")
    parser.add_argument("--out", help="Optional output markdown file")
    args = parser.parse_args()

    symbols = collect_symbols(args.paths, args.lang, args.max_methods)
    lines = [f"# Symbol Map ({args.lang}) — {len(symbols)} files\n"]
    for fpath, entries in symbols.items():
        rel = os.path.relpath(fpath, os.getcwd())
        lines.append(f"- `{rel}`")
        for ln, kind, sig in entries:
            prefix = "  - " if kind == "type" else "    - "
            lines.append(f"{prefix}L{ln}: `{sig}`")
    output = "\n".join(lines) + "\n"

    if args.out:
        Path(args.out).write_text(output, encoding="utf-8")
        print(f"Wrote {len(symbols)} files ({len(output)} bytes) to {args.out}")
    else:
        sys.stdout.write(output)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
