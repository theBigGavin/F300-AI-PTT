#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd -W)"
NDK="${ANDROID_NDK:-$ROOT/.toolchain/android-sdk/ndk/27.2.12479018}"
LLVM="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
SHERPA_BUILD="$ROOT/tools/native/build/sherpa-armv7"
DEPS="$SHERPA_BUILD/_deps"
OUT="${1:-$ROOT/tools/native/build/asr_fbank_dump}"

"$LLVM/clang++.exe" \
  --target=armv7a-linux-androideabi24 \
  -O3 -DNDEBUG -march=armv7-a -mthumb -flto=thin -fPIC -static-libstdc++ \
  -I"$DEPS/kaldi_native_fbank-src" \
  -I"$DEPS/kissfft-src" \
  "$ROOT/tools/native/asr_fbank_dump.cpp" \
  -L"$SHERPA_BUILD/lib" \
  "$SHERPA_BUILD/lib/libkaldi-native-fbank-core.a" -lkissfft-float \
  -llog -landroid -ldl -lm \
  -o "$OUT"
echo "built $OUT"
