#!/usr/bin/env python3
"""Summarize the F300 Matcha application pipeline A/B regression."""

import argparse
import json
import re
from pathlib import Path

NATIVE_HEAP = re.compile(r"^\s+Native Heap\s+(\d+)", re.MULTILINE)
TOTAL_PSS = re.compile(r"^\s+TOTAL\s+(\d+)", re.MULTILINE)


def memory(path: str | None) -> dict | None:
    if path is None:
        return None
    text = Path(path).read_text(encoding="utf-8", errors="replace")
    native = [int(value) for value in NATIVE_HEAP.findall(text)]
    total = [int(value) for value in TOTAL_PSS.findall(text)]
    if not native or not total:
        raise ValueError(f"No memory samples found in {path}")
    return {
        "samples": min(len(native), len(total)),
        "peakNativeHeapPssKiB": max(native),
        "peakTotalPssKiB": max(total),
        "finalNativeHeapPssKiB": native[-1],
        "finalTotalPssKiB": total[-1],
    }


def pipeline(path: str, mem_path: str | None) -> dict:
    report = json.loads(Path(path).read_text(encoding="utf-8"))
    mixed = report["mixed"]
    return {
        "report": path,
        "firstAudioMs": mixed["firstAudioMs"],
        "totalMs": mixed["totalMs"],
        "chunkCount": mixed["chunkCount"],
        "underrunCount": mixed["underrunCount"],
        "synthesisMs": [chunk["synthesisMs"] for chunk in mixed["chunks"]],
        "synthesizedMs": [chunk["synthesizedMs"] for chunk in mixed["chunks"]],
        "memory": memory(mem_path),
    }


def reduction(before: float, after: float) -> float:
    return (before - after) * 100.0 / before


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("baseline")
    parser.add_argument("candidate")
    parser.add_argument("--baseline-mem")
    parser.add_argument("--candidate-mem")
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    baseline = pipeline(args.baseline, args.baseline_mem)
    candidate = pipeline(args.candidate, args.candidate_mem)
    if baseline["chunkCount"] != candidate["chunkCount"]:
        raise ValueError("Chunk counts differ")
    result = {
        "baseline": baseline,
        "candidate": candidate,
        "firstAudioReductionPercent": reduction(baseline["firstAudioMs"], candidate["firstAudioMs"]),
        "totalReductionPercent": reduction(baseline["totalMs"], candidate["totalMs"]),
        "synthesisReductionPercent": [
            reduction(before, after)
            for before, after in zip(baseline["synthesisMs"], candidate["synthesisMs"])
        ],
    }
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
