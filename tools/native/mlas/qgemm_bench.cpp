// Standalone ARMv7 QGEMM (U8 x S8) microbenchmark for the shapes used by Paraformer.
// Uses the same MLAS APIs as ORT DynamicQuantizeMatMul::ComputeCommon (packed B, per-column
// scales, zero points, MLAS_QGEMM_SCALE_BIAS_OUTPUT_PROCESSOR) and checks against a naive reference.
#include "mlas.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <vector>

using Clock = std::chrono::steady_clock;

static double NowMs() {
  return std::chrono::duration<double, std::milli>(Clock::now().time_since_epoch()).count();
}

struct Shape {
  size_t M, K, N;
};

static bool RunShape(const Shape& s, int repeats, bool check) {
  const size_t M = s.M, K = s.K, N = s.N;
  std::mt19937 rng(static_cast<uint32_t>(M * 131 + K * 17 + N));
  std::vector<uint8_t> A(M * K);
  std::vector<int8_t> B(K * N);
  for (auto& v : A) v = static_cast<uint8_t>(rng() & 0xff);
  for (auto& v : B) v = static_cast<int8_t>(rng() & 0xff);
  const uint8_t zpA = 13;
  const uint8_t zpB0 = 0;  // symmetric int8 weights (per-tensor zero point 0)
  std::vector<float> scale(N);
  for (size_t j = 0; j < N; ++j) scale[j] = 0.0001f + 0.001f * static_cast<float>(j % 17);
  std::vector<float> bias(N);
  for (size_t j = 0; j < N; ++j) bias[j] = 0.01f * static_cast<float>(static_cast<int>(j % 11) - 5);

  const size_t packed_size = MlasGemmPackBSize(N, K, false, true, nullptr);
  std::vector<uint8_t> packed(packed_size, 0);
  MlasGemmPackB(N, K, reinterpret_cast<const uint8_t*>(B.data()), N, false, true, packed.data());

  std::vector<float> out(M * N, 0.0f);
  MLAS_GEMM_QUANT_SHAPE_PARAMS shape;
  shape.M = M;
  shape.N = N;
  shape.K = K;
  shape.AIsSigned = false;
  shape.BIsSigned = true;
  MLAS_QGEMM_SCALE_BIAS_OUTPUT_PROCESSOR proc(out.data(), N, scale.data(), bias.data(),
                                              MLAS_QGEMM_OUTPUT_MODE::ZeroMode,
                                              MLAS_QUANTIZATION_GRANULARITY::PerColumn);
  MLAS_GEMM_QUANT_DATA_PARAMS data;
  data.A = A.data();
  data.lda = K;
  data.ZeroPointA = zpA;
  data.B = packed.data();
  data.ldb = N;
  data.ZeroPointB = &zpB0;
  data.PerColumnZeroPoints = false;
  data.BIsPacked = true;
  data.C = reinterpret_cast<int32_t*>(out.data());
  data.ldc = N;
  data.OutputProcessor = &proc;

  // Warm-up + correctness check against a naive integer reference.
  MlasGemmBatch(shape, &data, 1, nullptr);
  bool ok = true;
  double max_rel = 0.0;
  if (check) {
    for (size_t i = 0; i < M && ok; ++i) {
      for (size_t j = 0; j < N; ++j) {
        int64_t acc = 0;
        for (size_t k = 0; k < K; ++k) {
          acc += (static_cast<int32_t>(A[i * K + k]) - static_cast<int32_t>(zpA)) *
                 static_cast<int32_t>(B[k * N + j]);
        }
        const float expected = static_cast<float>(acc) * scale[j] + bias[j];
        const float actual = out[i * N + j];
        const double denom = std::max(1.0, std::fabs(static_cast<double>(expected)));
        const double rel = std::fabs(static_cast<double>(actual) - static_cast<double>(expected)) / denom;
        if (rel > max_rel) max_rel = rel;
        if (rel > 1e-4) {
          std::printf("MISMATCH M=%zu K=%zu N=%zu i=%zu j=%zu expected=%.6f actual=%.6f rel=%.3g\n",
                      M, K, N, i, j, expected, actual, rel);
          ok = false;
          break;
        }
      }
    }
  }
  double best = 1e9, total = 0.0;
  for (int r = 0; r < repeats; ++r) {
    const double t0 = NowMs();
    MlasGemmBatch(shape, &data, 1, nullptr);
    const double ms = NowMs() - t0;
    total += ms;
    if (ms < best) best = ms;
  }
  const double gflops = (2.0 * M * N * K) / (best * 1e6);
  std::printf("{\"M\":%zu,\"K\":%zu,\"N\":%zu,\"bestMs\":%.3f,\"avgMs\":%.3f,\"gflops\":%.2f,\"check\":%s,\"maxRel\":%.3g}\n",
              M, K, N, best, total / repeats, gflops, check ? (ok ? "ok" : "FAIL") : "skip", max_rel);
  return ok;
}

int main(int argc, char** argv) {
  const int repeats = argc >= 2 ? std::max(1, std::atoi(argv[1])) : 5;
  const bool check = argc >= 3 ? std::atoi(argv[2]) != 0 : true;
  const std::vector<Shape> shapes = {
      {94, 320, 1280}, {94, 1280, 320}, {94, 320, 960}, {94, 320, 320},
      {30, 320, 1280}, {30, 1280, 320}, {30, 320, 320}, {1, 1280, 320},
  };
  bool all_ok = true;
  for (const auto& s : shapes) all_ok = RunShape(s, repeats, check) && all_ok;
  return all_ok ? 0 : 1;
}
