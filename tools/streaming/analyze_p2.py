#!/usr/bin/env python3
"""Aggregate P2a/P2b device evidence, host ASR proxies and DNSMOS proxy scores."""

from __future__ import annotations

import argparse
import csv
import json
import math
import re
import statistics
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import summarize_piper_eval as spe  # noqa: E402


def stats(values):
    clean = [float(v) for v in values if v is not None and isinstance(v, (int, float)) and math.isfinite(float(v))]
    if not clean:
        return None
    ordered = sorted(clean)
    return {
        "count": len(ordered),
        "min": round(ordered[0], 6),
        "median": round(statistics.median(ordered), 6),
        "mean": round(statistics.fmean(ordered), 6),
        "p90": round(ordered[int(round(0.9 * (len(ordered) - 1)))], 6),
        "max": round(ordered[-1], 6),
    }


def read_result(directory: Path):
    return json.loads((directory / "result.json").read_text(encoding="utf-8"))


def outcome_rows(entries):
    completed, fallback, other = [], [], []
    for entry in entries:
        for index, detail in enumerate(entry.get("outcomeDetails", [])):
            row = {"id": entry["id"], "rep": entry["rep"], "utterance": index}
            row.update(detail)
            status = detail.get("status")
            if status == "COMPLETED":
                completed.append(row)
            elif status == "FALLBACK_COMPLETED":
                fallback.append(row)
            else:
                other.append(row)
    return completed, fallback, other


def summarize_seams(directory: Path, data):
    checks = data.get("checks", [])
    return {
        "directory": directory.name,
        "passed": sum(1 for check in checks if check.get("passed")),
        "failed": sum(1 for check in checks if not check.get("passed")),
        "checks": checks,
        "playStreamStorm": data.get("playStreamStorm"),
        "playReferenceStorm": data.get("playReferenceStorm"),
        "playMixed": data.get("playMixed"),
        "playFallbackNativeInit": data.get("playFallbackNativeInit"),
        "cancelPlayback": data.get("cancelPlayback"),
        "thermalCritical": data.get("thermalCritical"),
        "restoredDiagnostics": data.get("restoredDiagnostics"),
    }


def summarize_capture(directory: Path, data):
    entries = data.get("entries", [])
    completed, fallback, other = outcome_rows(entries)
    by_case = {}
    for entry in entries:
        case = by_case.setdefault(entry["id"], {"entries": 0, "completedUtterances": 0, "fallbackUtterances": 0,
                                                 "frames": [], "chunks": [], "rms": [], "gain": [], "nativeRtf": [],
                                                 "elapsedMs": [], "elapsedRtf": []})
        case["entries"] += 1
        case["elapsedMs"].append(entry.get("elapsedMs"))
        case["elapsedRtf"].append(entry.get("elapsedRtf"))
        for detail in entry.get("outcomeDetails", []):
            if detail.get("status") == "COMPLETED":
                case["completedUtterances"] += 1
                for key, target in (("frames", "frames"), ("chunksDecoded", "chunks"),
                                    ("rms", "rms"), ("gain", "gain"), ("nativeRtf", "nativeRtf")):
                    if detail.get(key) is not None:
                        case[target].append(detail[key])
            elif detail.get("status") == "FALLBACK_COMPLETED":
                case["fallbackUtterances"] += 1
                if detail.get("frames") is not None:
                    case["frames"].append(detail["frames"])
    for case in by_case.values():
        for key in ("frames", "chunks", "rms", "gain", "nativeRtf", "elapsedMs", "elapsedRtf"):
            values = case[key]
            case[key] = {"values": values, **({"stats": stats(values)} if stats(values) else {})}
    single = [row for row in completed if row.get("chunksDecoded") == 1]
    multi = [row for row in completed if (row.get("chunksDecoded") or 0) >= 2]

    def group(rows):
        return {
            "utterances": len(rows),
            "frames": stats(row.get("frames") for row in rows),
            "rms": stats(row.get("rms") for row in rows),
            "peak": stats(row.get("peak") for row in rows),
            "gain": stats(row.get("gain") for row in rows),
            "encoderMs": stats(row.get("encoderMs") for row in rows),
            "decoderMs": stats(row.get("decoderMs") for row in rows),
            "totalMs": stats(row.get("totalMs") for row in rows),
            "firstPcmAtMs": stats(row.get("firstPcmAtMs") for row in rows),
            "nativeRtf": stats(row.get("nativeRtf") for row in rows),
            "rmsByCase": {case: [round(row["rms"], 6) for row in rows if row["id"] == case and row.get("rms") is not None]
                          for case in sorted({row["id"] for row in rows})},
        }

    return {
        "directory": directory.name,
        "suite": data.get("suite"),
        "mode": data.get("mode"),
        "modeName": data.get("modeName"),
        "reps": data.get("reps"),
        "preload": data.get("preload"),
        "captureWallMs": data.get("captureWallMs"),
        "entries": len(entries),
        "sources": {source: sum(1 for entry in entries if entry.get("source") == source)
                    for source in sorted({entry.get("source") for entry in entries})},
        "utteranceStatuses": {
            "completed": len(completed),
            "fallbackCompleted": len(fallback),
            "other": len(other),
        },
        "candidate": {
            "all": group(completed),
            "singleChunk": group(single),
            "multiChunk": group(multi),
        },
        "fallbackUtterances": fallback,
        "otherUtterances": other,
        "entryElapsedRtf": stats(entry.get("elapsedRtf") for entry in entries),
        "byCase": by_case,
    }


def summarize_baseline(directory: Path, data):
    entries = data.get("entries", [])
    rms = [entry.get("rms") for entry in entries]
    elapsed_rtf = []
    for entry in entries:
        if entry.get("samples"):
            elapsed_rtf.append(entry["elapsedMs"] / (entry["samples"] / 16.0))
    return {
        "directory": directory.name,
        "suite": data.get("suite"),
        "mode": data.get("mode"),
        "modeName": data.get("modeName"),
        "reps": data.get("reps"),
        "entries": len(entries),
        "samples": stats(entry.get("samples") for entry in entries),
        "rms": stats(rms),
        "peak": stats(entry.get("peak") for entry in entries),
        "elapsedMs": stats(entry.get("elapsedMs") for entry in entries),
        "elapsedRtf": stats(elapsed_rtf),
        "byCase": {
            case: {
                "entries": sum(1 for entry in entries if entry["id"] == case),
                "rms": stats(entry.get("rms") for entry in entries if entry["id"] == case),
                "elapsedMs": stats(entry.get("elapsedMs") for entry in entries if entry["id"] == case),
            }
            for case in sorted({entry["id"] for entry in entries})
        },
    }


def summarize_soak(directory: Path, data):
    entries = data.get("entries", [])
    completed, fallback, other = outcome_rows(entries)
    cpu = [(entry.get("seq"), entry.get("id"), entry.get("cpuC")) for entry in entries if entry.get("cpuC") is not None]
    battery = [entry.get("batteryC") for entry in entries if entry.get("batteryC") is not None]
    governor = {}
    for entry in entries:
        key = entry.get("governorLevel")
        governor[key] = governor.get(key, 0) + 1
    timings = [timing for entry in entries for timing in entry.get("timings", [])]
    nonzero = [{"seq": entry.get("seq"), "id": entry.get("id"), "rep": entry.get("rep"),
                "finalUnderruns": entry.get("finalUnderruns")}
               for entry in entries if entry.get("finalUnderruns") != 0]
    candidate_rtf = [row.get("nativeRtf") for row in completed if row.get("nativeRtf") is not None]
    rtf_by_case = {}
    for row in completed:
        rtf_by_case.setdefault(row["id"], []).append(row["nativeRtf"])
    by_case = {}
    for entry in entries:
        case = by_case.setdefault(entry["id"], {"entries": 0, "firstAudioAtMs": [], "finishedAtMs": [],
                                                 "finalUnderruns": [], "rawPcm16": 0, "fallbackUtterances": 0})
        case["entries"] += 1
        case["firstAudioAtMs"].append(entry.get("firstAudioAtMs"))
        case["finishedAtMs"].append(entry.get("finishedAtMs"))
        case["finalUnderruns"].append(entry.get("finalUnderruns"))
        if entry.get("rawPcm16"):
            case["rawPcm16"] += 1
        case["fallbackUtterances"] += entry.get("fallbackUtterances", 0)
    for case in by_case.values():
        for key in ("firstAudioAtMs", "finishedAtMs", "finalUnderruns"):
            case[key] = stats(case[key])
    max_cpu = max(cpu, key=lambda item: item[2]) if cpu else None
    return {
        "directory": directory.name,
        "mode": data.get("mode"),
        "reps": data.get("reps"),
        "utterancesPlanned": data.get("utterancesPlanned"),
        "entriesCaptured": len(entries),
        "totalWallMs": data.get("totalWallMs"),
        "preload": data.get("preload"),
        "allFinished": data.get("allFinished"),
        "allZeroUnderruns": data.get("allZeroUnderruns"),
        "candidate": {
            "completedUtterances": len(completed),
            "singleChunk": sum(1 for row in completed if row.get("chunksDecoded") == 1),
            "multiChunk": sum(1 for row in completed if (row.get("chunksDecoded") or 0) >= 2),
            "nativeRtf": stats(candidate_rtf),
            "rtfAtMost1": sum(1 for value in candidate_rtf if value <= 1.0),
            "rtfAtMost1_05": sum(1 for value in candidate_rtf if value <= 1.05),
            "rtfByCase": {key: stats(values) for key, values in sorted(rtf_by_case.items())},
            "rms": stats(row.get("rms") for row in completed),
            "gain": stats(row.get("gain") for row in completed),
            "singleChunkRms": stats(row.get("rms") for row in completed if row.get("chunksDecoded") == 1),
            "multiChunkRms": stats(row.get("rms") for row in completed if (row.get("chunksDecoded") or 0) >= 2),
            "encoderMs": stats(row.get("encoderMs") for row in completed),
            "decoderMs": stats(row.get("decoderMs") for row in completed),
            "totalMs": stats(row.get("totalMs") for row in completed),
            "firstPcmAtMs": stats(row.get("firstPcmAtMs") for row in completed),
        },
        "fallbackUtterances": len(fallback),
        "fallbackReasons": {
            reason: sum(1 for row in fallback if row.get("reason") == reason)
            for reason in sorted({row.get("reason") for row in fallback})
        },
        "otherUtterances": other,
        "audioTrack": {
            "finalUnderrunValues": stats(entry.get("finalUnderruns") for entry in entries),
            "zeroUnderrunReplies": sum(1 for entry in entries if entry.get("finalUnderruns") == 0),
            "nonzero": nonzero,
            "timingChunks": len(timings),
            "timingUnderrunBefore": stats(timing.get("underrunsBeforeWrite") for timing in timings),
            "timingUnderrunAfter": stats(timing.get("underrunsAfterWrite") for timing in timings),
            "starvedBeforeWriteCount": sum(1 for timing in timings if timing.get("starvedBeforeWrite")),
            "firstAudioAtMs": stats(entry.get("firstAudioAtMs") for entry in entries),
            "finishedAtMs": stats(entry.get("finishedAtMs") for entry in entries),
        },
        "thermal": {
            "cpuC": stats(value for _, _, value in cpu),
            "batteryC": stats(battery),
            "maxCpuReading": {"seq": max_cpu[0], "id": max_cpu[1], "cpuC": max_cpu[2]} if max_cpu else None,
            "firstCpuC": cpu[0][2] if cpu else None,
            "lastCpuC": cpu[-1][2] if cpu else None,
            "governorLevels": governor,
            "samples": [{"seq": seq, "id": case_id, "cpuC": value} for seq, case_id, value in cpu],
        },
        "byCase": by_case,
    }


def summarize_asr(path: Path, references, allowed_stems=None, strip_prefix=False):
    raw = json.loads(path.read_text(encoding="utf-8"))
    hypotheses = {}
    for row in raw.get("results", []):
        stem = Path(row["file"]).stem
        if strip_prefix:
            stem = re.sub(r"^\d+_", "", stem)
        hypotheses[stem] = row.get("text", "")
    full = spe.score_asr(hypotheses, references)
    result = {"file": path.name, "model": raw.get("results", [{}])[0].get("model") if raw.get("results") else None,
              "allCaptured": full}
    if allowed_stems is not None:
        subset = {stem: text for stem, text in hypotheses.items() if stem in allowed_stems}
        if subset and len(subset) != len(hypotheses):
            result["candidateRawOnly"] = spe.score_asr(subset, references)
    return result


def summarize_dnsmos(path: Path):
    raw = json.loads(path.read_text(encoding="utf-8"))
    rows = raw.get("results", [])
    return {
        "file": path.name,
        "model": raw.get("model"),
        "files": len(rows),
        "ovrl": stats(row.get("dnsmosOvrl") for row in rows),
        "sig": stats(row.get("dnsmosSig") for row in rows),
        "bak": stats(row.get("dnsmosBak") for row in rows),
        "p808": stats(row.get("dnsmosP808") for row in rows),
    }


def summarize_external_thermal(path: Path):
    with path.open("r", encoding="utf-8-sig", newline="") as handle:
        rows = list(csv.DictReader(handle))
    cpu = [(int(row["deviceEpoch"]), int(row["cpuMilliC"])) for row in rows]
    peak = max(cpu, key=lambda item: item[1]) if cpu else None
    return {
        "file": path.name,
        "samples": len(rows),
        "firstEpoch": cpu[0][0] if cpu else None,
        "lastEpoch": cpu[-1][0] if cpu else None,
        "cpuC": stats(value / 1000.0 for _, value in cpu),
        "gpuC": stats(int(row["gpuMilliC"]) / 1000.0 for row in rows),
        "boardC": stats(int(row["boardMilliC"]) / 1000.0 for row in rows),
        "batteryC": stats(int(row["batteryTenthsC"]) / 10.0 for row in rows),
        "peakCpu": {"deviceEpoch": peak[0], "cpuC": peak[1] / 1000.0} if peak else None,
        "cpuAtOrAbove70C": sum(1 for _, value in cpu if value >= 70_000),
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--manifest", type=Path, help="optional status/artifact manifest merged into the summary")
    parser.add_argument("--asr", action="append", default=[], help="label:model=path.json")
    parser.add_argument("--dnsmos", action="append", default=[], help="label=path.json")
    args = parser.parse_args()
    references = {row["id"]: row["text"] for row in
                  json.loads(Path(".cache/piper-streaming/corpus/evaluation.json").read_text(encoding="utf-8"))["rows"]}
    output = {"schema": "f300.piper-streaming-p2-summary/1", "captures": {}, "baselines": {}, "soaks": {}, "seams": {},
              "asr": {}, "dnsmos": {}}
    if args.manifest:
        manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
        output["status"] = manifest.get("status")
        output["artifacts"] = manifest.get("artifacts")
        output["deviceRestore"] = manifest.get("deviceRestore")
        output["decision"] = manifest.get("decision")
        output["notes"] = manifest.get("notes")
    allowed_by_label = {}
    for directory in sorted(path for path in args.root.iterdir() if path.is_dir()):
        result_path = directory / "result.json"
        if not result_path.is_file():
            continue
        try:
            data = read_result(directory)
        except Exception as error:  # preserve diagnostics for partially written evidence
            print(f"skip {directory.name}: {error}", file=sys.stderr)
            continue
        if data.get("tag") == "p2a-seams":
            output["seams"][directory.name] = summarize_seams(directory, data)
        elif data.get("suite") == "soak":
            output["soaks"][directory.name] = summarize_soak(directory, data)
            allowed_by_label[directory.name] = {f"{entry['id']}.r{entry['rep']}" for entry in data.get("entries", [])
                                                if entry.get("rawPcm16")}
        elif data.get("mode") == 0 and "outcomeDetails" not in data.get("entries", [{}])[0]:
            output["baselines"][directory.name] = summarize_baseline(directory, data)
            allowed_by_label[directory.name] = {f"{entry['id']}.r{entry['rep']}" for entry in data.get("entries", [])}
        elif "entries" in data:
            output["captures"][directory.name] = summarize_capture(directory, data)
            allowed_by_label[directory.name] = {f"{entry['id']}.r{entry['rep']}" for entry in data.get("entries", [])
                                                if entry.get("source") == "candidate_final_pcm16"}
    for item in args.asr:
        label_model, raw_path = item.split("=", 1)
        label, model = label_model.rsplit(":", 1)
        path = Path(raw_path)
        if not path.is_absolute():
            path = args.root / path
        is_soak = label in output["soaks"]
        output["asr"][f"{label}:{model}"] = summarize_asr(path, references, allowed_by_label.get(label), strip_prefix=is_soak)
    for item in args.dnsmos:
        label, raw_path = item.split("=", 1)
        path = Path(raw_path)
        if not path.is_absolute():
            path = args.root / path
        output["dnsmos"][label] = summarize_dnsmos(path)
    external = args.root / "soak-thermal-external.csv"
    if external.is_file():
        output["externalThermal"] = summarize_external_thermal(external)
    args.out.write_text(json.dumps(output, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {args.out}")
    for name, seam in output["seams"].items():
        print(f"seams {name}: {seam['passed']} passed, {seam['failed']} failed")
    for name, capture in output["captures"].items():
        c = capture["candidate"]
        print(f"capture {name}: entries={capture['entries']} completed={capture['utteranceStatuses']['completed']} "
              f"fallback={capture['utteranceStatuses']['fallbackCompleted']} "
              f"single={c['singleChunk']['utterances']} multi={c['multiChunk']['utterances']}")
    for name, soak in output["soaks"].items():
        c = soak["candidate"]
        print(f"soak {name}: entries={soak['entriesCaptured']} completed={c['completedUtterances']} "
              f"fallback={soak['fallbackUtterances']} zeroUnderrunReplies={soak['audioTrack']['zeroUnderrunReplies']} "
              f"maxCpu={soak['thermal']['maxCpuReading']}")
    for name, asr in output["asr"].items():
        full = asr["allCaptured"]
        subset = asr.get("candidateRawOnly")
        print(f"asr {name}: all WER={full['wer']} ({full['edits']}/{full['referenceTokens']}) "
              f"noBrand={full['werExcludingBrandOov']}"
              + (f" | candidate-only WER={subset['wer']} ({subset['edits']}/{subset['referenceTokens']})" if subset else ""))
    for name, mos in output["dnsmos"].items():
        print(f"dnsmos {name}: files={mos['files']} ovrl={mos['ovrl']}")
    if "externalThermal" in output:
        print(f"external thermal: {output['externalThermal']['cpuC']}")


if __name__ == "__main__":
    main()
