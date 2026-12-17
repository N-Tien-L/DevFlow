#!/usr/bin/env python3
"""Audit real-world agent efficiency and thrashing across OpenCode 2 and Codex local logs.

Read-only: queries ~/.local/share/opencode/opencode.db (SQLite URI ?mode=ro)
and ~/.codex/sessions/**/*.jsonl without modifying any agent state.
"""
from __future__ import annotations

import argparse
import json
import re
import sqlite3
import sys
import time
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

DEFAULT_OPENCODE_DB = Path.home() / ".local/share/opencode/opencode.db"
DEFAULT_CODEX_SESSIONS = Path.home() / ".codex/sessions"

EDIT_TOOL_HINTS = (
    "write",
    "edit",
    "patch",
    "apply_patch",
    "multiedit",
    "replace",
    "create_file",
)


@dataclass
class SessionMetrics:
    harness: str
    session_id: str
    model: str
    title: str
    cwd: str
    created_ms: int
    updated_ms: int
    active_ms: int = 0
    outcome: str = "unknown"
    steps: int = 0
    tool_calls: int = 0
    tool_errors: int = 0
    edit_tools: int = 0
    files_touched: int = 0
    max_same_tool_streak: int = 0
    max_streak_tool: str = ""
    top_tools: dict[str, int] = field(default_factory=dict)
    total_input: int = 0
    cache_read: int = 0
    output_tokens: int = 0
    reasoning_tokens: int = 0
    cost_usd: float | None = None
    ttft_ms_samples: list[float] = field(default_factory=list)
    compactions: int = 0

    @property
    def duration_min(self) -> float:
        if self.active_ms > 0:
            return self.active_ms / 60000.0
        if self.updated_ms <= self.created_ms:
            return 0.0
        return (self.updated_ms - self.created_ms) / 60000.0

    @property
    def cache_hit_pct(self) -> float:
        return (100.0 * self.cache_read / self.total_input) if self.total_input > 0 else 0.0

    @property
    def tool_err_pct(self) -> float:
        return (100.0 * self.tool_errors / self.tool_calls) if self.tool_calls > 0 else 0.0

    @property
    def is_thrashing(self) -> bool:
        streak_limit = 15 if self.max_streak_tool in ("shell", "bash", "exec_command", "exec") else 8
        return (
            self.max_same_tool_streak >= streak_limit
            or (self.tool_calls >= 50 and self.edit_tools == 0 and self.files_touched == 0)
            or (self.tool_calls >= 10 and self.tool_err_pct >= 20.0)
        )


def _is_edit_tool(name: str) -> bool:
    low = (name or "").lower()
    return any(h in low for h in EDIT_TOOL_HINTS)


def _parse_iso_ms(ts: str | None) -> int:
    if not ts:
        return 0
    try:
        dt = datetime.fromisoformat(ts.replace("Z", "+00:00"))
        return int(dt.timestamp() * 1000)
    except ValueError:
        return 0


def _format_opencode_model(raw: str | None) -> str:
    if not raw:
        return "unknown"
    try:
        obj = json.loads(raw)
    except Exception:
        return str(raw)
    if not isinstance(obj, dict):
        return str(obj)
    provider = obj.get("providerID") or obj.get("provider") or ""
    mid = obj.get("id") or obj.get("modelID") or "unknown"
    variant = obj.get("variant")
    base = f"{provider}/{mid}" if provider and not mid.startswith(provider + "/") else mid
    if variant and variant != "default":
        return f"{base} [{variant}]"
    return base


def _update_streak(tool_seq: list[tuple[str, bool]]) -> tuple[int, str]:
    """Longest consecutive streak of identical non-edit tool calls."""
    best = 0
    best_name = ""
    cur = 0
    cur_name = ""
    for name, is_edit in tool_seq:
        if is_edit:
            cur = 0
            cur_name = ""
            continue
        if name == cur_name:
            cur += 1
        else:
            cur = 1
            cur_name = name
        if cur > best:
            best = cur
            best_name = cur_name
    return best, best_name


def load_opencode_sessions(db_path: Path, cutoff_ms: int) -> list[SessionMetrics]:
    if not db_path.exists():
        return []
    uri = f"file:{db_path}?mode=ro"
    conn = sqlite3.connect(uri, uri=True, timeout=5.0)
    conn.row_factory = sqlite3.Row
    try:
        cur = conn.execute(
            """
            SELECT id, title, directory, model, cost,
                   tokens_input, tokens_output, tokens_reasoning,
                   tokens_cache_read, tokens_cache_write,
                   time_created, time_updated, idle_outcome
            FROM session_v2
            WHERE time_created >= ?
            ORDER BY time_created DESC
            """,
            (cutoff_ms,),
        )
        sessions: dict[str, SessionMetrics] = {}
        for r in cur.fetchall():
            uncached_in = int(r["tokens_input"] or 0)
            cache_read = int(r["tokens_cache_read"] or 0)
            cache_write = int(r["tokens_cache_write"] or 0)
            sm = SessionMetrics(
                harness="opencode2",
                session_id=r["id"],
                model=_format_opencode_model(r["model"]),
                title=(r["title"] or "").strip(),
                cwd=r["directory"] or "",
                created_ms=int(r["time_created"] or 0),
                updated_ms=int(r["time_updated"] or 0),
                outcome=r["idle_outcome"] or "unknown",
                total_input=uncached_in + cache_read + cache_write,
                cache_read=cache_read,
                output_tokens=int(r["tokens_output"] or 0),
                reasoning_tokens=int(r["tokens_reasoning"] or 0),
                cost_usd=float(r["cost"]) if r["cost"] is not None else None,
            )
            sessions[sm.session_id] = sm

        if not sessions:
            return []

        ids = tuple(sessions.keys())
        # Process messages in chunks to stay under SQLite parameter limits
        chunk_size = 400
        touched_files: dict[str, set[str]] = defaultdict(set)
        msg_models: dict[str, Counter[str]] = defaultdict(Counter)

        for i in range(0, len(ids), chunk_size):
            batch = ids[i : i + chunk_size]
            placeholders = ",".join("?" for _ in batch)
            rows = conn.execute(
                f"SELECT session_id, type, data FROM session_message WHERE session_id IN ({placeholders})",
                batch,
            ).fetchall()
            for r in rows:
                sid = r["session_id"]
                sm = sessions[sid]
                mtype = r["type"]
                if mtype == "compaction":
                    sm.compactions += 1
                    continue
                if mtype != "assistant":
                    continue
                sm.steps += 1
                try:
                    d = json.loads(r["data"])
                except Exception:
                    continue
                m_obj = d.get("model")
                if isinstance(m_obj, dict):
                    msg_models[sid][_format_opencode_model(json.dumps(m_obj))] += 1
                t_obj = d.get("time") or {}
                if isinstance(t_obj, dict):
                    c_ms = t_obj.get("created")
                    f_ms = t_obj.get("firstToken")
                    done_ms = t_obj.get("completed") or t_obj.get("streamed")
                    if isinstance(c_ms, (int, float)) and isinstance(f_ms, (int, float)) and f_ms >= c_ms:
                        sm.ttft_ms_samples.append(float(f_ms - c_ms))
                    if isinstance(c_ms, (int, float)) and isinstance(done_ms, (int, float)) and done_ms >= c_ms:
                        sm.active_ms += min(int(done_ms - c_ms), 600_000)
                snap = d.get("snapshot") or {}
                if isinstance(snap, dict):
                    for fp in snap.get("files") or []:
                        if isinstance(fp, str):
                            touched_files[sid].add(fp)

        # Tool parts ordered by message creation & ordinal
        tool_seqs: dict[str, list[tuple[str, bool]]] = defaultdict(list)
        tool_counts: dict[str, Counter[str]] = defaultdict(Counter)
        for i in range(0, len(ids), chunk_size):
            batch = ids[i : i + chunk_size]
            placeholders = ",".join("?" for _ in batch)
            rows = conn.execute(
                f"""
                SELECT session_id, data
                FROM session_part
                WHERE type = 'tool' AND session_id IN ({placeholders})
                ORDER BY time_created ASC, ordinal ASC
                """,
                batch,
            ).fetchall()
            for r in rows:
                sid = r["session_id"]
                sm = sessions[sid]
                try:
                    d = json.loads(r["data"])
                except Exception:
                    continue
                name = str(d.get("name") or "unknown")
                state = d.get("state") or {}
                status = str(state.get("status") or "")
                is_err = status in ("error", "failed") or bool(state.get("error"))
                sm.tool_calls += 1
                if is_err:
                    sm.tool_errors += 1
                is_edit = _is_edit_tool(name)
                if is_edit:
                    sm.edit_tools += 1
                tool_counts[sid][name] += 1
                tool_seqs[sid].append((name, is_edit))

        for sid, sm in sessions.items():
            if sm.model == "unknown" and msg_models[sid]:
                sm.model = msg_models[sid].most_common(1)[0][0]
            sm.files_touched = len(touched_files[sid])
            sm.top_tools = dict(tool_counts[sid].most_common(5))
            sm.max_same_tool_streak, sm.max_streak_tool = _update_streak(tool_seqs[sid])

        return list(sessions.values())
    finally:
        conn.close()


def _codex_output_has_error(payload: dict[str, Any]) -> bool:
    out = payload.get("output")
    text = ""
    if isinstance(out, str):
        text = out
    elif isinstance(out, list):
        parts = []
        for item in out:
            if isinstance(item, dict):
                parts.append(str(item.get("text") or ""))
            else:
                parts.append(str(item))
        text = "\n".join(parts)
    low = text.lower()
    if "exit code:" in low and "exit code: 0" not in low:
        return True
    if "process exited with code" in low and "code 0" not in low:
        return True
    if low.startswith("error:") or "command failed" in low or "traceback (most recent call last)" in low:
        return True
    return False


def load_codex_sessions(sessions_dir: Path, cutoff_ms: int) -> list[SessionMetrics]:
    if not sessions_dir.exists():
        return []
    results: list[SessionMetrics] = []
    cutoff_sec = cutoff_ms / 1000.0
    for path in sorted(sessions_dir.rglob("*.jsonl")):
        try:
            st = path.stat()
        except OSError:
            continue
        if cutoff_ms > 0 and st.st_mtime < cutoff_sec:
            continue

        model_counts: Counter[str] = Counter()
        cwd = ""
        title = path.stem
        created_ms = 0
        updated_ms = 0
        active_ms = 0
        prev_ts_ms = 0
        steps = 0
        total_in = 0
        cache_read = 0
        out_tok = 0
        reason_tok = 0
        tool_seq: list[tuple[str, bool]] = []
        tool_counts: Counter[str] = Counter()
        tool_errors = 0
        edit_tools = 0
        completed_turns = 0
        started_turns = 0
        files_hint = 0

        try:
            lines = path.read_text(errors="ignore").splitlines()
        except OSError:
            continue

        for line in lines:
            if not line.strip():
                continue
            try:
                obj = json.loads(line)
            except Exception:
                continue
            ts_ms = _parse_iso_ms(obj.get("timestamp"))
            if ts_ms:
                if not created_ms or ts_ms < created_ms:
                    created_ms = ts_ms
                if ts_ms > updated_ms:
                    updated_ms = ts_ms
                if prev_ts_ms and 0 < (ts_ms - prev_ts_ms) <= 180_000:
                    active_ms += ts_ms - prev_ts_ms
                prev_ts_ms = ts_ms

            otype = obj.get("type")
            pl = obj.get("payload")
            if not isinstance(pl, dict):
                continue

            if otype == "turn_context":
                if not cwd and pl.get("cwd"):
                    cwd = str(pl["cwd"])
            elif otype == "token_usage_record":
                steps += 1
                m = pl.get("model")
                if m:
                    model_counts[str(m)] += 1
                u = pl.get("usage") or {}
                total_in += int(u.get("input_tokens") or 0)
                cache_read += int(u.get("cached_input_tokens") or 0)
                out_tok += int(u.get("output_tokens") or 0)
                reason_tok += int(u.get("reasoning_output_tokens") or 0)
            elif otype == "event_msg":
                sub = pl.get("type")
                if sub == "thread_settings_applied":
                    ts = pl.get("thread_settings") or {}
                    if ts.get("model") and not model_counts:
                        model_counts[str(ts["model"])] += 1
                elif sub == "task_started":
                    started_turns += 1
                elif sub == "task_complete":
                    completed_turns += 1
                elif sub == "item_completed":
                    item = pl.get("item") or {}
                    if item.get("type") == "UserMessage" and title == path.stem:
                        content = item.get("content") or []
                        for c in content:
                            if isinstance(c, dict) and c.get("text"):
                                title = str(c["text"]).strip().replace("\n", " ")[:80]
                                break
            elif otype == "response_item":
                sub = pl.get("type")
                if sub in ("custom_tool_call", "function_call"):
                    name = str(pl.get("name") or "unknown")
                    raw_in = str(pl.get("input") or pl.get("arguments") or "")
                    sub_calls = re.findall(r"tools\.([a-zA-Z0-9_]+)\s*\(", raw_in) if name == "exec" else []
                    eff_names = sub_calls if sub_calls else [name]
                    shell_write_hint = bool(re.search(r"(\bsed\s+-i\b|write_text\(|open\([^)]*['\"]w['\"]|\bapply_patch\b)", raw_in))
                    for eff in eff_names:
                        is_edit = _is_edit_tool(eff) or (eff == "exec_command" and shell_write_hint)
                        if is_edit:
                            edit_tools += 1
                            files_hint += 1
                        tool_counts[eff] += 1
                        tool_seq.append((eff, is_edit))
                elif sub in ("custom_tool_call_output", "function_call_output"):
                    if _codex_output_has_error(pl):
                        tool_errors += 1

        if cutoff_ms > 0 and created_ms and created_ms < cutoff_ms:
            continue
        if steps == 0 and not tool_seq:
            continue

        model = model_counts.most_common(1)[0][0] if model_counts else "unknown"
        outcome = "succeeded" if (completed_turns > 0 and completed_turns >= started_turns) else "partial"
        max_streak, streak_tool = _update_streak(tool_seq)
        results.append(
            SessionMetrics(
                harness="codex",
                session_id=path.stem[:32],
                model=model,
                title=title,
                cwd=cwd,
                created_ms=created_ms,
                updated_ms=updated_ms,
                active_ms=active_ms,
                outcome=outcome,
                steps=steps,
                tool_calls=len(tool_seq),
                tool_errors=tool_errors,
                edit_tools=edit_tools,
                files_touched=files_hint,
                max_same_tool_streak=max_streak,
                max_streak_tool=streak_tool,
                top_tools=dict(tool_counts.most_common(5)),
                total_input=total_in,
                cache_read=cache_read,
                output_tokens=out_tok,
                reasoning_tokens=reason_tok,
                cost_usd=None,  # Codex subscription plan
            )
        )
    return results


def _fmt_tok(n: float) -> str:
    if n >= 1_000_000:
        return f"{n / 1_000_000:.2f}M"
    if n >= 1_000:
        return f"{n / 1_000:.1f}k"
    return f"{n:.0f}"


def aggregate_by_model(sessions: list[SessionMetrics]) -> list[dict[str, Any]]:
    groups: dict[tuple[str, str], list[SessionMetrics]] = defaultdict(list)
    for s in sessions:
        groups[(s.harness, s.model)].append(s)

    rows = []
    for (harness, model), items in groups.items():
        n = len(items)
        tot_steps = sum(s.steps for s in items)
        tot_tools = sum(s.tool_calls for s in items)
        tot_err = sum(s.tool_errors for s in items)
        tot_edits = sum(s.edit_tools for s in items)
        tot_files = sum(s.files_touched for s in items)
        tot_in = sum(s.total_input for s in items)
        tot_cache = sum(s.cache_read for s in items)
        tot_out = sum(s.output_tokens for s in items)
        tot_reason = sum(s.reasoning_tokens for s in items)
        costs = [s.cost_usd for s in items if s.cost_usd is not None]
        tot_cost = sum(costs) if costs else None
        ttfts = [x for s in items for x in s.ttft_ms_samples]
        thrash_cnt = sum(1 for s in items if s.is_thrashing)
        succ_cnt = sum(1 for s in items if s.outcome == "succeeded")
        max_streak = max((s.max_same_tool_streak for s in items), default=0)
        avg_min = sum(s.duration_min for s in items) / n

        # Reason ratio: for opencode reasoning is separate from output; for codex it is subset/separate depending on API
        reason_ratio = (
            (100.0 * tot_reason / (tot_out + tot_reason))
            if harness == "opencode2" and (tot_out + tot_reason) > 0
            else (100.0 * tot_reason / tot_out if tot_out > 0 else 0.0)
        )

        rows.append(
            {
                "harness": harness,
                "model": model,
                "sessions": n,
                "succeeded": succ_cnt,
                "thrash_sessions": thrash_cnt,
                "avg_steps": round(tot_steps / n, 1),
                "avg_tools": round(tot_tools / n, 1),
                "tool_err_pct": round(100.0 * tot_err / tot_tools, 1) if tot_tools else 0.0,
                "edits_per_100_tools": round(100.0 * tot_edits / tot_tools, 1) if tot_tools else 0.0,
                "files_touched": tot_files,
                "max_streak": max_streak,
                "cache_hit_pct": round(100.0 * tot_cache / tot_in, 1) if tot_in else 0.0,
                "reason_pct": round(reason_ratio, 1),
                "avg_input": round(tot_in / n),
                "avg_output": round(tot_out / n),
                "avg_ttft_s": round((sum(ttfts) / len(ttfts)) / 1000.0, 2) if ttfts else None,
                "avg_min": round(avg_min, 1),
                "total_cost_usd": round(tot_cost, 4) if tot_cost is not None else None,
                "avg_cost_usd": round(tot_cost / n, 4) if tot_cost is not None else None,
            }
        )
    rows.sort(key=lambda r: (-r["sessions"], r["harness"], r["model"]))
    return rows


def print_markdown_report(
    agg: list[dict[str, Any]],
    sessions: list[SessionMetrics],
    show_sessions: bool,
    days: int,
    min_steps: int,
    repo: str | None,
) -> None:
    scope = f"last {days}d" if days > 0 else "all-time"
    if repo:
        scope += f", repo~'{repo}'"
    print(f"# Workhorse Agent Telemetry Audit ({scope}, min_steps>={min_steps})")
    print(f"Total qualifying sessions: {len(sessions)}\n")

    if not agg:
        print("No sessions matched the filter.")
        return

    headers = [
        "Harness",
        "Model",
        "Sess (OK/Loop)",
        "Avg Steps",
        "Avg Tools",
        "Tool Err%",
        "Edits/100t",
        "Max Streak",
        "Cache Hit%",
        "Reason%",
        "Avg Min",
        "Avg TTFT",
        "Cost (Tot / Avg)",
    ]
    print("| " + " | ".join(headers) + " |")
    print("|" + "|".join(["---"] * len(headers)) + "|")
    for r in agg:
        ttft = f"{r['avg_ttft_s']:.1f}s" if r["avg_ttft_s"] is not None else "n/a"
        cost = (
            f"${r['total_cost_usd']:.3f} / ${r['avg_cost_usd']:.4f}"
            if r["total_cost_usd"] is not None
            else "sub/n/a"
        )
        line = [
            r["harness"],
            r["model"],
            f"{r['sessions']} ({r['succeeded']}/{r['thrash_sessions']})",
            f"{r['avg_steps']:.1f}",
            f"{r['avg_tools']:.1f}",
            f"{r['tool_err_pct']:.1f}%",
            f"{r['edits_per_100_tools']:.1f}",
            str(r["max_streak"]),
            f"{r['cache_hit_pct']:.1f}%",
            f"{r['reason_pct']:.1f}%",
            f"{r['avg_min']:.1f}m",
            ttft,
            cost,
        ]
        print("| " + " | ".join(line) + " |")

    if show_sessions:
        flagged = sorted(
            [s for s in sessions if s.is_thrashing or s.tool_calls >= 60],
            key=lambda s: (-s.max_same_tool_streak, -s.tool_calls),
        )[:12]
        print("\n## Flagged High-Tool / Thrashing Sessions (Top 12)\n")
        if not flagged:
            print("None detected.")
        else:
            print("| Harness | Model | Tools (Err%) | Edits/Files | Max Streak | Min | Cost | Title |")
            print("|---|---|---|---|---|---|---|---|")
            for s in flagged:
                cost = f"${s.cost_usd:.4f}" if s.cost_usd is not None else "sub"
                streak = f"{s.max_same_tool_streak} ({s.max_streak_tool})" if s.max_same_tool_streak else "0"
                title = (s.title[:48] + "...") if len(s.title) > 51 else s.title
                title = title.replace("|", "/")
                print(
                    f"| {s.harness} | {s.model} | {s.tool_calls} ({s.tool_err_pct:.0f}%) "
                    f"| {s.edit_tools}/{s.files_touched} | {streak} | {s.duration_min:.1f}m | {cost} | {title} |"
                )


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--days", type=int, default=14, help="Look back N days (0 = all time)")
    ap.add_argument("--min-steps", type=int, default=2, help="Minimum assistant steps per session")
    ap.add_argument("--repo", type=str, default=None, help="Filter sessions whose cwd contains this text")
    ap.add_argument("--model", type=str, default=None, help="Filter model name substring (case-insensitive)")
    ap.add_argument("--sessions", action="store_true", help="Include flagged thrashing/long sessions table")
    ap.add_argument("--json", action="store_true", dest="as_json", help="Emit JSON instead of markdown")
    ap.add_argument("--opencode-db", type=Path, default=DEFAULT_OPENCODE_DB)
    ap.add_argument("--codex-dir", type=Path, default=DEFAULT_CODEX_SESSIONS)
    args = ap.parse_args()

    cutoff_ms = int((time.time() - args.days * 86400) * 1000) if args.days > 0 else 0
    sessions = load_opencode_sessions(args.opencode_db, cutoff_ms) + load_codex_sessions(args.codex_dir, cutoff_ms)

    filtered = []
    for s in sessions:
        if s.steps < args.min_steps:
            continue
        if args.repo and args.repo.lower() not in (s.cwd or "").lower():
            continue
        if args.model and args.model.lower() not in s.model.lower():
            continue
        filtered.append(s)

    agg = aggregate_by_model(filtered)
    if args.as_json:
        print(json.dumps({"summary": agg, "session_count": len(filtered)}, indent=2))
    else:
        print_markdown_report(agg, filtered, args.sessions, args.days, args.min_steps, args.repo)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
