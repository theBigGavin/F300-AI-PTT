"""Create a test-only Matcha acoustic model with standard ONNX dynamic quantization.

The Vocos vocoder and production model are deliberately left unchanged.
Run with the isolated environment in .cache/onnx-venv.
"""
from pathlib import Path
import argparse
import json

import onnx
from onnxruntime.quantization import QuantType, quantize_dynamic


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    quantize_dynamic(
        model_input=args.input,
        model_output=args.output,
        op_types_to_quantize=["MatMul", "Gemm"],
        per_channel=True,
        reduce_range=False,
        weight_type=QuantType.QInt8,
        extra_options={"WeightSymmetric": True},
    )
    quantized = onnx.load(args.output)
    onnx.checker.check_model(quantized)
    report = {
        "input": str(args.input),
        "output": str(args.output),
        "inputBytes": args.input.stat().st_size,
        "outputBytes": args.output.stat().st_size,
        "quantizedOps": ["MatMul", "Gemm"],
        "weightType": "QInt8",
        "perChannel": True,
        "checker": "passed",
    }
    args.output.with_suffix(".quantization.json").write_text(
        json.dumps(report, indent=2), encoding="utf-8"
    )
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
