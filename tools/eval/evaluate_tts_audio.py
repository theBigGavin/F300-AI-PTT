#!/usr/bin/env python3
"""Objective, reference-free/hearing-proxy metrics for TTS WAV captures.

This replaces "sounds okay by ear" regression gates with deterministic numbers:
  - level: sample peak dBFS, 4x oversampled true peak dBTP, RMS dBFS, crest dB
  - loudness: ITU-R BS.1770 integrated LUFS (pyloudnorm)
  - defects: raw clipping, hard-limit counts, DC offset, non-finite (denormal WAV cannot carry NaN)
  - dynamics: short-term 100 ms RMS spread (pumping proxy), p95-p10 range
  - intelligibility: optional CER/WER from an ASR transcript JSON produced on-device.

It is deliberately explicit about what it measures: LUFS/dBTP/clipping/dynamics are true
measurements; ASR CER/WER are an intelligibility proxy; neural MOS (DNSMOS/NISQA) is a separate
optional stage because those model weights are not bundled in the repository.
"""
from __future__ import annotations

import argparse
import json
import math
import re
import sys
from pathlib import Path

import numpy as np
import pyloudnorm as pyln
import soundfile as sf
from scipy.signal import resample_poly


def db(x: float) -> float:
    return 20.0 * math.log10(max(float(x), 1e-12))


def true_peak_db(samples: np.ndarray, oversample: int = 4) -> float:
    if samples.size == 0:
        return -240.0
    # Analyze in blocks to bound memory for long documents.
    peak = 0.0
    block = 262144
    for start in range(0, samples.size, block):
        chunk = samples[start:start + block]
        up = resample_poly(chunk, oversample, 1)
        peak = max(peak, float(np.max(np.abs(up))))
    return db(peak)


def short_term_rms_db(samples: np.ndarray, sr: int, window_ms: int = 100) -> np.ndarray:
    n = max(1, sr * window_ms // 1000)
    usable = samples.size // n * n
    if usable == 0:
        return np.array([db(np.sqrt(np.mean(samples.astype(np.float64) ** 2)))]) if samples.size else np.array([-240.0])
    frames = samples[:usable].astype(np.float64).reshape(-1, n)
    rms = np.sqrt(np.mean(frames * frames, axis=1))
    return 20.0 * np.log10(np.maximum(rms, 1e-12))


def normalize_for_cer(text: str) -> str:
    # Keep Chinese characters and alphanumeric tokens; remove punctuation/spacing.
    return re.sub(r"[^\u4e00-\u9fffA-Za-z0-9]", "", text).lower()


def normalize_for_wer(text: str) -> list[str]:
    # Brand name is out-of-vocabulary for tiny English recognizers; accept its phonetic spelling.
    normalized = re.sub(r"\bsheng\s+tin\b", "shengtan", text.lower())
    # The recognizer may spell the same OOV brand letter by letter: "S.H.E.N.G.T.A.N."
    normalized = re.sub(r"\bs[\s.]*h[\s.]*e[\s.]*n[\s.]*g[\s.]*t[\s.]*a[\s.]*n\b\.?", "shengtan", normalized)
    return re.findall(r"[a-z0-9]+(?:'[a-z]+)?", normalized)


def edit_distance(a, b) -> int:
    if len(a) < len(b):
        a, b = b, a
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]


def analyze_wav(path: Path, reference: str | None = None, hypothesis: str | None = None) -> dict:
    samples, sr = sf.read(str(path), dtype="float32", always_2d=False)
    if samples.ndim > 1:
        samples = samples.mean(axis=1)
    x = samples.astype(np.float64)
    n = x.size
    if n == 0:
        return {"file": str(path), "sampleRate": sr, "samples": 0, "durationMs": 0}
    rms = float(np.sqrt(np.mean(x * x)))
    peak = float(np.max(np.abs(x)))
    meter = pyln.Meter(sr)
    try:
        lufs = float(meter.integrated_loudness(x)) if n >= int(sr * 0.4) else None
    except Exception:
        lufs = None
    st = short_term_rms_db(x, sr)
    voiced = st[st > -55.0]
    absx = np.abs(x)
    m = {
        "file": str(path), "sampleRate": sr, "samples": int(n), "durationMs": round(n * 1000.0 / sr, 2),
        "rmsDbfs": round(db(rms), 4), "samplePeakDbfs": round(db(peak), 4),
        "truePeakDbtp": round(true_peak_db(x), 4), "crestDb": round(db(peak) - db(rms), 4),
        "integratedLufs": None if lufs is None or not math.isfinite(lufs) else round(lufs, 3),
        "dcOffset": float(np.mean(x)),
        "samplesAtOrAbove099": int(np.count_nonzero(absx >= 0.99)),
        "samplesAtOrAbove1": int(np.count_nonzero(absx >= 1.0)),
        "samplesAtCeiling085": int(np.count_nonzero(absx >= 0.8499)),
        "nonFinite": int(np.count_nonzero(~np.isfinite(x))),
        "shortTermRmsP10Dbfs": round(float(np.percentile(voiced, 10)), 3) if voiced.size else None,
        "shortTermRmsP90Dbfs": round(float(np.percentile(voiced, 90)), 3) if voiced.size else None,
        "shortTermRmsSpreadDb": round(float(np.percentile(voiced, 90) - np.percentile(voiced, 10)), 3) if voiced.size else None,
        "shortTermRmsStdDb": round(float(np.std(voiced)), 3) if voiced.size else None,
    }
    if reference is not None and hypothesis:
        lang = "zh" if re.search(r"[\u4e00-\u9fff]", reference) else "en"
        if lang == "zh":
            r, h = normalize_for_cer(reference), normalize_for_cer(hypothesis)
            err = edit_distance(r, h)
            m["intelligibility"] = {"kind": "CER", "referenceTokens": len(r), "edits": err,
                                    "errorRate": round(err / max(1, len(r)), 5), "hypothesis": hypothesis}
        else:
            r, h = normalize_for_wer(reference), normalize_for_wer(hypothesis)
            err = edit_distance(r, h)
            m["intelligibility"] = {"kind": "WER", "referenceTokens": len(r), "edits": err,
                                    "errorRate": round(err / max(1, len(r)), 5), "hypothesis": hypothesis}
    elif reference is not None:
        m["intelligibility"] = {"kind": "unavailable", "reason": "ASR for this language was not run/returned empty; do not score empty hypothesis as 100% error"}
    return m


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("wav", nargs="+", type=Path)
    ap.add_argument("--quality-json", type=Path, help="On-device tts-quality.json with recognized transcripts")
    ap.add_argument("--english-asr-json", type=Path, help="Independent English ASR transcripts produced by transcribe_whisper.py")
    ap.add_argument("--dnsmos-json", type=Path, help="Neural MOS proxy JSON from neural_mos.py")
    ap.add_argument("--out", type=Path)
    args = ap.parse_args()
    transcripts = {}
    if args.quality_json and args.quality_json.exists():
        data = json.loads(args.quality_json.read_text(encoding="utf-8"))
        for row in data.get("results", []):
            transcripts[row["name"]] = (row.get("text"), row.get("recognized"))
    if args.english_asr_json and args.english_asr_json.exists():
        asr = json.loads(args.english_asr_json.read_text(encoding="utf-8"))
        for row in asr.get("results", []):
            base = Path(row["file"]).name
            for name, (t, _) in list(transcripts.items()):
                if base.endswith(name + ".wav"):
                    transcripts[name] = (t, row.get("text", ""))
    results = []
    mos = {}
    if args.dnsmos_json and args.dnsmos_json.exists():
        for row in json.loads(args.dnsmos_json.read_text(encoding="utf-8")).get("results", []):
            mos[Path(row["file"]).name] = row
    for path in args.wav:
        ref = hyp = None
        for name, (t, r) in transcripts.items():
            if path.name.endswith(name + ".wav"):
                ref, hyp = t, r
        row = analyze_wav(path, ref, hyp)
        if path.name in mos:
            for key in ("dnsmosOvrl", "dnsmosSig", "dnsmosBak", "dnsmosP808"):
                row[key] = mos[path.name][key]
        results.append(row)
    output = {"schema": "shengtan.tts-objective-audio-metrics/1", "results": results}
    text = json.dumps(output, ensure_ascii=False, indent=2)
    if args.out:
        args.out.write_text(text + "\n", encoding="utf-8")
    print(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
