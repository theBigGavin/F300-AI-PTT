#!/usr/bin/env python3
"""Compare deterministic Matcha stage-profiler reports and emit JSON."""

import argparse
import json
import statistics
from pathlib import Path

STAGES = ("acousticMs", "vocoderMs", "transposeMs", "istftMs")
IDENTITY = ("ortVersion", "acousticModel", "provider", "threads", "speed", "noiseScale", "melFrames")


def load(path: str) -> dict:
    with open(path, encoding="utf-8") as source:
        return json.load(source)


def medians(report: dict) -> dict:
    return {stage: statistics.median(report[stage]) for stage in STAGES}


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("baseline")
    parser.add_argument("candidate")
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    baseline = load(args.baseline)
    candidate = load(args.candidate)
    for key in IDENTITY:
        if baseline[key] != candidate[key]:
            raise ValueError(f"Input mismatch for {key}: {baseline[key]!r} != {candidate[key]!r}")
    if baseline["waveformSamples"] != candidate["waveformSamples"]:
        raise ValueError("Waveform sample counts differ")
    hashes_match = baseline["waveformHashes"] == candidate["waveformHashes"]

    baseline_medians = medians(baseline)
    candidate_medians = medians(candidate)
    baseline_sum = sum(baseline_medians.values())
    candidate_sum = sum(candidate_medians.values())
    result = {
        "baseline": args.baseline,
        "candidate": args.candidate,
        "identity": {key: baseline[key] for key in IDENTITY},
        "waveformHashesMatch": hashes_match,
        "waveformSamples": candidate["waveformSamples"],
        "baselineMediansMs": baseline_medians,
        "candidateMediansMs": candidate_medians,
        "stageReductionPercent": {
            stage: (baseline_medians[stage] - candidate_medians[stage]) * 100.0 / baseline_medians[stage]
            for stage in STAGES
            if baseline_medians[stage]
        },
        "medianStageSumMs": {"baseline": baseline_sum, "candidate": candidate_sum},
        "medianStageSumReductionPercent": (baseline_sum - candidate_sum) * 100.0 / baseline_sum,
    }
    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if not hashes_match:
        raise SystemExit("Waveform hashes differ; candidate must not be integrated")


if __name__ == "__main__":
    main()
