#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd -W)"
NDK="${ANDROID_NDK:-$ROOT/.toolchain/android-sdk/ndk/27.2.12479018}"
LLVM="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
# Headers from the official 1.28.x package; linked against the exact production libonnxruntime.so
# shipped in app/src/main/jniLibs (custom ARMv7 NEON build).
ORT_HEADERS="${ORT_HEADERS:-$ROOT/.cache/onnxruntime-1.28.2}"
OUT="${1:-$ROOT/tools/native/build/asr_stage_profiler}"

"$LLVM/clang++.exe" \
  --target=armv7a-linux-androideabi24 \
  -O3 -DNDEBUG -march=armv7-a -mthumb -flto=thin -fPIC -static-libstdc++ \
  -I"$ORT_HEADERS" \
  "$ROOT/tools/native/asr_stage_profiler.cpp" \
  -L"$ROOT/app/src/main/jniLibs/armeabi-v7a" \
  -lonnxruntime -llog -landroid -ldl -lm \
  -o "$OUT"
echo "built $OUT"
