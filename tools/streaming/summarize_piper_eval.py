#!/usr/bin/env python3
"""Summarize T2 streaming timings, underruns and host-ASR quality for variants."""

from __future__ import annotations

import argparse
import json
import re
import statistics
from pathlib import Path


def read_log(path: Path) -> list[str]:
    data = path.read_bytes()
    encoding = "utf-16" if data[:2] in (b"\xff\xfe", b"\xfe\xff") else "utf-8-sig"
    return data.decode(encoding, errors="replace").splitlines()


def parse_bench(path: Path) -> list[dict]:
    rows: list[dict] = []
    current = None
    for line in read_log(path):
        match = re.match(r"CASE id=(\S+) REP=(\d+) ENC ms=([\d.]+) channels=(\d+) frames=(\d+)", line)
        if match:
            current = {"id": match.group(1), "rep": int(match.group(2)), "encoderMs": float(match.group(3)), "frames": int(match.group(5)), "chunks": []}
            rows.append(current)
            continue
        match = re.match(r"CHUNK idx=(\d+) start=(\d+) end=(\d+) ctx=(\d+) decodeMs=([\d.]+) atMs=([\d.]+) samples=(\d+)", line)
        if match and current is not None:
            current["chunks"].append({"ctx": int(match.group(4)), "decodeMs": float(match.group(5)), "atMs": float(match.group(6)), "samples": int(match.group(7))})
            continue
        match = re.match(r"TOTAL id=(\S+) rep=(\d+) ms=([\d.]+) audioMs=([\d.]+) rtf=([\d.]+) chunks=(\d+)", line)
        if match and current is not None:
            current.update(totalMs=float(match.group(3)), audioMs=float(match.group(4)), rtf=float(match.group(5)))
            current = None
    return rows


def underrun(row: dict, prebuffer: int) -> dict:
    chunks = row["chunks"]
    if not chunks or prebuffer < 1 or prebuffer > len(chunks):
        return {"startupMs": None, "totalGapMs": None, "maxGapMs": None, "gapCount": None}
    start_index = prebuffer - 1
    start_at = chunks[start_index]["atMs"]
    finish_at = start_at
    gaps = []
    for chunk in chunks[start_index:]:
        arrival = chunk["atMs"]
        if arrival > finish_at:
            gaps.append(arrival - finish_at)
        finish_at = max(finish_at, arrival) + chunk["samples"] * 1000.0 / 16000.0
    return {"startupMs": round(start_at, 2), "totalGapMs": round(sum(gaps), 2), "maxGapMs": round(max(gaps, default=0.0), 2), "gapCount": len(gaps)}


def timing_summary(rows: list[dict]) -> dict:
    if not rows:
        return {}
    med = lambda values: round(statistics.median(values), 4)
    result = {
        "runs": len(rows),
        "rtf": {"min": round(min(r["rtf"] for r in rows), 4), "median": med([r["rtf"] for r in rows]), "max": round(max(r["rtf"] for r in rows), 4)},
        "encoderMs": {"median": med([r["encoderMs"] for r in rows]), "min": round(min(r["encoderMs"] for r in rows), 2), "max": round(max(r["encoderMs"] for r in rows), 2)},
        "decoderMs": {"median": med([sum(c["decodeMs"] for c in r["chunks"]) for r in rows])},
        "audioMs": {"median": med([r["audioMs"] for r in rows])},
        "chunksMedian": med([len(r["chunks"]) for r in rows]),
        "contextOverheadPercentMedian": round(statistics.median([(sum(c["ctx"] for c in r["chunks"]) / r["frames"] - 1) * 100 for r in rows]), 2),
        "underrun": {},
        "byCase": {},
    }
    for prebuffer in (1, 2, 3):
        values = [underrun(r, prebuffer) for r in rows]
        valid = [v for v in values if v["totalGapMs"] is not None]
        if valid:
            result["underrun"][f"prebuffer{prebuffer}"] = {
                "startupMsMedian": med([v["startupMs"] for v in valid]),
                "totalGapMsMedian": med([v["totalGapMs"] for v in valid]),
                "totalGapMsMax": round(max(v["totalGapMs"] for v in valid), 2),
                "gaplessRuns": sum(v["totalGapMs"] == 0 for v in valid),
                "runs": len(valid),
            }
    for case_id in sorted({r["id"] for r in rows}):
        subset = [r for r in rows if r["id"] == case_id]
        result["byCase"][case_id] = {
            "rtfMedian": med([r["rtf"] for r in subset]),
            "encoderMsMedian": med([r["encoderMs"] for r in subset]),
            "decoderMsMedian": med([sum(c["decodeMs"] for c in r["chunks"]) for r in subset]),
            "audioMsMedian": med([r["audioMs"] for r in subset]),
            "chunks": sorted({len(r["chunks"]) for r in subset}),
        }
    return result


def tokens(text: str) -> list[str]:
    value = text.lower().replace("\u2019", "'").replace("\u2018", "'")
    value = re.sub(r"(?<=\d),(?=\d)", "", value)
    value = re.sub(r"(?<=\d)[.:](?=\d)", "", value)
    value = re.sub(r"(?<=\d)-(?=\d)", " ", value)
    value = re.sub(r"(?<=[a-z])-(?=[a-z])", "", value)
    result = re.findall(r"[a-z0-9]+(?:'[a-z]+)?", value)
    # The reference sentence spells small numbers as words while ASR emits
    # digits (e.g. "nine" -> "9").  Canonicalize token-wise so that this
    # formatting difference is not scored as a pronunciation error.
    number_words = {
        "zero": "0", "one": "1", "two": "2", "three": "3", "four": "4",
        "five": "5", "six": "6", "seven": "7", "eight": "8", "nine": "9",
        "ten": "10", "eleven": "11", "twelve": "12", "thirteen": "13",
        "fourteen": "14", "fifteen": "15", "sixteen": "16", "seventeen": "17",
        "eighteen": "18", "nineteen": "19", "twenty": "20", "thirty": "30",
        "forty": "40", "fifty": "50", "sixty": "60", "seventy": "70",
        "eighty": "80", "ninety": "90",
    }
    return [number_words.get(token, token) for token in result]


def edits(reference: list[str], hypothesis: list[str]) -> int:
    previous = list(range(len(hypothesis) + 1))
    for i, expected in enumerate(reference, 1):
        current = [i]
        for j, actual in enumerate(hypothesis, 1):
            current.append(min(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + (expected != actual)))
        previous = current
    return previous[-1]


def load_asr(path: Path) -> dict[str, str]:
    if not path.exists():
        return {}
    result = {}
    for row in json.loads(path.read_text(encoding="utf-8"))["results"]:
        result[Path(row["file"]).stem] = row["text"]
    return result


def score_asr(hypotheses: dict[str, str], references: dict[str, str], golden: dict[str, str] | None = None) -> dict:
    total_errors = total_tokens = 0
    no_brand_errors = no_brand_tokens = 0
    golden_errors = golden_tokens = 0
    no_brand_golden_errors = no_brand_golden_tokens = 0
    per_case: dict[str, list[dict]] = {}
    for stem, text in sorted(hypotheses.items()):
        match = re.match(r"(.+)\.r(\d+)$", stem)
        if not match:
            continue
        case_id, rep = match.group(1), int(match.group(2))
        expected = references[case_id]
        ref_tokens, hyp_tokens = tokens(expected), tokens(text)
        error_count = edits(ref_tokens, hyp_tokens)
        total_errors += error_count
        total_tokens += len(ref_tokens)
        brand = case_id == "en_hello"
        if not brand:
            no_brand_errors += error_count
            no_brand_tokens += len(ref_tokens)
        row = {"rep": rep, "text": text, "wer": round(error_count / len(ref_tokens), 4), "edits": error_count}
        if golden and stem in golden:
            gold_tokens = tokens(golden[stem])
            drift = edits(gold_tokens, hyp_tokens)
            row["werVsFp32Golden"] = round(drift / len(gold_tokens), 4)
            golden_errors += drift
            golden_tokens += len(gold_tokens)
            if not brand:
                no_brand_golden_errors += drift
                no_brand_golden_tokens += len(gold_tokens)
        per_case.setdefault(case_id, []).append(row)
    result = {
        "reps": sum(len(v) for v in per_case.values()),
        "wer": round(total_errors / max(1, total_tokens), 4),
        "edits": total_errors,
        "referenceTokens": total_tokens,
        "werExcludingBrandOov": round(no_brand_errors / max(1, no_brand_tokens), 4),
        "editsExcludingBrandOov": no_brand_errors,
        "perCase": per_case,
    }
    if golden:
        result["werVsFp32Golden"] = round(golden_errors / max(1, golden_tokens), 4)
        result["werVsFp32GoldenExcludingBrand"] = round(no_brand_golden_errors / max(1, no_brand_golden_tokens), 4)
    return result


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--corpus", type=Path, default=Path(".cache/piper-streaming/corpus/evaluation.json"))
    parser.add_argument("--variant", action="append", required=True, help="name=variant directory containing bench*.log and asr/*.json")
    parser.add_argument("--golden", type=Path, help="FP32 reference variant directory")
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    references = {row["id"]: row["text"] for row in json.loads(args.corpus.read_text(encoding="utf-8"))["rows"]}

    def load_golden(directory: Path, filename: str) -> dict[str, str]:
        return load_asr(directory / "asr" / filename)

    output = {"schema": "shengtan.piper-streaming-eval-summary/1", "variants": {}}
    for item in args.variant:
        name, raw_dir = item.split("=", 1)
        directory = Path(raw_dir)
        logs = sorted(directory.glob("bench*.log"))
        if not logs:
            raise SystemExit(f"no bench log in {directory}")
        rows = parse_bench(logs[-1])
        entry = {"directory": str(directory), "benchLog": str(logs[-1]), "timing": timing_summary(rows), "asr": {}}
        for path in sorted((directory / "asr").glob("*.json")):
            condition, model = path.stem.split(".", 1)
            golden_file = path.name
            golden = load_golden(args.golden, golden_file) if args.golden else None
            entry["asr"][f"{condition}.{model}"] = score_asr(load_asr(path), references, golden)
        output["variants"][name] = entry
    text = json.dumps(output, ensure_ascii=False, indent=2)
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(text + "\n", encoding="utf-8")
    print(f"{'variant':<26} {'RTF min/med/max':<23} {'gap0med/max':<17} {'pre2gap med/max':<17} {'startup med':>11} | ASR WER (no brand) base.prod / tiny.prod")
    for name, entry in output["variants"].items():
        t = entry["timing"]
        gap1 = t["underrun"].get("prebuffer1", {})
        gap2 = t["underrun"].get("prebuffer2", {})
        base = entry["asr"].get("production.base-en", {})
        tiny = entry["asr"].get("production.tiny-en", {})
        print(f"{name:<26} {t['rtf']['min']:.3f}/{t['rtf']['median']:.3f}/{t['rtf']['max']:.3f}   {gap1.get('totalGapMsMedian','-'):>6}/{gap1.get('totalGapMsMax','-'):<8} {gap2.get('totalGapMsMedian','-'):>6}/{gap2.get('totalGapMsMax','-'):<8} {gap2.get('startupMsMedian','-'):>11} | {base.get('wer','-')} ({base.get('werExcludingBrandOov','-')}) / {tiny.get('wer','-')} ({tiny.get('werExcludingBrandOov','-')})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
