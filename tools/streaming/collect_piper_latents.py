#!/usr/bin/env python3
"""Collect real FP32 encoder latents for quantization calibration/evaluation.

The voice's stochastic duration predictor changes the frame count between
invocations, so several draws per sentence are retained.  All arrays are the
actual ``z`` emitted by the official split FP32 encoder.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--corpus", type=Path, default=Path(".cache/piper-streaming/corpus/calibration.json"))
    parser.add_argument("--encoder", type=Path, default=Path(".cache/piper-streaming/fp32/en_US-lessac-low.encoder.onnx"))
    parser.add_argument("--out", type=Path, default=Path(".cache/piper-streaming/calibration-real-latents.npz"))
    parser.add_argument("--metadata", type=Path, default=Path(".cache/piper-streaming/calibration-real-latents.json"))
    parser.add_argument("--reps", type=int, default=3)
    parser.add_argument("--threads", type=int, default=4)
    args = parser.parse_args()

    rows = json.loads(args.corpus.read_text(encoding="utf-8"))["rows"]
    options = ort.SessionOptions()
    options.intra_op_num_threads = args.threads
    options.inter_op_num_threads = 1
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    session = ort.InferenceSession(str(args.encoder), sess_options=options, providers=["CPUExecutionProvider"])
    arrays: dict[str, np.ndarray] = {}
    entries = []
    for row in rows:
        ids = np.asarray([row["ids"]], dtype=np.int64)
        feeds = {
            "input": ids,
            "input_lengths": np.asarray([ids.shape[1]], dtype=np.int64),
            "scales": np.asarray([0.667, 1.0, 0.8], dtype=np.float32),
        }
        for rep in range(args.reps):
            begin = time.perf_counter()
            z = np.ascontiguousarray(session.run(["z"], feeds)[0], dtype=np.float32)
            elapsed_ms = (time.perf_counter() - begin) * 1000.0
            key = f"{row['id']}__r{rep}"
            arrays[key] = z
            entries.append({
                "key": key,
                "id": row["id"],
                "text": row["text"],
                "rep": rep,
                "phonemeIds": len(row["ids"]),
                "frames": int(z.shape[2]),
                "hostEncoderMs": round(elapsed_ms, 3),
                "min": float(z.min()),
                "max": float(z.max()),
                "mean": float(z.mean()),
                "std": float(z.std()),
            })
            print(f"{key}: frames={z.shape[2]} min={z.min():.3f} max={z.max():.3f} std={z.std():.3f} host={elapsed_ms:.1f}ms", flush=True)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    np.savez_compressed(args.out, **arrays)
    values = np.concatenate([array.ravel() for array in arrays.values()])
    metadata = {
        "schema": "shengtan.piper-real-latents/1",
        "encoder": str(args.encoder),
        "encoderSha256": sha256(args.encoder),
        "corpus": str(args.corpus),
        "reps": args.reps,
        "draws": len(entries),
        "framesTotal": int(sum(entry["frames"] for entry in entries)),
        "onnxruntime": ort.__version__,
        "numpy": np.__version__,
        "aggregate": {
            "min": float(values.min()),
            "max": float(values.max()),
            "mean": float(values.mean()),
            "std": float(values.std()),
            "percentiles": {str(q): float(v) for q, v in zip((0.001, 0.01, 0.1, 1, 5, 25, 50, 75, 95, 99, 99.9, 99.99, 99.999), np.percentile(values, (0.001, 0.01, 0.1, 1, 5, 25, 50, 75, 95, 99, 99.9, 99.99, 99.999)))},
        },
        "entries": entries,
    }
    args.metadata.write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"saved {len(entries)} draws / {metadata['framesTotal']} frames, range [{values.min():.3f}, {values.max():.3f}], std {values.std():.3f} -> {args.out} ({args.out.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
