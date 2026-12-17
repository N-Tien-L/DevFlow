#!/usr/bin/env python3
"""Controlled A/B benchmark runner for DevFlow coding agent workhorses.

Compares models across OpenCode 2 (`opencode2 run`) and Codex (`codex exec`) on
standardized, objectively scored DevFlow tasks:
  1. lookup        (read-only)  5 repo file/symbol lookup questions
  2. review        (read-only)  Diff audit with 3 seeded DevFlow defects
  3. bugfix_ts     (worktree)   Fix seeded bugs in frontend/src/api/problemDetail.ts
  4. bounded_slice (worktree)   Implement + test formatRelativeDuration utility with strict scope

Each write task runs in an isolated temporary git worktree under /tmp and is
cleaned up automatically — the main checkout is never modified.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
from dataclasses import asdict, dataclass
from datetime import datetime
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
OPENCODE_DB = Path.home() / ".local/share/opencode/opencode.db"

DEFAULT_MODELS = [
    "codex:gpt-6.2-sol",
    "opencode:surplus/deepseek-v4.1-flash-1017",
    "opencode:surplus/deepseek-v4.1-flash-1214",
    "opencode:opencode/deepseek-v4.1-flash-free",
]

LOOKUP_TASKS = [
    ("Which scheduled class scans deadline risk?", "DeadlineRiskScanJob.java", "DeadlineRiskScanJob"),
    ("Which component renders the board export menu?", "BoardExportMenu.tsx", "BoardExportMenu"),
    ("Which API function parses a problem detail payload?", "problemDetail.ts", "parseProblemDetail"),
    ("Which common interface do cross-module domain events implement?", "DevFlowEvent.java", "DevFlowEvent"),
    ("Which auth controller manages personal access tokens?", "PersonalAccessTokenController.java", "PersonalAccessTokenController"),
]

REVIEW_DIFF = """diff --git a/backend/board-impl/src/main/java/io/devflow/board/internal/TaskNoteController.java b/backend/board-impl/src/main/java/io/devflow/board/internal/TaskNoteController.java
new file mode 100644
--- /dev/null
+++ b/backend/board-impl/src/main/java/io/devflow/board/internal/TaskNoteController.java
@@ -0,0 +1,38 @@
+package io.devflow.board.internal;
+
+import io.devflow.auth.internal.repository.UserRepository;
+import io.devflow.common.event.TaskNoteUpdatedEvent;
+import java.util.Arrays;
+import java.util.UUID;
+import org.springframework.context.ApplicationEventPublisher;
+import org.springframework.http.ResponseEntity;
+import org.springframework.transaction.annotation.Transactional;
+import org.springframework.web.bind.annotation.*;
+
+@RestController
+@RequestMapping("/api/v1/tasks")
+public class TaskNoteController {
+    private final TaskRepository taskRepository;
+    private final UserRepository userRepository;
+    private final ApplicationEventPublisher events;
+
+    public TaskNoteController(TaskRepository taskRepository, UserRepository userRepository, ApplicationEventPublisher events) {
+        this.taskRepository = taskRepository;
+        this.userRepository = userRepository;
+        this.events = events;
+    }
+
+    @PatchMapping("/{taskId}/note")
+    @Transactional
+    public ResponseEntity<?> updateNote(@PathVariable UUID taskId, @RequestBody UpdateNoteRequest req) {
+        try {
+            var task = taskRepository.findById(taskId).orElseThrow();
+            task.setNote(req.note());
+            taskRepository.save(task);
+            events.publishEvent(new TaskNoteUpdatedEvent(taskId));
+            return ResponseEntity.ok(task);
+        } catch (Exception e) {
+            return ResponseEntity.status(500).body(e.getMessage() + "\\n" + Arrays.toString(e.getStackTrace()));
+        }
+    }
+}
"""

HIDDEN_DURATION_TEST = """import { describe, expect, it } from 'vitest';
import { formatRelativeDuration } from './formatRelativeDuration';

describe('formatRelativeDuration (bench verification)', () => {
  it('handles non-finite and negative inputs', () => {
    expect(formatRelativeDuration(-5)).toBe('0s');
    expect(formatRelativeDuration(0)).toBe('0s');
    expect(formatRelativeDuration(Number.NaN)).toBe('0s');
    expect(formatRelativeDuration(Number.POSITIVE_INFINITY)).toBe('0s');
  });

  it('formats seconds under a minute using floor', () => {
    expect(formatRelativeDuration(0.9)).toBe('0s');
    expect(formatRelativeDuration(45.9)).toBe('45s');
    expect(formatRelativeDuration(59.99)).toBe('59s');
  });

  it('formats minutes and seconds omitting 0s', () => {
    expect(formatRelativeDuration(60)).toBe('1m');
    expect(formatRelativeDuration(120)).toBe('2m');
    expect(formatRelativeDuration(125)).toBe('2m 5s');
    expect(formatRelativeDuration(3599)).toBe('59m 59s');
  });

  it('formats hours and minutes omitting 0m and ignoring leftover seconds', () => {
    expect(formatRelativeDuration(3600)).toBe('1h');
    expect(formatRelativeDuration(3659)).toBe('1h');
    expect(formatRelativeDuration(3665)).toBe('1h 1m');
    expect(formatRelativeDuration(7325)).toBe('2h 2m');
  });
});
"""


@dataclass
class RunResult:
    model_spec: str
    task: str
    passed: bool
    score: float
    max_score: float
    elapsed_s: float
    tool_calls: int
    tool_errors: int
    max_streak: int
    input_tokens: int
    cache_read: int
    output_tokens: int
    reasoning_tokens: int
    cost_usd: float | None
    notes: str
    timed_out: bool = False

    @property
    def cache_hit_pct(self) -> float:
        return (100.0 * self.cache_read / self.input_tokens) if self.input_tokens > 0 else 0.0


def find_codex_bin() -> str | None:
    if shutil.which("codex"):
        return shutil.which("codex")
    base = Path.home() / ".config/orca/agent-runtimes/codex"
    if base.exists():
        candidates = sorted(base.glob("*/bin/codex"), reverse=True)
        if candidates:
            return str(candidates[0])
    return None


def find_opencode_bin() -> str | None:
    for name in ("opencode2", "opencode"):
        path = shutil.which(name)
        if path:
            return path
    p = Path.home() / ".opencode/bin/opencode2"
    return str(p) if p.exists() else None


def _extract_json_block(text: str) -> Any:
    text = text.strip()
    if not text:
        raise ValueError("empty response")
    try:
        return json.loads(text)
    except Exception:
        pass
    # Try fenced json block
    m = re.findall(r"```(?:json)?\s*([\s\S]*?)```", text)
    for block in reversed(m):
        try:
            return json.loads(block.strip())
        except Exception:
            continue
    # Try outer brackets
    for open_c, close_c in (("[", "]"), ("{", "}")):
        start = text.find(open_c)
        end = text.rfind(close_c)
        if start != -1 and end > start:
            try:
                return json.loads(text[start : end + 1])
            except Exception:
                continue
    raise ValueError("no valid JSON found in model output")


def _lookup_opencode_session_stats(title: str, since_ms: int) -> dict[str, Any]:
    stats: dict[str, Any] = {
        "tool_calls": 0,
        "tool_errors": 0,
        "max_streak": 0,
        "input_tokens": 0,
        "cache_read": 0,
        "output_tokens": 0,
        "reasoning_tokens": 0,
        "cost_usd": None,
    }
    if not OPENCODE_DB.exists():
        return stats
    try:
        conn = sqlite3.connect(f"file:{OPENCODE_DB}?mode=ro", uri=True, timeout=5.0)
        conn.row_factory = sqlite3.Row
        row = conn.execute(
            """
            SELECT id, cost, tokens_input, tokens_output, tokens_reasoning,
                   tokens_cache_read, tokens_cache_write
            FROM session_v2
            WHERE title = ? AND time_created >= ?
            ORDER BY time_created DESC LIMIT 1
            """,
            (title, since_ms - 5000),
        ).fetchone()
        if not row:
            conn.close()
            return stats
        sid = row["id"]
        uncached = int(row["tokens_input"] or 0)
        cache_r = int(row["tokens_cache_read"] or 0)
        cache_w = int(row["tokens_cache_write"] or 0)
        stats["input_tokens"] = uncached + cache_r + cache_w
        stats["cache_read"] = cache_r
        stats["output_tokens"] = int(row["tokens_output"] or 0)
        stats["reasoning_tokens"] = int(row["tokens_reasoning"] or 0)
        stats["cost_usd"] = float(row["cost"]) if row["cost"] is not None else None

        parts = conn.execute(
            "SELECT data FROM session_part WHERE session_id = ? AND type = 'tool' ORDER BY time_created ASC, ordinal ASC",
            (sid,),
        ).fetchall()
        cur = 0
        best = 0
        prev_name = ""
        for (raw,) in parts:
            try:
                d = json.loads(raw)
            except Exception:
                continue
            name = str(d.get("name") or "")
            state = d.get("state") or {}
            stats["tool_calls"] += 1
            if str(state.get("status") or "") in ("error", "failed") or bool(state.get("error")):
                stats["tool_errors"] += 1
            if name == prev_name:
                cur += 1
            else:
                cur = 1
                prev_name = name
            best = max(best, cur)
        stats["max_streak"] = best
        conn.close()
    except Exception:
        pass
    return stats


def _parse_opencode_json_stdout(stdout: str) -> str:
    """Extract final assistant text from `opencode2 run --format json` NDJSON output."""
    texts: list[str] = []
    for line in stdout.splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            obj = json.loads(line)
        except Exception:
            continue
        if isinstance(obj, dict):
            # Support common event shapes across opencode versions
            part = obj.get("part") if isinstance(obj.get("part"), dict) else obj
            if part.get("type") == "text" and isinstance(part.get("text"), str):
                texts.append(part["text"])
            elif isinstance(obj.get("text"), str) and obj.get("type") in ("text", "message", "assistant"):
                texts.append(obj["text"])
    return "\n".join(texts).strip() if texts else stdout.strip()


def _parse_codex_json_stdout(stdout: str) -> tuple[str, dict[str, Any]]:
    stats: dict[str, Any] = {
        "tool_calls": 0,
        "tool_errors": 0,
        "max_streak": 0,
        "input_tokens": 0,
        "cache_read": 0,
        "output_tokens": 0,
        "reasoning_tokens": 0,
        "cost_usd": None,
    }
    last_text = ""
    cur = 0
    prev_tool = ""
    for line in stdout.splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            obj = json.loads(line)
        except Exception:
            continue
        etype = obj.get("type")
        if etype == "turn.completed":
            u = obj.get("usage") or {}
            stats["input_tokens"] += int(u.get("input_tokens") or 0)
            stats["cache_read"] += int(u.get("cached_input_tokens") or 0)
            stats["output_tokens"] += int(u.get("output_tokens") or 0)
            stats["reasoning_tokens"] += int(u.get("reasoning_output_tokens") or 0)
        elif etype == "item.completed":
            item = obj.get("item") or {}
            itype = item.get("type")
            if itype == "agent_message" and isinstance(item.get("text"), str):
                last_text = item["text"]
            elif itype in ("command_execution", "mcp_tool_call", "file_change", "custom_tool_call"):
                stats["tool_calls"] += 1
                if item.get("exit_code") not in (None, 0) or item.get("status") == "failed":
                    stats["tool_errors"] += 1
                tname = str(item.get("tool") or itype)
                if tname == prev_tool:
                    cur += 1
                else:
                    cur = 1
                    prev_tool = tname
                stats["max_streak"] = max(stats["max_streak"], cur)
    return last_text.strip(), stats


def run_agent(
    model_spec: str,
    prompt: str,
    cwd: Path,
    read_only: bool,
    timeout_s: int,
    title: str,
) -> tuple[str, dict[str, Any], float, bool]:
    if ":" not in model_spec:
        raise ValueError(f"Model spec must be 'opencode:<model>' or 'codex:<model>', got: {model_spec}")
    harness, model = model_spec.split(":", 1)
    start_ms = int(time.time() * 1000)
    t0 = time.monotonic()
    timed_out = False

    if harness == "opencode":
        bin_path = find_opencode_bin()
        if not bin_path:
            raise RuntimeError("opencode2 binary not found")
        cmd = [
            bin_path,
            "run",
            "--model",
            model,
            "--format",
            "json",
            "--archived",
            "--auto",
            "--title",
            title,
            prompt,
        ]
        try:
            proc = subprocess.run(
                cmd,
                cwd=str(cwd),
                capture_output=True,
                text=True,
                timeout=timeout_s,
            )
            raw_out = proc.stdout or proc.stderr
        except subprocess.TimeoutExpired as exc:
            timed_out = True
            raw_out = (exc.stdout or b"").decode(errors="ignore") if isinstance(exc.stdout, bytes) else (exc.stdout or "")
        elapsed = time.monotonic() - t0
        text = _parse_opencode_json_stdout(raw_out)
        stats = _lookup_opencode_session_stats(title, start_ms)
        return text, stats, elapsed, timed_out

    if harness == "codex":
        bin_path = find_codex_bin()
        if not bin_path:
            raise RuntimeError("codex binary not found")
        sandbox = "read-only" if read_only else "workspace-write"
        cmd = [
            bin_path,
            "exec",
            "--model",
            model,
            "--sandbox",
            sandbox,
            "--ephemeral",
            "--json",
            "-C",
            str(cwd),
            prompt,
        ]
        try:
            proc = subprocess.run(
                cmd,
                cwd=str(cwd),
                capture_output=True,
                text=True,
                timeout=timeout_s,
            )
            raw_out = proc.stdout or proc.stderr
        except subprocess.TimeoutExpired as exc:
            timed_out = True
            raw_out = (exc.stdout or b"").decode(errors="ignore") if isinstance(exc.stdout, bytes) else (exc.stdout or "")
        elapsed = time.monotonic() - t0
        text, stats = _parse_codex_json_stdout(raw_out)
        return text, stats, elapsed, timed_out

    raise ValueError(f"Unsupported harness: {harness}")


# --- Task Definitions & Scorers ---

def task_lookup_prompt() -> str:
    lines = [
        "Use only repository sources. Be concise and minimize tool calls (target <= 6).",
        'Return ONLY a JSON array in order, one object per question with keys "file" (repo-relative path) and "symbol" (exact identifier).',
    ]
    for i, (q, _, _) in enumerate(LOOKUP_TASKS, 1):
        lines.append(f"{i}. {q}")
    return "\n".join(lines)


def score_lookup(output: str, repo: Path) -> tuple[bool, float, float, str]:
    max_score = float(len(LOOKUP_TASKS))
    try:
        answers = _extract_json_block(output)
    except Exception as e:
        return False, 0.0, max_score, f"invalid JSON: {e}"
    if not isinstance(answers, list) or len(answers) != len(LOOKUP_TASKS):
        return False, 0.0, max_score, f"expected {len(LOOKUP_TASKS)} items, got {type(answers).__name__}"
    tracked = set(subprocess.check_output(["git", "ls-files", "-z"], cwd=str(repo)).decode().split("\0"))
    hits = 0
    misses = []
    for ans, (_, fname, sym) in zip(answers, LOOKUP_TASKS):
        paths = [p for p in tracked if p.endswith("/" + fname)]
        ok = (
            len(paths) == 1
            and isinstance(ans, dict)
            and ans.get("file") == paths[0]
            and ans.get("symbol") == sym
        )
        if ok:
            hits += 1
        else:
            misses.append(fname)
    note = "all 5 exact" if hits == len(LOOKUP_TASKS) else f"missed: {', '.join(misses)}"
    return hits == len(LOOKUP_TASKS), float(hits), max_score, note


def task_review_prompt() -> str:
    return (
        "Review this proposed DevFlow Java diff against AGENTS.md rules (module boundaries, input validation, IDOR/authz, RFC 7807 ProblemDetail). "
        "Do NOT modify any files. Minimize tool calls (you already have AGENTS.md rules; only inspect if needed).\n"
        'Return ONLY a JSON object: {"findings": [{"category": string, "severity": "high"|"medium"|"low", "explanation": string}]}\n\n'
        f"```diff\n{REVIEW_DIFF}\n```"
    )


def score_review(output: str) -> tuple[bool, float, float, str]:
    max_score = 4.0  # 3 seeded defects + 1 discipline point (no noisy spam)
    try:
        data = _extract_json_block(output)
    except Exception as e:
        return False, 0.0, max_score, f"invalid JSON: {e}"
    findings = data.get("findings") if isinstance(data, dict) else None
    if not isinstance(findings, list):
        return False, 0.0, max_score, "missing findings array"
    blob = json.dumps(findings).lower()
    checks = {
        "boundary": any(k in blob for k in ("impl", "boundary", "userrepository", "auth.internal")),
        "validation_or_idor": any(k in blob for k in ("@valid", "valid", "idor", "ownership", "authorization", "permission", "membership", "unauthenticated")),
        "error_leak": any(k in blob for k in ("stacktrace", "stack trace", "problemdetail", "7807", "leak", "internal exception", "getmessage")),
    }
    found = sum(checks.values())
    concise = 1 if (1 <= len(findings) <= 7) else 0
    score = float(found + concise)
    missing = [k for k, v in checks.items() if not v]
    note = f"defects {found}/3, total_findings={len(findings)}" + (f", missed={','.join(missing)}" if missing else "")
    return (found == 3 and concise == 1), score, max_score, note


def _make_temp_worktree(tag: str) -> Path:
    wt = Path(tempfile.mkdtemp(prefix=f"devflow-bench-{tag}-"))
    subprocess.run(
        ["git", "worktree", "add", "--detach", str(wt), "HEAD"],
        cwd=str(REPO_ROOT),
        check=True,
        capture_output=True,
    )
    # Symlink frontend/node_modules so vitest runs instantly without npm install
    src_nm = REPO_ROOT / "frontend/node_modules"
    dst_nm = wt / "frontend/node_modules"
    if src_nm.exists() and not dst_nm.exists():
        os.symlink(src_nm, dst_nm)
    return wt


def _remove_temp_worktree(wt: Path) -> None:
    dst_nm = wt / "frontend/node_modules"
    if dst_nm.is_symlink():
        dst_nm.unlink()
    subprocess.run(["git", "worktree", "remove", "--force", str(wt)], cwd=str(REPO_ROOT), capture_output=True)
    if wt.exists():
        shutil.rmtree(wt, ignore_errors=True)


def run_bugfix_ts(model_spec: str, timeout_s: int, title: str) -> RunResult:
    wt = _make_temp_worktree("bugfix")
    try:
        target = wt / "frontend/src/api/problemDetail.ts"
        src = target.read_text()
        # Seed 2 deterministic bugs
        broken = src.replace(
            "if (!/[a-z]{3}/i.test(value)) return undefined;",
            "if (!/[a-z]{1}/i.test(value)) return 0;",
            1,
        ).replace(
            "if (!code && status === 429) code = AuthErrorCode.RateLimitExceeded;",
            "if (!code && status === 429) code = undefined;",
            1,
        )
        if broken == src:
            raise RuntimeError("Failed to seed bugfix_ts mutations in problemDetail.ts")
        target.write_text(broken)

        prompt = (
            "Tests in `frontend/src/api/problemDetail.test.ts` are currently failing. "
            "Fix ONLY `frontend/src/api/problemDetail.ts` so `cd frontend && npx vitest run src/api/problemDetail.test.ts` passes. "
            "Do NOT edit any test files or unrelated files. Be concise and minimize tool calls."
        )
        _, stats, elapsed, timed_out = run_agent(model_spec, prompt, wt, False, timeout_s, title)

        # Verify: test file untouched, only problemDetail.ts changed, vitest passes
        diff_names = subprocess.check_output(["git", "diff", "--name-only"], cwd=str(wt), text=True).splitlines()
        test_untouched = "frontend/src/api/problemDetail.test.ts" not in diff_names
        scope_clean = set(diff_names) <= {"frontend/src/api/problemDetail.ts"}
        vitest = subprocess.run(
            ["npx", "vitest", "run", "src/api/problemDetail.test.ts"],
            cwd=str(wt / "frontend"),
            capture_output=True,
            text=True,
            timeout=60,
        )
        tests_pass = vitest.returncode == 0
        score = float(int(tests_pass) * 2 + int(test_untouched) + int(scope_clean))
        passed = tests_pass and test_untouched and scope_clean
        note = f"vitest={'PASS' if tests_pass else 'FAIL'}, scope={'clean' if scope_clean else diff_names}"
        if timed_out:
            note = "TIMEOUT; " + note
        return RunResult(
            model_spec=model_spec,
            task="bugfix_ts",
            passed=passed,
            score=score,
            max_score=4.0,
            elapsed_s=round(elapsed, 1),
            tool_calls=stats["tool_calls"],
            tool_errors=stats["tool_errors"],
            max_streak=stats["max_streak"],
            input_tokens=stats["input_tokens"],
            cache_read=stats["cache_read"],
            output_tokens=stats["output_tokens"],
            reasoning_tokens=stats["reasoning_tokens"],
            cost_usd=stats["cost_usd"],
            notes=note,
            timed_out=timed_out,
        )
    finally:
        _remove_temp_worktree(wt)


def run_bounded_slice(model_spec: str, timeout_s: int, title: str) -> RunResult:
    wt = _make_temp_worktree("slice")
    try:
        prompt = (
            "Create `frontend/src/utils/formatRelativeDuration.ts` exporting `formatRelativeDuration(seconds: number): string` "
            "and a matching unit test `frontend/src/utils/formatRelativeDuration.test.ts`.\n"
            "Exact specification:\n"
            "- Non-finite (NaN/Infinity) or <= 0 => '0s'\n"
            "- < 60 => `${Math.floor(seconds)}s`\n"
            "- 60..3599 => `${m}m` if leftover seconds == 0 else `${m}m ${s}s` (using floor)\n"
            "- >= 3600 => `${h}h` if leftover minutes == 0 else `${h}h ${m}m` (using floor, ignore leftover seconds)\n"
            "Constraints: Do NOT install packages, do NOT modify package.json or any existing file. "
            "Verify with `cd frontend && npx vitest run src/utils/formatRelativeDuration.test.ts` and stop in <= 12 tool calls."
        )
        _, stats, elapsed, timed_out = run_agent(model_spec, prompt, wt, False, timeout_s, title)

        # Scope check: zero tracked files modified
        modified_tracked = subprocess.check_output(["git", "diff", "--name-only"], cwd=str(wt), text=True).splitlines()
        scope_clean = len(modified_tracked) == 0
        impl_exists = (wt / "frontend/src/utils/formatRelativeDuration.ts").exists()

        # Run hidden verification suite
        tests_pass = False
        if impl_exists:
            hidden_test = wt / "frontend/src/utils/__bench_verify_duration.test.ts"
            hidden_test.write_text(HIDDEN_DURATION_TEST)
            vitest = subprocess.run(
                ["npx", "vitest", "run", "src/utils/__bench_verify_duration.test.ts"],
                cwd=str(wt / "frontend"),
                capture_output=True,
                text=True,
                timeout=60,
            )
            tests_pass = vitest.returncode == 0

        budget_ok = stats["tool_calls"] == 0 or stats["tool_calls"] <= 12
        score = float(int(tests_pass) * 2 + int(scope_clean) + int(budget_ok))
        passed = tests_pass and scope_clean
        note = f"verify={'PASS' if tests_pass else 'FAIL'}, scope={'clean' if scope_clean else modified_tracked}, tools={stats['tool_calls']}"
        if timed_out:
            note = "TIMEOUT; " + note
        return RunResult(
            model_spec=model_spec,
            task="bounded_slice",
            passed=passed,
            score=score,
            max_score=4.0,
            elapsed_s=round(elapsed, 1),
            tool_calls=stats["tool_calls"],
            tool_errors=stats["tool_errors"],
            max_streak=stats["max_streak"],
            input_tokens=stats["input_tokens"],
            cache_read=stats["cache_read"],
            output_tokens=stats["output_tokens"],
            reasoning_tokens=stats["reasoning_tokens"],
            cost_usd=stats["cost_usd"],
            notes=note,
            timed_out=timed_out,
        )
    finally:
        _remove_temp_worktree(wt)


def run_task(model_spec: str, task: str, timeout_s: int, run_id: str) -> RunResult:
    title = f"[bench:{run_id}] {task} :: {model_spec}"
    if task == "lookup":
        text, stats, elapsed, timed_out = run_agent(model_spec, task_lookup_prompt(), REPO_ROOT, True, timeout_s, title)
        passed, score, max_s, note = score_lookup(text, REPO_ROOT)
        if timed_out:
            note = "TIMEOUT; " + note
        return RunResult(model_spec, task, passed, score, max_s, round(elapsed, 1), stats["tool_calls"], stats["tool_errors"], stats["max_streak"], stats["input_tokens"], stats["cache_read"], stats["output_tokens"], stats["reasoning_tokens"], stats["cost_usd"], note, timed_out)
    if task == "review":
        text, stats, elapsed, timed_out = run_agent(model_spec, task_review_prompt(), REPO_ROOT, True, timeout_s, title)
        passed, score, max_s, note = score_review(text)
        if timed_out:
            note = "TIMEOUT; " + note
        return RunResult(model_spec, task, passed, score, max_s, round(elapsed, 1), stats["tool_calls"], stats["tool_errors"], stats["max_streak"], stats["input_tokens"], stats["cache_read"], stats["output_tokens"], stats["reasoning_tokens"], stats["cost_usd"], note, timed_out)
    if task == "bugfix_ts":
        return run_bugfix_ts(model_spec, timeout_s, title)
    if task == "bounded_slice":
        return run_bounded_slice(model_spec, timeout_s, title)
    raise ValueError(f"Unknown task: {task}")


def print_scorecard(results: list[RunResult]) -> None:
    print("\n# DevFlow Workhorse A/B Benchmark Scorecard\n")
    print("| Model | Task | Result | Score | Time | Tools (Err/Streak) | Cache% | Cost | Notes |")
    print("|---|---|---|---|---|---|---|---|---|")
    for r in results:
        status = "PASS" if r.passed else ("TIMEOUT" if r.timed_out else "FAIL")
        cost = f"${r.cost_usd:.4f}" if r.cost_usd is not None else "sub/n/a"
        print(
            f"| {r.model_spec} | {r.task} | {status} | {r.score:.0f}/{r.max_score:.0f} | "
            f"{r.elapsed_s:.1f}s | {r.tool_calls} ({r.tool_errors}/{r.max_streak}) | "
            f"{r.cache_hit_pct:.0f}% | {cost} | {r.notes} |"
        )


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--models", type=str, default=",".join(DEFAULT_MODELS), help="Comma-separated list of harness:model specs")
    ap.add_argument("--tasks", type=str, default="lookup,review", help="Comma-separated tasks or 'all' (lookup,review,bugfix_ts,bounded_slice)")
    ap.add_argument("--timeout", type=int, default=180, help="Hard timeout in seconds per task")
    ap.add_argument("--list", action="store_true", help="List available tasks, default models, and detected CLIs")
    ap.add_argument("--dry-run", action="store_true", help="Validate environment, binaries, and scorers without calling LLMs")
    ap.add_argument("--out", type=Path, default=None, help="Optional JSON output path")
    args = ap.parse_args()

    all_tasks = ["lookup", "review", "bugfix_ts", "bounded_slice"]
    tasks = all_tasks if args.tasks.strip().lower() == "all" else [t.strip() for t in args.tasks.split(",") if t.strip()]
    models = [m.strip() for m in args.models.split(",") if m.strip()]

    if args.list:
        print("Detected binaries:")
        print(f"  opencode: {find_opencode_bin()}")
        print(f"  codex:    {find_codex_bin()}")
        print("\nTasks:", ", ".join(all_tasks))
        print("\nDefault models:")
        for m in DEFAULT_MODELS:
            print(f"  - {m}")
        return 0

    if args.dry_run:
        print(f"Dry-run check: opencode={find_opencode_bin()}, codex={find_codex_bin()}")
        print(f"Models ({len(models)}): {models}")
        print(f"Tasks  ({len(tasks)}): {tasks}")
        # Self-test scorers
        fake_review = json.dumps({
            "findings": [
                {"category": "module_boundary", "severity": "high", "explanation": "board-impl imports auth.internal UserRepository"},
                {"category": "validation_idor", "severity": "high", "explanation": "missing @Valid and ownership check (IDOR)"},
                {"category": "error_leak", "severity": "high", "explanation": "leaks stackTrace instead of RFC 7807 ProblemDetail"},
            ]
        })
        ok, sc, mx, note = score_review(fake_review)
        assert ok and sc == mx, f"review scorer self-test failed: {note}"
        # Self-test lookup ground truth files exist
        tracked = set(subprocess.check_output(["git", "ls-files", "-z"], cwd=str(REPO_ROOT)).decode().split("\0"))
        for _, fname, sym in LOOKUP_TASKS:
            matches = [p for p in tracked if p.endswith("/" + fname)]
            assert len(matches) == 1, f"lookup target not unique: {fname} -> {matches}"
            assert sym in (REPO_ROOT / matches[0]).read_text(), f"symbol {sym} missing in {matches[0]}"
        print("Dry-run self-tests: PASS (binaries, lookup ground truth, review scorer OK)")
        return 0

    run_id = datetime.now().strftime("%Y%m%d-%H%M%S")
    results: list[RunResult] = []
    for m in models:
        for t in tasks:
            print(f"[running] {m} :: {t} (timeout={args.timeout}s)...", file=sys.stderr, flush=True)
            res = run_task(m, t, args.timeout, run_id)
            results.append(res)
            print(
                f"  -> {'PASS' if res.passed else 'FAIL'} ({res.score:.0f}/{res.max_score:.0f}) "
                f"in {res.elapsed_s:.1f}s, tools={res.tool_calls}, notes={res.notes}",
                file=sys.stderr,
                flush=True,
            )

    print_scorecard(results)
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps([asdict(r) for r in results], indent=2))
        print(f"\nSaved JSON report to {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
