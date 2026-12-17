"""Metadata only. No assistant content, shell commands or tool payloads in reports."""

import json
import math
import re
import sqlite3
from collections import Counter
from statistics import median

from prepare import DB, ROOT, SID, digest, require


def collect(path, sid):
    db = sqlite3.connect(path.as_uri() + "?mode=ro", uri=True)
    db.execute("BEGIN")
    start = db.execute(
        """select min(json_extract(data,'$.time.created'))
                       from session_message where session_id=?""",
        (sid,),
    ).fetchone()[0]
    timeline, calls, intervals = [], [], []
    seen, lines, files = {}, set(), Counter()
    prior = None
    matched = after = 0
    estimates = Counter()
    query = """select seq,type,json_extract(data,'$.time'),json_extract(data,'$.tokens'),
               json_extract(data,'$.model.id'),json_extract(data,'$.model.variant'),
               json_extract(data,'$.finish'),json_extract(data,'$.cost')
               from session_message where session_id=? and type in ('assistant','compaction')
               order by seq"""
    for seq, kind, clock, usage, model, variant, finish, cost in db.execute(
        query, (sid,)
    ):
        t = json.loads(clock)
        x = json.loads(usage or "{}")
        cache = x.get("cache", {})
        ttft = t["firstToken"] - t["created"] if t.get("firstToken") else None
        row = {
            "seq": seq,
            "kind": kind,
            "at_ms": t["created"] - start,
            "model": model,
            "variant": variant,
            "ttft_ms": ttft,
            "metered": bool(x),
            "finish": finish,
            "cost": cost,
            "fresh": x.get("input", 0),
            "cached": cache.get("read", 0),
            "cache_write": cache.get("write", 0),
            "output": x.get("output", 0),
            "reasoning": x.get("reasoning", 0),
        }
        row["context"] = row["fresh"] + row["cached"] + row["cache_write"]
        if kind == "compaction":
            prior = lines.copy()
        timeline.append(row)
        for (raw,) in db.execute(
            """select p.data from session_part p join session_message m
                              on m.id=p.message_id and m.session_id=p.session_id
                              where m.session_id=? and m.seq=? and p.type='tool' order by ordinal""",
            (sid, seq),
        ):
            tool = json.loads(raw)
            name, state, clock = tool["name"], tool["state"], tool["time"]
            inp = state.get("input") or {}
            fp = digest(json.dumps([name, inp], sort_keys=True).encode())
            path = inp.get("path") if name == "read" else None
            if path:
                files[digest(path.encode())] += 1
            out = []
            for part in state.get("content") or []:
                if part["type"] == "text":
                    out.append(part["text"])
                    estimates[seq] += (
                        len(part["text"].encode("utf-16-le")) // 2 + 2
                    ) // 4
            body = "\n".join(out)
            for line in body.splitlines():
                line = re.sub(r"^\s*\d+:\s*", "", line).strip()
                if len(line) < 40 or line.startswith(
                    (
                        "Read file ",
                        "Cut,",
                        "ctx_search(",
                        "[Output truncated",
                        "import ",
                        "package ",
                    )
                ):
                    continue
                key = digest(line.encode())
                lines.add(key)
                if prior is not None:
                    after += len(line.encode())
                    matched += len(line.encode()) * (key in prior)
            if clock.get("ran") and clock.get("completed"):
                intervals.append((clock["ran"], clock["completed"]))
            error = str(state.get("error", "")).lower()
            code = (state.get("metadata") or {}).get("exit")
            if name == "ctx_execute" and (match := re.match(r"exit (-?\d+) ·", body)):
                code = int(match[1])
            calls.append(
                {
                    "seq": seq,
                    "tool": name,
                    "status": state["status"],
                    "at_ms": clock["created"] - start,
                    "same_as": seen.get(fp),
                    "exit": code,
                    "cut": bool(re.search(r"Cut, [\d,]+ B", body)),
                    "denied": "one-read limit" in error,
                    "permission": "permission" in error,
                    "bounded": bool(path and ("limit" in inp or "offset" in inp)),
                    "source_read": bool(
                        path
                        and "/src/" in path
                        and body
                        and state["status"] == "completed"
                    ),
                }
            )
            seen[fp] = len(calls)
        row["projected"] = (
            row["context"] + row["output"] + row["reasoning"] + estimates[seq]
        )
    totals = {
        key: sum(r[key] for r in timeline)
        for key in ("fresh", "cached", "cache_write", "output", "reasoning", "context")
    }
    # Independent SQL sums over the same consistent read snapshot.
    for key, field in zip(
        list(totals)[:5], ("input", "cache.read", "cache.write", "output", "reasoning")
    ):
        count = db.execute(
            """select sum(json_extract(data,?)) from session_message
                            where session_id=? and type in ('assistant','compaction')""",
            ("$.tokens." + field, sid),
        ).fetchone()[0]
        require((count or 0) == totals[key], key)
    db.close()
    end = duration = 0
    for a, b in sorted(intervals):
        duration += max(0, b - max(end, a))
        end = max(end, b)
    bots = [r for r in timeline if r["kind"] == "assistant"]
    tt = sorted(r["ttft_ms"] for r in bots if r["ttft_ms"] is not None)
    reads = sum(files.values())
    return dict(
        **totals,
        assistant=len(bots),
        metered=sum(r["metered"] for r in bots),
        compactions=len(timeline) - len(bots),
        length=sum(r["finish"] == "length" for r in bots),
        tools=len(calls),
        errors=sum(c["status"] == "error" for c in calls),
        tool_counts=Counter(c["tool"] for c in calls),
        tool_union_ms=duration,
        peak=max((r["context"] for r in bots), default=None),
        cost=sum(r["cost"] or 0 for r in timeline),
        http_requests=None,
        retries=None,
        ttft_ms=[median(tt), tt[math.ceil(0.95 * len(tt)) - 1], max(tt)]
        if tt
        else None,
        wait_ms=sum(tt),
        cache_ratio=totals["cached"] / totals["context"] if totals["context"] else None,
        duplicate_read_ratio=1 - len(files) / reads if reads else None,
        post_overlap=matched / after if after else None,
        files=files,
        timeline=timeline,
        calls=calls,
    )


if __name__ == "__main__":
    data = collect(DB, SID)
    print({k: v for k, v in data.items() if k not in ("files", "calls", "timeline")})
    require(
        [
            data[k]
            for k in (
                "assistant",
                "metered",
                "context",
                "tools",
                "errors",
                "compactions",
            )
        ]
        == [75, 74, 6069025, 251, 7, 1],
        "W1 replay mismatch",
    )
    require(sum(c["bounded"] for c in data["calls"]) == 37, "Read count")
    (ROOT / "historical-replay.json").write_text(json.dumps(data))
