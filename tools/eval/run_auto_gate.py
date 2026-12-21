#!/usr/bin/env python3
"""Automatic release gate for captured TTS objective metrics.

No human listening decision is accepted as input. A candidate is ELIGIBLE only when every
configured hard gate has measured evidence and passes; missing evidence is BLOCKED, never PASS.
This is the gate used by the auto-optimizer; it does not itself invent missing measurements.
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path


def evaluate(metrics: dict, config: dict, playback: dict | None = None) -> dict:
    gates = []
    results = metrics.get("results", [])
    gates.append({"name": "captured_audio_nonempty", "pass": bool(results), "evidence": len(results)})
    all_finite = all(r.get("nonFinite", 1) == 0 for r in results)
    gates.append({"name": "non_finite_zero", "pass": all_finite})
    peak_limit = config.get("maxTruePeakDbtp", -1.0)
    tp_ok = bool(results) and all(r.get("truePeakDbtp") is not None and r["truePeakDbtp"] <= peak_limit for r in results)
    gates.append({"name": "true_peak_below_limit", "limitDbtp": peak_limit, "pass": tp_ok,
                  "evidence": [r.get("truePeakDbtp") for r in results]})
    ceiling_ok = bool(results) and all(r.get("samplesAtOrAbove099", 1) == 0 for r in results)
    gates.append({"name": "no_samples_at_or_above_099", "pass": ceiling_ok,
                  "evidence": [r.get("samplesAtOrAbove099") for r in results]})
    lufs_min, lufs_max = config.get("lufsRange", [-18.0, -15.5])
    lufs_bad = []
    for r in results:
        lang = "en" if "en_" in Path(r.get("file", "")).name else "zh"
        value = r.get("integratedLufs")
        if value is None or not (lufs_min <= value <= lufs_max):
            lufs_bad.append({"file": r.get("file"), "language": lang, "lufs": value})
    gates.append({"name": "integrated_loudness_in_target_window", "rangeLufs": [lufs_min, lufs_max],
                  "pass": bool(results) and not lufs_bad, "violations": lufs_bad})
    max_pump = config.get("maxShortTermRmsSpreadDb", 18.0)
    pump_bad = [r.get("file") for r in results
                if r.get("shortTermRmsSpreadDb") is None or r["shortTermRmsSpreadDb"] > max_pump]
    gates.append({"name": "short_term_dynamics_not_pumping", "limitDb": max_pump,
                  "pass": bool(results) and not pump_bad, "violations": pump_bad})
    max_cer = config.get("maxChineseCer", 0.02)
    zh = [r for r in results if Path(r.get("file", "")).name.startswith("quality-zh_") or r.get("intelligibility", {}).get("kind") == "CER"]
    cer_bad = []
    for r in zh:
        intel = r.get("intelligibility", {})
        if intel.get("kind") != "CER" or intel.get("errorRate", 1.0) > max_cer:
            cer_bad.append({"file": r.get("file"), "intelligibility": intel})
    gates.append({"name": "chinese_asr_roundtrip_cer", "limit": max_cer,
                  "pass": bool(zh) and not cer_bad, "violations": cer_bad})
    # These gates are deliberately BLOCKED until their models are genuinely integrated.
    for required in config.get("requiredEvidence", []):
        if required == "english_asr_wer":
            en = [r for r in results if Path(r.get("file", "")).name.startswith("quality-en_")]
            max_wer = config.get("maxEnglishWer", 0.05)
            bad = [r.get("intelligibility") for r in en if r.get("intelligibility", {}).get("kind") != "WER" or r.get("intelligibility", {}).get("errorRate", 1.0) > max_wer]
            ok = bool(en) and not bad
            gates.append({"name": "english_asr_roundtrip_wer", "pass": ok, "blocked": not ok,
                          "limit": max_wer, "evidence": [r.get("intelligibility") for r in en],
                          "reason": None if ok else "English ASR evidence missing or WER above configured limit"})
        elif required == "neural_mos":
            min_mos = config.get("minDnsmosOvrl", 2.3)
            measured = [r.get("dnsmosOvrl") for r in results]
            ok = bool(results) and all(v is not None and v >= min_mos for v in measured)
            gates.append({"name": "neural_mos_proxy", "pass": ok, "blocked": not ok,
                          "model": "DNSMOS P.835 non-personalized ONNX", "minDnsmosOvrl": min_mos, "evidence": measured,
                          "reason": None if ok else "DNSMOS evidence missing or below configured floor"})
        elif required == "production_playback_gaps":
            play_rows = playback.get("results", []) if playback is not None else [r for r in results if r.get("audibleHardGapP95Ms") is not None]
            max_gap = config.get("maxHardGapMs", 1000.0)
            # Requirement is perceived hard interruption below 1 s. A single 0.9 s refill
            # event is allowed; counts over 250 ms remain reported for jitter analysis.
            ok = bool(play_rows) and all(r.get("audibleHardGapP95Ms") is not None and r.get("audibleHardGapMaxMs", 1e12) <= max_gap for r in play_rows)
            gates.append({"name": "production_playback_hard_gaps", "pass": ok, "blocked": False,
                          "maxAllowedGapMs": max_gap, "evidenceKind": "immediate-play timeline simulation from all Binder callbacks (upper bound; real AudioTrack prebuffer can only reduce starvation)",
                          "evidence": [{"id": r.get("id"), "p95Ms": r.get("audibleHardGapP95Ms"), "maxMs": r.get("audibleHardGapMaxMs"), "starvedMs": r.get("totalStarvedMs"), "gaps": r.get("audibleHardGapCount")} for r in play_rows]})
    blocked = [g["name"] for g in gates if g.get("blocked")]
    failed = [g["name"] for g in gates if not g["pass"] and not g.get("blocked")]
    return {"schema": "shengtan.tts-auto-gate/1", "decision": "ELIGIBLE" if not blocked and not failed else ("BLOCKED" if blocked else "REJECTED"),
            "failed": failed, "blocked": blocked, "gates": gates}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("metrics", type=Path)
    ap.add_argument("--config", type=Path)
    ap.add_argument("--out", type=Path)
    ap.add_argument("--playback-json", type=Path, help="Full timeline stress report used as playback-gap evidence")
    args = ap.parse_args()
    config = json.loads(args.config.read_text(encoding="utf-8")) if args.config else {
        "maxTruePeakDbtp": -1.0, "lufsRange": [-18.0, -15.5], "maxShortTermRmsSpreadDb": 18.0,
        "maxChineseCer": 0.02, "requiredEvidence": ["english_asr_wer", "neural_mos", "production_playback_gaps"]}
    playback = json.loads(args.playback_json.read_text(encoding="utf-8")) if args.playback_json else None
    decision = evaluate(json.loads(args.metrics.read_text(encoding="utf-8")), config, playback)
    text = json.dumps(decision, ensure_ascii=False, indent=2)
    if args.out:
        args.out.write_text(text + "\n", encoding="utf-8")
    print(text)
    return 0 if decision["decision"] == "ELIGIBLE" else 2


if __name__ == "__main__":
    sys.exit(main())
