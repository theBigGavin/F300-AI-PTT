#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd -W)"
NDK="${ANDROID_NDK:-$ROOT/.toolchain/android-sdk/ndk/27.2.12479018}"
LLVM="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
MLAS_INC="$ROOT/.cache/onnxruntime-1.28.2/onnxruntime/core/mlas/inc"
MLAS_LIB="${MLAS_LIB:-$ROOT/tools/native/build/onnxruntime-armv7-neon-1.28.2/Release/libonnxruntime_mlas.a}"
SRC="${SRC:-$ROOT/tools/native/mlas/qgemm_bench.cpp}"
OUT="${1:-$ROOT/tools/native/build/qgemm_bench}"

"$LLVM/clang++.exe" \
  --target=armv7a-linux-androideabi24 \
  -O3 -DNDEBUG -march=armv7-a -mthumb -flto=thin -fPIC -static-libstdc++ \
  -I"$MLAS_INC" \
  "$SRC" \
  "$MLAS_LIB" \
  "$ROOT/tools/native/build/onnxruntime-armv7-neon-1.28.2/Release/libonnxruntime_common.a" \
  "$ROOT/tools/native/build/onnxruntime-armv7-neon-1.28.2/Release/_deps/pytorch_cpuinfo-build/libcpuinfo.a" \
  -llog -landroid -ldl -lm \
  -o "$OUT"
echo "built $OUT"
