#!/usr/bin/env python3
"""Generate reviewable patches for the verified F300 native optimizations."""

import difflib
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "tools" / "native" / "patches"
ORT_VERSION = "1.28.2"
ORT_ARCHIVE = ROOT / ".cache" / f"onnxruntime-{ORT_VERSION}.zip"
ORT_SOURCE = ROOT / ".cache" / f"onnxruntime-{ORT_VERSION}"


def lines(text: str) -> list[str]:
    return text.splitlines(keepends=True)


def unified(path: str, before: str | None, after: str) -> str:
    source = "/dev/null" if before is None else f"a/{path}"
    target = f"b/{path}"
    header = f"diff --git a/{path} b/{path}\n"
    if before is None:
        header += "new file mode 100644\n"
    return header + "".join(difflib.unified_diff(
        lines(before or ""), lines(after), fromfile=source, tofile=target,
    ))


def ort_original(relative: str) -> str | None:
    member = f"onnxruntime-{ORT_VERSION}/{relative}"
    with zipfile.ZipFile(ORT_ARCHIVE) as archive:
        try:
            return archive.read(member).decode("utf-8")
        except KeyError:
            return None


def generate_ort_patch() -> None:
    relatives = (
        "cmake/onnxruntime_mlas.cmake",
        "onnxruntime/core/mlas/lib/arm/sgemmc.cpp",
        "onnxruntime/core/mlas/lib/arm/sgemm_3x16.cpp",
        "onnxruntime/core/mlas/lib/qladd.cpp",
        "onnxruntime/core/mlas/lib/qlmul.cpp",
        "onnxruntime/core/mlas/lib/quantize.cpp",
        "onnxruntime/core/mlas/lib/layernorm.cpp",
        "onnxruntime/core/providers/cpu/activation/activations.cc",
        "onnxruntime/core/providers/cpu/activation/activations.h",
        "onnxruntime/core/providers/cpu/math/element_wise_ops.cc",
        "onnxruntime/core/providers/cpu/nn/conv_transpose.cc",
    )
    patch = "".join(unified(
        relative,
        ort_original(relative),
        (ORT_SOURCE / relative).read_text(encoding="utf-8"),
    ) for relative in relatives)
    (OUTPUT / f"onnxruntime-{ORT_VERSION}-armv7-neon.patch").write_text(
        patch, encoding="utf-8", newline="\n",
    )


def generate_rfft_patch() -> None:
    relative = "kaldi-native-fbank/csrc/rfft.cc"
    before = (ROOT / ".cache" / "native-candidates" / "rfft-baseline.cc").read_text(encoding="utf-8")
    after = (ROOT / "tools" / "native" / "build" / "sherpa-armv7" / "_deps" /
             "kaldi_native_fbank-src" / relative).read_text(encoding="utf-8")
    (OUTPUT / "kaldi-native-fbank-rfft-plan.patch").write_text(
        unified(relative, before, after), encoding="utf-8", newline="\n",
    )


def main() -> None:
    OUTPUT.mkdir(parents=True, exist_ok=True)
    generate_ort_patch()
    generate_rfft_patch()


if __name__ == "__main__":
    main()
