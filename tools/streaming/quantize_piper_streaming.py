#!/usr/bin/env python3
"""Static quantization of Piper split encoder/decoder with explicit calibration.

Examples:
  python tools/streaming/quantize_piper_streaming.py decoder \
      --model .cache/piper-streaming/fp32/en_US-lessac-low.decoder.onnx \
      --latents .cache/piper-streaming/calibration-real-latents.npz \
      --out .cache/piper-streaming/candidates/decoder-real-minmax.onnx
  python tools/streaming/quantize_piper_streaming.py encoder \
      --model .cache/piper-streaming/fp32/en_US-lessac-low.encoder.onnx \
      --corpus .cache/piper-streaming/corpus/calibration.json \
      --out .cache/piper-streaming/candidates/encoder-real-minmax.onnx
"""

from __future__ import annotations

import argparse
import collections
import hashlib
import json
import time
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
from onnxruntime.quantization import (
    CalibrationDataReader,
    CalibrationMethod,
    QuantFormat,
    QuantType,
    quant_pre_process,
    quantize_static,
)


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


class DecoderReader(CalibrationDataReader):
    def __init__(self, latents: np.lib.npyio.NpzFile, windows: list[int], include_full: bool = True):
        self.feeds: list[dict[str, np.ndarray]] = []
        for key in latents.files:
            z = np.ascontiguousarray(latents[key], dtype=np.float32)
            frames = z.shape[2]
            if include_full:
                self.feeds.append({"z": z})
            for length in windows:
                if frames >= length:
                    # Use the interior-most window so zero padding at the edges of the
                    # complete utterance does not dominate short-context statistics.
                    start = (frames - length) // 2
                    self.feeds.append({"z": np.ascontiguousarray(z[:, :, start:start + length])})
        self.index = 0

    def get_next(self):
        if self.index >= len(self.feeds):
            return None
        feed = self.feeds[self.index]
        self.index += 1
        return feed

    def rewind(self):
        self.index = 0


class EncoderReader(CalibrationDataReader):
    def __init__(self, corpus: Path):
        rows = json.loads(corpus.read_text(encoding="utf-8"))["rows"]
        self.feeds = []
        for row in rows:
            ids = np.asarray([row["ids"]], dtype=np.int64)
            self.feeds.append({
                "input": ids,
                "input_lengths": np.asarray([ids.shape[1]], dtype=np.int64),
                "scales": np.asarray([0.667, 1.0, 0.8], dtype=np.float32),
            })
        self.index = 0

    def get_next(self):
        if self.index >= len(self.feeds):
            return None
        feed = self.feeds[self.index]
        self.index += 1
        return feed

    def rewind(self):
        self.index = 0


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("part", choices=["decoder", "encoder"])
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--latents", type=Path, help="decoder calibration npz from collect_piper_latents.py")
    parser.add_argument("--corpus", type=Path, help="encoder calibration corpus JSON")
    parser.add_argument("--windows", default="44,68,96", help="decoder short-context calibration lengths (empty to disable)")
    parser.add_argument("--no-full-window", action="store_true", help="decoder: omit full-length latent draws")
    parser.add_argument("--method", choices=["minmax", "entropy", "percentile", "distribution"], default="minmax")
    parser.add_argument("--percentile", type=float, default=99.99, help="extra_options CalibPercentile for percentile method")
    parser.add_argument("--activation", choices=["quint8", "qint8"], default="quint8")
    parser.add_argument("--activation-symmetric", action="store_true", help="symmetrize activation calibration ranges")
    parser.add_argument("--weight", choices=["qint8", "quint8"], default="qint8")
    parser.add_argument("--format", choices=["qdq", "qoperator"], default="qdq")
    parser.add_argument("--per-channel", action=argparse.BooleanOptionalAction, default=True)
    parser.add_argument("--op-types", default="", help="comma-separated op types to quantize; empty = ORT default")
    parser.add_argument("--exclude", default="", help="comma-separated node names to exclude")
    parser.add_argument("--extra-options", default="{}", help="JSON object merged into extra_options")
    parser.add_argument("--calibration-cache", type=Path)
    parser.add_argument("--skip-preprocess", action="store_true")
    args = parser.parse_args()

    started = time.perf_counter()
    args.out.parent.mkdir(parents=True, exist_ok=True)
    methods = {
        "minmax": CalibrationMethod.MinMax,
        "entropy": CalibrationMethod.Entropy,
        "percentile": CalibrationMethod.Percentile,
        "distribution": CalibrationMethod.Distribution,
    }
    formats = {"qdq": QuantFormat.QDQ, "qoperator": QuantFormat.QOperator}
    activations = {"quint8": QuantType.QUInt8, "qint8": QuantType.QInt8}
    weights = {"qint8": QuantType.QInt8, "quint8": QuantType.QUInt8}
    extra_options = {"ActivationSymmetric": args.activation_symmetric, "WeightSymmetric": True}
    if args.method == "percentile":
        extra_options["CalibPercentile"] = args.percentile
    extra_options.update(json.loads(args.extra_options))

    input_model = args.model
    if not args.skip_preprocess:
        preprocessed = args.out.with_suffix(".preprocessed.onnx")
        # Keep the original FP32 model intact; ORT may fold constants in its copy.
        try:
            quant_pre_process(str(args.model), str(preprocessed), skip_symbolic_shape=True)
            input_model = preprocessed
            print(f"preprocessed -> {preprocessed}", flush=True)
        except Exception as error:  # some split graphs already have sufficient shape info
            print(f"quant_pre_process skipped/failed: {error}", flush=True)

    if args.part == "decoder":
        if not args.latents:
            parser.error("--latents is required for decoder")
        windows = [int(value) for value in args.windows.split(",") if value.strip()]
        reader = DecoderReader(np.load(args.latents), windows, include_full=not args.no_full_window)
        print(f"decoder calibration: {len(reader.feeds)} feeds, windows={windows}, full={not args.no_full_window}", flush=True)
    else:
        if not args.corpus:
            parser.error("--corpus is required for encoder")
        reader = EncoderReader(args.corpus)
        print(f"encoder calibration: {len(reader.feeds)} real-input sentences", flush=True)

    quantize_static(
        str(input_model),
        str(args.out),
        reader,
        quant_format=formats[args.format],
        op_types_to_quantize=[value.strip() for value in args.op_types.split(",") if value.strip()] or None,
        per_channel=args.per_channel,
        reduce_range=False,
        activation_type=activations[args.activation],
        weight_type=weights[args.weight],
        nodes_to_quantize=None,
        nodes_to_exclude=[value.strip() for value in args.exclude.split(",") if value.strip()] or None,
        calibrate_method=methods[args.method],
        extra_options=extra_options,
        calibration_cache_path=str(args.calibration_cache) if args.calibration_cache else None,
    )
    elapsed = time.perf_counter() - started
    model = onnx.load(args.out, load_external_data=False)
    ops = collections.Counter(node.op_type for node in model.graph.node)
    summary = {
        "schema": "shengtan.piper-streaming-quantization/1",
        "part": args.part,
        "sourceModel": str(args.model),
        "sourceSha256": sha256(args.model),
        "output": str(args.out),
        "outputSha256": sha256(args.out),
        "bytes": args.out.stat().st_size,
        "elapsedSeconds": round(elapsed, 3),
        "quantFormat": args.format,
        "activationType": args.activation,
        "weightType": args.weight,
        "perChannel": args.per_channel,
        "calibrationMethod": args.method,
        "extraOptions": extra_options,
        "calibrationFeeds": len(reader.feeds),
        "onnxruntime": ort.__version__,
        "nodes": len(model.graph.node),
        "initializers": len(model.graph.initializer),
        "ops": dict(sorted(ops.items())),
    }
    if args.part == "decoder":
        summary["latents"] = str(args.latents)
        summary["latentsSha256"] = sha256(args.latents)
        summary["windows"] = windows
    else:
        summary["corpus"] = str(args.corpus)
        summary["corpusSha256"] = sha256(args.corpus)
    args.out.with_suffix(args.out.suffix + ".json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: summary[key] for key in ("output", "bytes", "elapsedSeconds", "outputSha256", "ops")}, ensure_ascii=False, indent=2), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
