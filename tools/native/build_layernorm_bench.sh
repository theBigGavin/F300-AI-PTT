#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd -W)"
NDK="${ANDROID_NDK:-$ROOT/.toolchain/android-sdk/ndk/27.2.12479018}"
LLVM="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
OUT="${1:-$ROOT/tools/native/build/layernorm_bench}"

"$LLVM/clang++.exe" \
  --target=armv7a-linux-androideabi24 \
  -O3 -DNDEBUG -march=armv7-a -mthumb -mfpu=neon-vfpv4 -mfloat-abi=softfp -fPIC -static-libstdc++ \
  -I"$ROOT/tools/native/mlas" \
  "$ROOT/tools/native/mlas/layernorm_bench.cpp" -lm \
  -o "$OUT"
echo "built $OUT"
