"""Export only aggregate measurements and numeric timelines. No raw transcripts."""

import csv
import itertools
import json
import sqlite3
from pathlib import Path

ROOT = Path.home() / "deepseek-opencode2-benchmark/round1"
HERE = Path(__file__).resolve().parent
OUT = ROOT / "report"
ORDER = ["A1", "B1", "B2", "A2", "A3", "B3"]


def read(p):
    return json.loads(p.read_text())


def measure(label):
    p = ROOT / label
    t, e, v, config = [
        read(p / (k + ".json"))
        for k in ("telemetry", "execution", "verification", "resolved")
    ]
    assert config["limit"] == {
        "context": 200000 if label[0] == "A" else 1048576,
        "output": 32000,
    }
    assert config["model"] == "deepseek-v4.1-flash-1214"
    rows = t["timeline"]
    calls = t["calls"]
    sql = sqlite3.connect(":memory:")
    sql.execute("create table turns (j text)")
    sql.executemany("insert into turns values(?)", [(json.dumps(x),) for x in rows])
    for k in ("fresh", "cached", "cache_write", "context", "output", "reasoning"):
        (total,) = sql.execute(
            "select sum(json_extract(j,?)) from turns", ("$." + k,)
        ).fetchone()
        assert total == t[k]
    sql.close()
    assert t["tools"] == len(calls) and t["errors"] == sum(
        c["status"] == "error" for c in calls
    )
    assert all(
        x["model"] == config["model"] and x["variant"] == "high"
        for x in rows
        if x["kind"] == "assistant"
    )
    assert t["context"] == t["fresh"] + t["cached"] + t["cache_write"]
    assert len(e["requests"]) == v["http_requests"]
    assert v["cleanup"] and v["worktree_matches"]
    first = v["first_write"]
    start = (
        read(p / "start-time.json")["epoch"]
        if (p / "start-time.json").exists()
        else None
    )
    builds = read(p / "sample.json")["builds"]

    def build_time(code):
        return next(
            (
                round(x[2] / 1000 - start, 3)
                for x in builds
                if start and x[2] and x[3] == code and x[4 if code == 0 else 5]
            ),
            None,
        )

    times = [0] + [x["at"] for x in e["events"] if x["changed"]] + [e["wall"]]
    errors = [i for i, c in enumerate(calls[:-1]) if c["status"] == "error"]
    before = [
        x for x in rows if x["metered"] and (first is None or x["at_ms"] < first * 1000)
    ]
    totals = {
        k: t[k]
        for k in (
            "assistant",
            "metered",
            "fresh",
            "cached",
            "cache_write",
            "context",
            "output",
            "reasoning",
            "peak",
            "cache_ratio",
            "cost",
            "tools",
            "errors",
            "duplicate_read_ratio",
            "compactions",
            "length",
            "wait_ms",
            "tool_union_ms",
            "post_overlap",
            "retries",
        )
    }
    totals["input"] = totals.pop("context")
    totals.update(
        {
            k: v[k]
            for k in (
                "changed",
                "added",
                "deleted",
                "tests_added",
                "scope_violations",
                "first_write",
                "first_tool_ms",
                "first_successful_read_src_call_ms",
                "sql_recheck_rows",
            )
        }
    )
    totals.update(
        {
            ("errors_junit" if k == "errors" else k): value
            for k, value in v["counts"].items()
        }
    )
    length_path = p / "length-meta.json"
    durations = (
        {i: ms for i, ms, _, _ in read(length_path)} if length_path.exists() else {}
    )
    # Count assistant turns starting between observed filesystem changes.
    groups = [
        sum(a <= r["at_ms"] / 1000 < b and r["kind"] == "assistant" for r in rows)
        for a, b in itertools.pairwise(times)
    ]
    metrics = dict(
        max_turns_between_writes=max(groups, default=0),
        recorded_length_ms=sum(durations.values()) if durations else None,
        attempts=e.get("gateway_attempts"),
        stop_stage=e.get("gateway_stage_at_stop"),
        trial=label,
        limit=config["limit"]["context"],
        status=v["classification"],
        wall=round(e["wall"], 3),
        verify_s=round(v["seconds"], 3),
        http=len(e["requests"]),
        ok_http=v["http_200"],
        first_test_write=v.get("first_test_write"),
        first_failed_build=build_time(1),
        first_successful_build=build_time(0),
        first_green=v.get("first_green"),
        max_no_write=round(max(b - a for a, b in itertools.pairwise(times)), 3),
        ttft_med_ms=t["ttft_ms"][0],
        ttft_p95_ms=t["ttft_ms"][1],
        ttft_max_ms=t["ttft_ms"][2],
        first_cache=rows[0]["cached"],
        max_reasoning=max(x["reasoning"] for x in rows),
        max_projected=max(x["projected"] for x in rows),
        total_tokens=t["context"] + t["reasoning"] + t["output"],
        tokens_to_write=sum(x["context"] + x["output"] + x["reasoning"] for x in before)
        if first
        else None,
        file_count_read=len(t["files"]),
        nonzero=sum(bool(c["exit"]) for c in calls),
        exact=sum(c["same_as"] is not None for c in calls),
        next_tool_success=sum(
            calls[i + 1]["status"] == "completed" and not calls[i + 1]["exit"]
            for i in errors
        ),
        errors_with_next=len(errors),
        **{
            k: sum(c[k] for c in calls)
            for k in ("cut", "denied", "permission", "bounded")
        },
        **totals,
    )
    timeline = [
        {
            k: x[k]
            for k in (
                "seq",
                "kind",
                "at_ms",
                "ttft_ms",
                "metered",
                "context",
                "projected",
                "output",
                "reasoning",
                "finish",
            )
        }
        for x in rows
    ]
    return {
        "metrics": metrics,
        "timeline": timeline,
        "tools": t["tool_counts"],
        "calls": calls,
        "length_ms": durations,
        "request_statuses": [r["status"] for r in e["requests"]],
        "checkpoints": [x["at"] for x in e["events"] if x["checkpoint"]],
        "reads": t["files"],
        "events": [round(x, 3) for x in times[1:-1]],
        "failure": e.get("gateway_failure"),
    }


def export():
    OUT.mkdir(exist_ok=True)
    data = [measure(k) for k in ORDER if (ROOT / k / "verification.json").exists()]
    with (OUT / "metrics.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=data[0]["metrics"].keys())
        writer.writeheader()
        writer.writerows(r["metrics"] for r in data)
    raw = json.dumps(data, ensure_ascii=False, allow_nan=False)
    (OUT / "round1.json").write_text(raw)
    (OUT / "dashboard.html").write_text(
        (HERE / "dashboard.html.in")
        .read_text()
        .replace("__DATA__", raw.replace("<", "\\u003c"))
    )
    print("Exported", len(data), "trials", OUT)


if __name__ == "__main__":
    export()
