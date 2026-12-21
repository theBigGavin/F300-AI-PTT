#!/usr/bin/env python3
"""Measure quantized decoder error against FP32 on identical real latents."""

from __future__ import annotations

import argparse
import json
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--latents", type=Path, default=Path(".cache/piper-streaming/evaluation-real-latents.npz"))
    parser.add_argument("--reference", type=Path, default=Path(".cache/piper-streaming/fp32/en_US-lessac-low.decoder.onnx"))
    parser.add_argument("--candidate", action="append", required=True, help="name=path; repeat for each candidate")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--threads", type=int, default=4)
    args = parser.parse_args()
    candidates = dict(item.split("=", 1) for item in args.candidate)
    latents = np.load(args.latents)
    options = ort.SessionOptions()
    options.intra_op_num_threads = args.threads
    options.inter_op_num_threads = 1
    reference = ort.InferenceSession(str(args.reference), sess_options=options, providers=["CPUExecutionProvider"])
    sessions = {name: ort.InferenceSession(path, sess_options=options, providers=["CPUExecutionProvider"]) for name, path in candidates.items()}
    rows = []
    for key in latents.files:
        z = np.ascontiguousarray(latents[key], dtype=np.float32)
        started = time.perf_counter()
        expected = reference.run(None, {"z": z})[0].ravel()
        ref_ms = (time.perf_counter() - started) * 1000.0
        ref_energy = float(np.sum(expected.astype(np.float64) ** 2))
        ref_rms = float(np.sqrt(np.mean(expected.astype(np.float64) ** 2)))
        row = {"key": key, "frames": int(z.shape[2]), "fp32HostMs": round(ref_ms, 3), "fp32Rms": ref_rms, "fp32Peak": float(np.abs(expected).max()), "candidates": {}}
        for name, session in sessions.items():
            started = time.perf_counter()
            actual = session.run(None, {"z": z})[0].ravel()
            elapsed = (time.perf_counter() - started) * 1000.0
            error = actual.astype(np.float64) - expected.astype(np.float64)
            noise_energy = float(np.sum(error ** 2))
            row["candidates"][name] = {
                "snrDb": round(10.0 * np.log10(ref_energy / max(noise_energy, 1e-30)), 4),
                "correlation": round(float(np.corrcoef(expected, actual)[0, 1]), 6),
                "maxAbsError": round(float(np.max(np.abs(error))), 6),
                "rmsRatio": round(float(np.sqrt(np.mean(actual.astype(np.float64) ** 2)) / ref_rms), 6),
                "peak": round(float(np.abs(actual).max()), 6),
                "hostMs": round(elapsed, 3),
            }
        rows.append(row)
        print(key, " ".join(f"{name}:SNR={stats['snrDb']:.2f}dB/corr={stats['correlation']:.4f}/rms={stats['rmsRatio']:.3f}" for name, stats in row["candidates"].items()), flush=True)
    summary = {}
    for name in candidates:
        stats = [row["candidates"][name] for row in rows]
        summary[name] = {
            "path": candidates[name],
            "draws": len(stats),
            "snrDbMin": min(item["snrDb"] for item in stats),
            "snrDbMedian": round(float(np.median([item["snrDb"] for item in stats])), 4),
            "snrDbMean": round(float(np.mean([item["snrDb"] for item in stats])), 4),
            "snrDbMax": max(item["snrDb"] for item in stats),
            "correlationMin": min(item["correlation"] for item in stats),
            "correlationMedian": round(float(np.median([item["correlation"] for item in stats])), 6),
            "rmsRatioMin": min(item["rmsRatio"] for item in stats),
            "rmsRatioMedian": round(float(np.median([item["rmsRatio"] for item in stats])), 6),
            "rmsRatioMax": max(item["rmsRatio"] for item in stats),
            "peakMax": max(item["peak"] for item in stats),
        }
    output = {"schema": "shengtan.piper-decoder-host-error/1", "latents": str(args.latents), "reference": str(args.reference), "onnxruntime": ort.__version__, "summary": summary, "rows": rows}
    text = json.dumps(output, ensure_ascii=False, indent=2)
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(text + "\n", encoding="utf-8")
    print("--- summary")
    for name, stats in summary.items():
        print(name, json.dumps(stats, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
