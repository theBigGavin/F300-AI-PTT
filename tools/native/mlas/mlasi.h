// Minimal ARM-only MLAS declarations for the isolated microbenchmark.
#pragma once

#include <arm_neon.h>

#include <cstddef>

#define MLASCALL

size_t MLASCALL MlasSgemmKernelZeroBaseline(
    const float* A, const float* B, float* C, size_t CountK, size_t CountM,
    size_t CountN, size_t lda, size_t ldc, float alpha);
size_t MLASCALL MlasSgemmKernelAddBaseline(
    const float* A, const float* B, float* C, size_t CountK, size_t CountM,
    size_t CountN, size_t lda, size_t ldc, float alpha);

size_t MLASCALL MlasSgemmKernelZero3x16(
    const float* A, const float* B, float* C, size_t CountK, size_t CountM,
    size_t CountN, size_t lda, size_t ldc, float alpha);
size_t MLASCALL MlasSgemmKernelAdd3x16(
    const float* A, const float* B, float* C, size_t CountK, size_t CountM,
    size_t CountN, size_t lda, size_t ldc, float alpha);
