#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd -W)"
NDK="${ANDROID_NDK:-$ROOT/.toolchain/android-sdk/ndk/27.2.12479018}"
LLVM="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
OUT="${1:-$ROOT/tools/native/build/asr_sherpa_runner}"

"$LLVM/clang.exe" \
  --target=armv7a-linux-androideabi24 \
  -O2 -DNDEBUG -march=armv7-a -mthumb -fPIC \
  -I"$ROOT/.cache/sherpa-onnx-v2.0.4-src" \
  "$ROOT/tools/native/asr_sherpa_runner.c" \
  -L"$ROOT/app/src/main/jniLibs/armeabi-v7a" \
  -lsherpa-onnx-c-api -lonnxruntime -llog -landroid -ldl -lm \
  -o "$OUT"
echo "built $OUT"
