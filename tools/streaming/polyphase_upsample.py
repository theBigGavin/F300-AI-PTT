#!/usr/bin/env python3
"""Replace 1-D ConvTranspose(k=2*stride, pad=stride/2) with polyphase MatMuls.

For stride s, pad p=s/2, kernel k=2s, the transposed convolution maps
[N,Cin,L] -> [N,Cout,L*s].  Output phase r at time t is

  sum_c X[t,c] * W[c,o,r+p]
  + sum_c X[t-1,c] * W[c,o,s+r+p]   (r < p)
  or
  + sum_c X[t+1,c] * W[c,o,r-p]     (r >= p)

plus bias.  Each half is therefore one dense MatMul on an adjacent-pair view
of the input.  This exposes the large upsampling projections to ORT's GEMM /
quantized MatMul kernels instead of the slow generic FP32 ConvTranspose path.
"""

from __future__ import annotations

import argparse
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper


def replace_conv_transpose(graph: onnx.GraphProto, node: onnx.NodeProto) -> list[onnx.NodeProto]:
    attrs = {a.name: helper.get_attribute_value(a) for a in node.attribute}
    if attrs.get("group", 1) != 1 or attrs.get("dilations", [1]) != [1]:
        raise ValueError(f"unsupported grouped/dilated ConvTranspose: {node.name}")
    stride = attrs["strides"][0]
    pads = attrs["pads"]
    kernel = attrs["kernel_shape"][0]
    if len(attrs["strides"]) != 1 or len(pads) != 2 or pads[0] != pads[1]:
        raise ValueError(f"not a symmetric 1-D ConvTranspose: {node.name}")
    if kernel != 2 * stride or pads[0] * 2 != stride or stride % 2:
        raise ValueError(f"polyphase rewrite expects k=2s and pad=s/2, got k={kernel}, s={stride}, pad={pads}")
    initializer = {t.name: t for t in graph.initializer}
    weight = numpy_helper.to_array(initializer[node.input[1]]).astype(np.float32)
    bias = numpy_helper.to_array(initializer[node.input[2]]).astype(np.float32)
    cin, cout, kw = weight.shape
    if kw != kernel:
        raise ValueError("weight kernel mismatch")
    half = stride // 2
    # First half phases r=0..p-1: [center X[t], previous X[t-1]].
    w_prev = np.zeros((2 * cin, half * cout), dtype=np.float32)
    # Second half phases r=p..s-1: [center X[t], next X[t+1]].
    w_next = np.zeros((2 * cin, half * cout), dtype=np.float32)
    for r in range(half):
        # phase r: center tap k=r+p, previous-neighbour tap k=s+r+p
        w_prev[:cin, r * cout:(r + 1) * cout] = weight[:, :, r + pads[0]]
        w_prev[cin:, r * cout:(r + 1) * cout] = weight[:, :, stride + r + pads[0]]
        # phase r+p: center tap k=(r+p)+p=s+r, next-neighbour tap k=r
        w_next[:cin, r * cout:(r + 1) * cout] = weight[:, :, stride + r]
        w_next[cin:, r * cout:(r + 1) * cout] = weight[:, :, r]

    prefix = f"__poly_{node.name.replace('/', '_').strip('_')}"
    generated: list[onnx.NodeProto] = []

    def init(name: str, array: np.ndarray) -> str:
        graph.initializer.append(numpy_helper.from_array(array, name))
        return name

    def emit(op: str, inputs: list[str], outputs: list[str], name: str, **kwargs) -> None:
        generated.append(helper.make_node(op, inputs, outputs, name=f"{prefix}_{name}", **kwargs))

    wprev_name = init(f"{prefix}_wprev", w_prev)
    wnext_name = init(f"{prefix}_wnext", w_next)
    axes0 = init(f"{prefix}_axes0", np.array([0], dtype=np.int64))
    axes1 = init(f"{prefix}_axes1", np.array([1], dtype=np.int64))
    step1 = init(f"{prefix}_step1", np.array([1], dtype=np.int64))
    start0 = init(f"{prefix}_start0", np.array([0], dtype=np.int64))
    start1 = init(f"{prefix}_start1", np.array([1], dtype=np.int64))
    endneg1 = init(f"{prefix}_endneg1", np.array([-1], dtype=np.int64))
    endmax = init(f"{prefix}_endmax", np.array([2**62], dtype=np.int64))
    padprev = init(f"{prefix}_padprev", np.array([1, 0, 0, 0], dtype=np.int64))
    # ONNX Pad layout for rank-2 [begin_dim0, begin_dim1, end_dim0, end_dim1].
    padnext = init(f"{prefix}_padnext", np.array([0, 0, 1, 0], dtype=np.int64))
    shape_half = init(f"{prefix}_shapehalf", np.array([-1, half, cout], dtype=np.int64))
    shape_out = init(f"{prefix}_shapeout", np.array([1, cout, -1], dtype=np.int64))

    x = node.input[0]
    out = node.output[0]
    # NCL -> [L,Cin]
    emit("Transpose", [x], [f"{prefix}_xt4"], "transpose_in", perm=[0, 2, 1])
    emit("Squeeze", [f"{prefix}_xt4", axes0], [f"{prefix}_xt"], "squeeze_batch")
    # Previous-neighbour view: pad one zero row at the beginning, drop the final original row.
    emit("Pad", [f"{prefix}_xt", padprev], [f"{prefix}_xprev_pad"], "pad_prev", mode="constant")
    emit("Slice", [f"{prefix}_xprev_pad", start0, endneg1, axes0, step1], [f"{prefix}_xprev"], "slice_prev")
    # Next-neighbour view: append one zero row, drop the first original row.
    emit("Pad", [f"{prefix}_xt", padnext], [f"{prefix}_xnext_pad"], "pad_next", mode="constant")
    emit("Slice", [f"{prefix}_xnext_pad", start1, endmax, axes0, step1], [f"{prefix}_xnext"], "slice_next")
    # Dense projections for both phase halves.
    emit("Concat", [f"{prefix}_xt", f"{prefix}_xprev"], [f"{prefix}_pair_prev"], "concat_prev", axis=1)
    emit("MatMul", [f"{prefix}_pair_prev", wprev_name], [f"{prefix}_y_prev_flat"], "matmul_prev")
    emit("Reshape", [f"{prefix}_y_prev_flat", shape_half], [f"{prefix}_y_prev"], "reshape_prev")
    emit("Concat", [f"{prefix}_xt", f"{prefix}_xnext"], [f"{prefix}_pair_next"], "concat_next", axis=1)
    emit("MatMul", [f"{prefix}_pair_next", wnext_name], [f"{prefix}_y_next_flat"], "matmul_next")
    emit("Reshape", [f"{prefix}_y_next_flat", shape_half], [f"{prefix}_y_next"], "reshape_next")
    emit("Concat", [f"{prefix}_y_prev", f"{prefix}_y_next"], [f"{prefix}_y_phases"], "concat_phases", axis=1)
    emit("Add", [f"{prefix}_y_phases", node.input[2]], [f"{prefix}_y_bias"], "add_bias")
    # [L,s,Cout] -> [Cout,L,s] -> [1,Cout,L*s], matching ConvTranspose's NCL layout.
    emit("Transpose", [f"{prefix}_y_bias"], [f"{prefix}_y_cls"], "transpose_out", perm=[2, 0, 1])
    emit("Reshape", [f"{prefix}_y_cls", shape_out], [out], "reshape_out")
    return generated


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    model = onnx.load(str(args.input))
    graph = model.graph
    replaced = []
    nodes: list[onnx.NodeProto] = []
    removed_weights = set()
    for node in graph.node:
        if node.op_type == "ConvTranspose":
            nodes.extend(replace_conv_transpose(graph, node))
            removed_weights.add(node.input[1])
            replaced.append(node.name)
        else:
            nodes.append(node)
    del graph.node[:]
    graph.node.extend(nodes)
    kept = [t for t in graph.initializer if t.name not in removed_weights]
    del graph.initializer[:]
    graph.initializer.extend(kept)
    onnx.checker.check_model(model, full_check=False)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    onnx.save(model, str(args.output))
    print(f"replaced {len(replaced)} ConvTranspose: {replaced}; -> {args.output} ({args.output.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
