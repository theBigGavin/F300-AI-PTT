"""Summarize ONNX Runtime Chrome-trace node timings without third-party packages."""
from __future__ import annotations

from collections import defaultdict
import json
from pathlib import Path
import sys


def summarize(path: Path) -> dict:
    events = json.loads(path.read_text(encoding="utf-8"))
    nodes = [event for event in events if event.get("cat") == "Node" and "dur" in event]
    by_op: dict[str, dict] = defaultdict(lambda: {"count": 0, "totalMs": 0.0})
    top = []
    for event in nodes:
        args = event.get("args", {})
        duration_ms = event["dur"] / 1000.0
        op = args.get("op_name", "unknown")
        by_op[op]["count"] += 1
        by_op[op]["totalMs"] += duration_ms
        scheduling = args.get("thread_scheduling_stats", {}).get("main_thread", {})
        top.append({
            "name": event.get("name", "").removesuffix("_kernel_time"),
            "op": op,
            "durationMs": round(duration_ms, 3),
            "mainRunMs": scheduling.get("Run", 0) / 1000.0,
            "mainWaitMs": scheduling.get("Wait", 0) / 1000.0,
            "inputShapes": args.get("input_type_shape", []),
        })
    top.sort(key=lambda item: item["durationMs"], reverse=True)
    operations = [
        {"op": op, "count": values["count"], "totalMs": round(values["totalMs"], 3)}
        for op, values in by_op.items()
    ]
    operations.sort(key=lambda item: item["totalMs"], reverse=True)
    sessions = {
        event.get("name"): event.get("dur", 0) / 1000.0
        for event in events if event.get("cat") == "Session"
    }
    return {
        "source": path.name,
        "nodeCount": len(nodes),
        "nodeTotalMs": round(sum(event["dur"] for event in nodes) / 1000.0, 3),
        "sessions": sessions,
        "operations": operations,
        "topNodes": top[:20],
    }


def main() -> None:
    if len(sys.argv) < 2:
        raise SystemExit("Usage: summarize_ort_profile.py PROFILE.json [PROFILE.json ...]")
    for name in sys.argv[1:]:
        path = Path(name)
        result = summarize(path)
        output = path.with_name(path.stem + "-summary.json")
        output.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps(result, ensure_ascii=False, indent=2))
        print(f"SUMMARY={output}")


if __name__ == "__main__":
    main()
