#!/usr/bin/env python3
"""Deterministic ConvTranspose single-operator vectors for ARMv7 device checks."""
import argparse
import json
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper
import onnxruntime as ort

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_DIR = ROOT / ".cache" / "convt-verify" / "cases"


def case(name, cin, cout, kernel, stride, pads, lin, *, dilation=1, group=1,
         output_padding=0, bias=True, batch=1, seed=0):
    return dict(name=name, cin=cin, cout=cout, kernel=kernel, stride=stride,
                pads=pads, lin=lin, dilation=dilation, group=group,
                output_padding=output_padding, bias=bias, batch=batch, seed=seed)


# Hand-picked boundary coverage plus the four real TTS ConvTranspose shapes.
CASES = [
    # VITS/Piper actual kernel parameters (synthetic deterministic tensors).
    case("piper_ups0_lin1", 256, 128, 16, 8, [4, 4], 1, seed=10),
    case("piper_ups0_lin5", 256, 128, 16, 8, [4, 4], 5, seed=11),
    case("piper_ups1_lin7", 128, 64, 16, 8, [4, 4], 7, seed=12),
    case("piper_ups2_lin9", 64, 32, 8, 4, [2, 2], 9, seed=13),
    case("piper_ups2_nobias", 64, 32, 8, 4, [2, 2], 5, bias=False, seed=14),
    # Matcha acoustic decoder shape.
    case("matcha_up_lin3", 256, 256, 4, 2, [1, 1], 3, seed=15),
    case("matcha_up_lin11", 256, 256, 4, 2, [1, 1], 11, seed=16),
    # Padding / dilation / stride phase edge cases.
    case("k1_s1_nopad", 8, 12, 1, 1, [0, 0], 6, seed=20),
    case("k3_s1_pad1", 8, 8, 3, 1, [1, 1], 4, seed=21),
    case("k5_s3_asym_pad", 16, 12, 5, 3, [0, 4], 6, seed=22),
    case("k5_s3_dil2", 16, 12, 5, 3, [3, 2], 7, dilation=2, seed=23),
    case("k7_s4_dil2_opad1", 12, 16, 7, 4, [5, 1], 4, dilation=2, output_padding=1, seed=24),
    case("k7_s4_dil2_opad1_nobias", 12, 16, 7, 4, [5, 1], 4, dilation=2, output_padding=1,
         bias=False, seed=24),
    case("k4_s2_opad1", 8, 8, 4, 2, [1, 0], 5, output_padding=1, seed=25),
    case("k6_s3_batched", 20, 24, 6, 3, [2, 1], 5, batch=2, seed=26),
    case("k2_s1_tail", 4, 4, 2, 1, [0, 0], 1, seed=27),
    case("k7_s2_dil3", 8, 4, 7, 2, [4, 3], 6, dilation=3, seed=28),
    case("k9_s4_dil3", 4, 8, 9, 4, [6, 5], 3, dilation=3, seed=29),
    # Explicitly not eligible for the direct kernel: must use stock fallback.
    case("fallback_group2", 8, 8, 3, 2, [1, 1], 6, group=2, seed=30),
    case("fallback_cout2", 8, 2, 3, 2, [1, 1], 5, seed=31),
    case("fallback_cin6", 6, 8, 3, 2, [0, 1], 5, seed=32),
    case("fallback_stride40", 8, 8, 5, 40, [2, 2], 4, seed=33),
]

# Realistic sequence lengths for stock-vs-candidate latency measurements.
BENCH = [
    case("bench_piper_ups0_lin176", 256, 128, 16, 8, [4, 4], 176, seed=101),
    # Chained real decoder usage: ups0 emits 1408 frames, ups1 11264, ups2 45056.
    case("bench_piper_ups1_lin1408", 128, 64, 16, 8, [4, 4], 1408, seed=102),
    case("bench_piper_ups2_lin11264", 64, 32, 8, 4, [2, 2], 11264, seed=103),
    case("bench_matcha_up_lin152", 256, 256, 4, 2, [1, 1], 152, seed=104),
]


def build(c):
    rng = np.random.default_rng(c["seed"])
    cin, cout, k, g = c["cin"], c["cout"], c["kernel"], c["group"]
    pad_head, pad_tail = c["pads"]
    if c["dilation"] == 1:
        w = rng.uniform(-0.35, 0.35, size=(cin, cout // g, k)).astype(np.float32)
    else:
        # Keep accumulation magnitudes moderate for multi-tap dilated tests.
        w = rng.uniform(-0.12, 0.12, size=(cin, cout // g, k)).astype(np.float32)
    x = rng.uniform(-1.0, 1.0, size=(c["batch"], cin, c["lin"])).astype(np.float32)
    b = rng.uniform(-0.25, 0.25, size=(cout,)).astype(np.float32) if c["bias"] else None
    lout = ((c["lin"] - 1) * c["stride"] + c["output_padding"] + (k - 1) * c["dilation"] + 1
            - pad_head - pad_tail)
    attrs = dict(kernel_shape=[k], strides=[c["stride"]], pads=[pad_head, pad_tail],
                 dilations=[c["dilation"]], group=g)
    if c["output_padding"]:
        attrs["output_padding"] = [c["output_padding"]]
    initializers = [helper.make_tensor("w", TensorProto.FLOAT, list(w.shape), w.tobytes(), raw=True)]
    inputs = ["x", "w"]
    if b is not None:
        initializers.append(helper.make_tensor("b", TensorProto.FLOAT, [cout], b.tobytes(), raw=True))
        inputs.append("b")
    node = helper.make_node("ConvTranspose", inputs, ["y"], **attrs)
    graph = helper.make_graph(
        [node], c["name"],
        [helper.make_tensor_value_info("x", TensorProto.FLOAT, list(x.shape))],
        [helper.make_tensor_value_info("y", TensorProto.FLOAT, [c["batch"], cout, lout])],
        initializer=initializers,
    )
    model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 17)])
    model.ir_version = 8
    onnx.checker.check_model(model)
    return model, x, lout


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, default=DEFAULT_DIR)
    parser.add_argument("--include-bench", action="store_true")
    args = parser.parse_args()
    out = args.out
    out.mkdir(parents=True, exist_ok=True)
    cases = CASES + (BENCH if args.include_bench else [])
    manifest = []
    for c in cases:
        model, x, lout = build(c)
        model_path = out / f"{c['name']}.onnx"
        onnx.save(model, str(model_path))
        x.tofile(out / f"{c['name']}.input.f32")
        options = ort.SessionOptions()
        options.intra_op_num_threads = 4
        sess = ort.InferenceSession(str(model_path), sess_options=options,
                                    providers=["CPUExecutionProvider"])
        y = sess.run(None, {"x": x})[0]
        assert list(y.shape) == [c["batch"], c["cout"], lout], (c["name"], y.shape, lout)
        y.astype(np.float32).tofile(out / f"{c['name']}.ref.f32")
        entry = dict(c)
        entry.update(model=model_path.name, lout=lout, elements=int(y.size),
                     ref_rms=float(np.sqrt(np.mean(y.astype(np.float64) ** 2))),
                     ref_peak=float(np.max(np.abs(y))), ref_nonfinite=int((~np.isfinite(y)).sum()))
        manifest.append(entry)
        print(f"{c['name']:32s} out={list(y.shape)} rms={entry['ref_rms']:.6f} peak={entry['ref_peak']:.6f}")
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
