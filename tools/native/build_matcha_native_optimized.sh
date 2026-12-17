#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd -W)"
PATCHES="$ROOT/tools/native/patches"
ORT_SRC="$ROOT/.cache/onnxruntime-1.28.2"
ORT_BUILD="$ROOT/tools/native/build/onnxruntime-armv7-neon-1.28.2"
FBANK_SRC="$ROOT/tools/native/build/sherpa-armv7/_deps/kaldi_native_fbank-src"
SHERPA_BUILD="$ROOT/tools/native/build/sherpa-armv7"
SDK="$ROOT/.toolchain/android-sdk"
NDK="$SDK/ndk/27.2.12479018"
CMAKE="$ROOT/.toolchain/cmake-3.31.10-windows-x86_64/bin/cmake.exe"
CTEST="$ROOT/.toolchain/cmake-3.31.10-windows-x86_64/bin/ctest.exe"
NINJA="$SDK/cmake/3.22.1/bin/ninja.exe"
LLVM="$NDK/toolchains/llvm/prebuilt/windows-x86_64"
OUTPUT="$ROOT/tools/native/out/armeabi-v7a"
PROXY_URL="${PROXY_URL:-http://127.0.0.1:7890}"
# Dependency sources live below the app repository but are not Git worktrees.
# Stop Git from applying paths against the parent repository instead.
export GIT_CEILING_DIRECTORIES="$ROOT"

apply_patch() {
  local source_dir="$1"
  local patch="$2"
  if git -C "$source_dir" apply --check "$patch" 2>/dev/null; then
    git -C "$source_dir" apply "$patch"
  elif git -C "$source_dir" apply --reverse --check "$patch" 2>/dev/null; then
    printf 'Already applied: %s\n' "$patch"
  else
    printf 'Patch does not match source: %s\n' "$patch" >&2
    return 1
  fi
}

apply_patch "$ORT_SRC" "$PATCHES/onnxruntime-1.28.2-armv7-neon.patch"
apply_patch "$FBANK_SRC" "$PATCHES/kaldi-native-fbank-rfft-plan.patch"

export PATH="$ROOT/.toolchain/cmake-3.31.10-windows-x86_64/bin:$SDK/cmake/3.22.1/bin:$PATH"
export HTTP_PROXY="$PROXY_URL" HTTPS_PROXY="$PROXY_URL" http_proxy="$PROXY_URL" https_proxy="$PROXY_URL"
python "$ORT_SRC/tools/ci_build/build.py" \
  --update --android --android_abi armeabi-v7a --android_api 24 \
  --android_sdk_path "$SDK" --android_ndk_path "$NDK" \
  --path_to_protoc_exe "$ROOT/.cache/protoc-21.12/bin/protoc.exe" \
  --cmake_path "$CMAKE" --ctest_path "$CTEST" --cmake_generator Ninja \
  --cmake_extra_defines "CMAKE_MAKE_PROGRAM=$NINJA" \
  --config Release --build_shared_lib --use_nnapi \
  --build_dir "$ORT_BUILD" --skip_tests --parallel 4
MSYS2_ARG_CONV_EXCL='*' "$CMAKE" --build "$ORT_BUILD/Release" --target onnxruntime -j 4
MSYS2_ARG_CONV_EXCL='*' "$CMAKE" --build "$SHERPA_BUILD" --target sherpa-onnx-jni -j 4

mkdir -p "$OUTPUT"
cp "$ORT_BUILD/Release/libonnxruntime.so" "$OUTPUT/libonnxruntime.so"
cp "$SHERPA_BUILD/lib/libsherpa-onnx-jni.so" "$OUTPUT/libsherpa-onnx-jni.so"
"$LLVM/bin/llvm-strip.exe" --strip-unneeded "$OUTPUT/libsherpa-onnx-jni.so"
sha256sum "$OUTPUT/libonnxruntime.so" "$OUTPUT/libsherpa-onnx-jni.so"
