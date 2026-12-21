"""Aggregate P3 router, pre-encoder fallback and real-sensor thermal evidence."""

from __future__ import annotations

import collections
import csv
import json
import math
import statistics
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVAL = ROOT / "verification/tts-eval-2026-12-21"
ROUTER = EVAL / "p3-router"
INTEGRATION = EVAL / "p3-integration"


def load(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))


def percentile(sorted_values: list[float], fraction: float) -> float:
    index = min(len(sorted_values) - 1, max(0, int(math.ceil(fraction * len(sorted_values)) - 1)))
    return sorted_values[index]


def distribution(values: list[float]) -> dict:
    ordered = sorted(values)
    return {
        "count": len(ordered),
        "min": ordered[0],
        "p50": percentile(ordered, 0.5),
        "p90": percentile(ordered, 0.9),
        "p95": percentile(ordered, 0.95),
        "p99": percentile(ordered, 0.99),
        "max": ordered[-1],
        "mean": statistics.fmean(ordered),
    }


def thermal_summary(result: dict) -> dict:
    diagnostics = result.get("finalDiagnostics") or {}
    trace = diagnostics.get("thermalTrace") or []
    raw_cpu = [row[1] for row in trace]
    raw_gpu = [row[2] for row in trace if row[2] is not None]
    filtered = [row[4] for row in trace if row[4] is not None]
    raw_steps = [abs(raw_cpu[i + 1] - raw_cpu[i]) for i in range(len(raw_cpu) - 1)]
    filtered_steps = [abs(filtered[i + 1] - filtered[i]) for i in range(len(filtered) - 1)]
    entries = result.get("entries") or []
    return {
        "governorLevelsAtReplyCompletion": dict(collections.Counter(e.get("governorLevel") for e in entries)),
        "samples": diagnostics.get("thermalSamples", 0),
        "sampleIntervalMs": diagnostics.get("thermalSampleIntervalMs"),
        "traceRows": len(trace),
        "traceColumns": diagnostics.get("thermalTraceColumns"),
        "rawCpuC": distribution(raw_cpu) if raw_cpu else None,
        "filteredCpuC": distribution(filtered) if filtered else None,
        "rawGpuC": distribution(raw_gpu) if raw_gpu else None,
        "rawBatteryC": sorted(set(row[3] for row in trace)),
        "coolingStates": sorted(set(row[5] for row in trace)),
        "rawAdjacentAbsDeltaMaxC": max(raw_steps) if raw_steps else None,
        "filteredAdjacentAbsDeltaMaxC": max(filtered_steps) if filtered_steps else None,
        "transitions": diagnostics.get("governorTransitions") or [],
        "diagnosticsSummary": {
            key: diagnostics.get(key)
            for key in (
                "governorLevel",
                "cpuRawMinC",
                "cpuRawMaxC",
                "cpuFilteredMinC",
                "cpuFilteredMaxC",
                "gpuRawMaxC",
                "coolingState",
            )
        },
    }


def soak_summary(result: dict) -> dict:
    entries = result.get("entries") or []
    statuses = collections.Counter()
    reasons = collections.Counter()
    routes = collections.Counter()
    fallback_completed = collections.Counter()
    seamless_abort_fallbacks = 0
    admission_fallbacks = collections.Counter()
    frames_by_id: dict[str, list[int]] = collections.defaultdict(list)
    raw_rms_by_mode: dict[str, list[float]] = collections.defaultdict(list)
    fallback_rms: list[float] = []
    nonzero_underruns = []
    for entry in entries:
        outcomes = entry.get("outcomes") or []
        for outcome in outcomes:
            status = outcome.get("status")
            reason = outcome.get("reason", "")
            statuses[status] += 1
            reasons[reason.split(":", 1)[0]] += 1
            metrics = outcome.get("metrics") or {}
            if status == "FALLBACK_COMPLETED":
                fallback_completed[reason.split(":", 1)[0]] += 1
                if reason == "thermal_critical" and metrics:
                    seamless_abort_fallbacks += 1
                elif reason in ("thermal_critical", "thermal_hot"):
                    admission_fallbacks[reason] += 1
            if status == "COMPLETED":
                mode = metrics.get("effectiveMode")
                routes[f"effectiveMode={mode},chunksDelivered={metrics.get('chunksDelivered')}"] += 1
                frames_by_id[entry["id"]].append(metrics.get("frames"))
        if entry.get("finalUnderruns") not in (0, None):
            nonzero_underruns.append({"seq": entry.get("seq"), "id": entry.get("id"), "underruns": entry.get("finalUnderruns")})
        if entry.get("rms") is not None:
            first = (outcomes[0].get("metrics") or {}) if outcomes else {}
            if outcomes and outcomes[0].get("status") == "COMPLETED":
                raw_rms_by_mode[f"effectiveMode={first.get('effectiveMode')}"].append(entry["rms"])
            elif outcomes and outcomes[0].get("status") == "FALLBACK_COMPLETED":
                fallback_rms.append(entry["rms"])
    return {
        "replies": len(entries),
        "completedCount": result.get("completedCount"),
        "wallMs": result.get("totalWallMs", result.get("elapsedWallMs")),
        "allFinished": result.get("allFinished"),
        "allZeroUnderruns": result.get("allZeroUnderruns"),
        "checks": result.get("checks"),
        "utteranceStatuses": dict(statuses),
        "utteranceReasonPrefixes": dict(reasons),
        "fallbackCompletedByReason": dict(fallback_completed),
        "seamlessThermalAbortFallbacks": seamless_abort_fallbacks,
        "admissionThermalFallbacks": dict(admission_fallbacks),
        "candidateRoutes": dict(routes),
        "candidateRawReplyRmsByRoute": {
            mode: {
                "count": len(values),
                "min": min(values),
                "median": statistics.median(values),
                "max": max(values),
            }
            for mode, values in raw_rms_by_mode.items()
        },
        "fallbackReplyRms": {
            "count": len(fallback_rms),
            "min": min(fallback_rms) if fallback_rms else None,
            "max": max(fallback_rms) if fallback_rms else None,
        },
        "framesByUtterance": {key: {"min": min(value), "max": max(value), "count": len(value)} for key, value in frames_by_id.items()},
        "nonzeroUnderruns": nonzero_underruns,
        "thermal": thermal_summary(result),
    }


def routing_summary(result: dict) -> dict:
    captures = []
    for capture in result.get("captures") or []:
        outcome = capture.get("outcome") or {}
        metrics = capture.get("metrics") or {}
        captures.append({
            "id": capture.get("id"),
            "status": outcome.get("status"),
            "reason": outcome.get("reason"),
            "elapsedMs": outcome.get("elapsedMs"),
            "effectiveMode": metrics.get("effectiveMode"),
            "frames": metrics.get("frames"),
            "gain": metrics.get("gain"),
            "chunksDecoded": metrics.get("chunksDecoded"),
            "chunksDelivered": metrics.get("chunksDelivered"),
            "encoderMs": metrics.get("encoderMs"),
            "decoderMs": metrics.get("decoderMs"),
            "rawChunks": capture.get("rawChunks"),
            "floatChunks": capture.get("floatChunks"),
            "rawSamples": capture.get("rawSamples"),
            "rawRms": capture.get("rawRms"),
            "rawArrivalMs": capture.get("rawArrivalMs"),
        })
    date_playback = result.get("datePlayback") or {}
    return {
        "checksPassed": sum(1 for check in result.get("checks", []) if check.get("passed")),
        "checksTotal": len(result.get("checks", [])),
        "checks": result.get("checks"),
        "preload": result.get("preload"),
        "captures": captures,
        "datePlayback": {
            key: date_playback.get(key)
            for key in ("outcome", "firstAudioAtMs", "finishedAtMs", "finalUnderruns", "rawChunks", "rawSamples", "rms", "peak")
        },
        "digitsTiming": result.get("digitsTiming"),
    }


def external_stress_summary(path: Path) -> dict | None:
    if not path.is_file():
        return None
    raw = []
    gpu = []
    frequencies = set()
    cooling = set()
    with path.open(encoding="utf-8", newline="") as stream:
        for row in csv.reader(stream):
            if len(row) == 8 and row[0].isdigit():
                raw.append(int(row[1]) / 1000.0)
                gpu.append(int(row[2]) / 1000.0)
                frequencies.add(int(row[6]))
                cooling.add(int(row[7]))
    filtered = []
    ewma = None
    for sample in raw:
        if ewma is None:
            ewma = sample
        else:
            ewma += (0.25 if sample > ewma else 0.08) * (sample - ewma)
        filtered.append(ewma)
    return {
        "description": "external device-side 0.5 s raw sysfs trace during sustained four-worker yes stress",
        "rawCpuC": distribution(raw),
        "replayedFilteredCpuC": distribution(filtered),
        "rawGpuC": distribution(gpu),
        "frequenciesHz": sorted(frequencies),
        "coolingStates": sorted(cooling),
        "filteredSamplesAtOrAbove": {
            str(level): sum(1 for sample in filtered if sample >= level)
            for level in (49.9, 50.0, 50.5, 50.9, 51.0)
        },
    }


def main() -> None:
    model = load(ROUTER / "frame-router-model.json")
    summary = {
        "schema": "f300.piper-streaming-p3-summary/1",
        "productionDefaultMode": "OFF",
        "promotion": False,
        "frameRouter": {
            "calibrationRows": model["calibrationRows"],
            "calibrationRuns": model["calibrationRuns"],
            "validatedMaxFrames": model["validatedMaxFrames"],
            "preEncoderGuardFrames": model["preEncoderGuardFrames"],
            "ridgeAlpha": model["ridgeAlpha"],
            "trainMetrics": model["trainMetrics"],
            "fiveFoldCrossValidation": model["fiveFoldCrossValidation"],
            "sourceTransfer": model["sourceTransfer"],
        },
        "routingFinal": routing_summary(load(INTEGRATION / "routing-final/result.json")),
    }
    calibration = INTEGRATION / "calibration-r4/result.json"
    if calibration.is_file():
        summary["thermalCalibrationSoakR4"] = soak_summary(load(calibration))
    stress = INTEGRATION / "stress-probe-final5-r1-result.json"
    if stress.is_file():
        stress_result = load(stress)
        stress_diagnostics = stress_result.get("finalDiagnostics") or {}
        stress_transitions = stress_diagnostics.get("governorTransitions") or []
        reached_set = set()
        for transition in stress_transitions:
            for key in ("from", "to"):
                level = transition.get(key)
                if level:
                    reached_set.add(level)
        reached = [level for level in ("NORMAL", "WARM", "HOT", "CRITICAL") if level in reached_set]
        summary["thermalRealStressProbe"] = {
            "iterations": len(stress_result.get("entries") or []),
            "levelsObserved": stress_result.get("levelsObserved"),
            "levelsReachedIncludingTransitions": reached,
            "fallbackThermalHotCount": stress_result.get("fallbackThermalHotCount"),
            "fallbackThermalCriticalCount": stress_result.get("fallbackThermalCriticalCount"),
            "abortedCandidateThermalCriticalCount": stress_result.get("abortedCandidateThermalCriticalCount"),
            "cancelledThermalCriticalCount": stress_result.get("cancelledThermalCriticalCount"),
            "entries": [
                {
                    "seq": e.get("seq"),
                    "atMs": e.get("atMs"),
                    "outcome": e.get("outcome"),
                    "levelBefore": e.get("levelBefore"),
                    "levelAfter": e.get("levelAfter"),
                    "cpuFilteredAfter": e.get("cpuFilteredAfter"),
                    "cpuRawAfter": e.get("cpuRawAfter"),
                    "gpuRawAfter": e.get("gpuRawAfter"),
                    "coolingState": e.get("coolingState"),
                    "status": (e.get("lastOutcome") or {}).get("status"),
                    "reason": (e.get("lastOutcome") or {}).get("reason"),
                }
                for e in stress_result.get("entries") or []
            ],
            "thermal": thermal_summary(stress_result),
        }
    summary["thermalSustainedStressExternal"] = external_stress_summary(INTEGRATION / "thermal-sustained-stress-external.csv")
    rejected_normal = INTEGRATION / "normal-lowthreshold-r8-rejected/result.json"
    if rejected_normal.is_file():
        summary["rejectedNormalLowThresholdR8"] = soak_summary(load(rejected_normal))
    rejected_mid = INTEGRATION / "normal-final2-r8-one-critical/result.json"
    if rejected_mid.is_file():
        summary["rejectedNormalMidThresholdR8"] = soak_summary(load(rejected_mid))
    rejected_third = INTEGRATION / "normal-final3-r8-hotstart-critical/result.json"
    if rejected_third.is_file():
        summary["rejectedNormalThirdLadderR8"] = soak_summary(load(rejected_third))
    rejected_stress = INTEGRATION / "stress-probe-lowthreshold-r1-rejected.json"
    if rejected_stress.is_file():
        item = load(rejected_stress)
        summary["rejectedLowThresholdStressProbe"] = {
            "levelsObserved": item.get("levelsObserved"),
            "fallbackThermalHotCount": item.get("fallbackThermalHotCount"),
            "cancelledThermalCriticalCount": item.get("cancelledThermalCriticalCount"),
            "transitions": (item.get("finalDiagnostics") or {}).get("governorTransitions"),
        }
    normal = INTEGRATION / "normal-r8-final/result.json"
    if normal.is_file():
        summary["thermalNormalFinalR8"] = soak_summary(load(normal))
    out = INTEGRATION / "summary.json"
    out.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {out}")
    print("routing", summary["routingFinal"]["checksPassed"], "/", summary["routingFinal"]["checksTotal"])
    for key in ("thermalCalibrationSoakR4", "rejectedNormalLowThresholdR8", "rejectedNormalMidThresholdR8", "rejectedNormalThirdLadderR8", "thermalNormalFinalR8"):
        if key in summary:
            item = summary[key]
            print(key, "replies", item["replies"], "finished", item["allFinished"], "zeroUnderruns", item["allZeroUnderruns"], "levels", item["thermal"]["governorLevelsAtReplyCompletion"])
            print("  statuses", item["utteranceStatuses"], "fallbackReasons", item["fallbackCompletedByReason"], "seamlessAborts", item["seamlessThermalAbortFallbacks"], "admissionFallbacks", item["admissionThermalFallbacks"], "routes", item["candidateRoutes"])
    if "thermalRealStressProbe" in summary:
        item = summary["thermalRealStressProbe"]
        print("stress levels", item["levelsObserved"], "reached", item["levelsReachedIncludingTransitions"], "hotFallback", item["fallbackThermalHotCount"], "criticalFallback", item.get("fallbackThermalCriticalCount"), "candidateAborts", item.get("abortedCandidateThermalCriticalCount"), "criticalCancelled", item["cancelledThermalCriticalCount"], "transitions", [(t["from"], t["to"], round(t["cpuC"], 3)) for t in item["thermal"]["transitions"]])
    if summary.get("thermalSustainedStressExternal"):
        item = summary["thermalSustainedStressExternal"]
        print("external sustained stress raw", item["rawCpuC"]["min"], item["rawCpuC"]["max"], "filtered", item["replayedFilteredCpuC"]["min"], item["replayedFilteredCpuC"]["max"])


if __name__ == "__main__":
    main()
