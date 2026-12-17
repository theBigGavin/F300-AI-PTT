#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd -W)"
OUTPUT_NAME="${1:-matcha_stage_profiler_post}"
NDK="${ANDROID_NDK:-$ROOT/.toolchain/android-sdk/ndk/27.2.12479018}"
LLVM="$NDK/toolchains/llvm/prebuilt/windows-x86_64"
DEPS="$ROOT/tools/native/build/sherpa-armv7/_deps"
ORT="${ONNXRUNTIME_DIR:-$ROOT/.cache/onnxruntime-official-1.28.0}"
FBANK_LIB="${FBANK_LIB:-$ROOT/tools/native/build/sherpa-armv7/lib/libkaldi-native-fbank-core.a}"

MSYS2_ARG_CONV_EXCL='*' "$LLVM/bin/clang++.exe" \
  --target=armv7a-linux-androideabi24 \
  -O3 -DNDEBUG -march=armv7-a -mthumb -flto=thin -fPIC -static-libstdc++ \
  -I"$ORT/headers" \
  -I"$DEPS/kaldi_native_fbank-src" \
  -I"$DEPS/kissfft-src" \
  "$ROOT/tools/native/matcha_stage_profiler.cpp" \
  -L"$ORT/jni/armeabi-v7a" \
  -L"$ROOT/tools/native/build/sherpa-armv7/lib" \
  "$FBANK_LIB" -lkissfft-float -lonnxruntime \
  -llog -landroid -ldl -lm \
  -o "$ROOT/tools/native/build/$OUTPUT_NAME"
