// ARMv7 LayerNorm NEON candidate correctness + microbenchmark (vs the scalar Welford fallback
// used by ORT when MlasLayerNormF32 has no platform kernel).
#include "layernorm_neon32.h"

#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <vector>

using Clock = std::chrono::steady_clock;
static double NowMs() { return std::chrono::duration<double, std::milli>(Clock::now().time_since_epoch()).count(); }

static void ScalarRef(const float* X, const float* Scale, const float* Bias, float* Y, float* mean_out,
                      float* inv_out, size_t N, float eps, bool simplified) {
  float mean = 0.0f, std_dev = 0.0f;
  if (simplified) {
    float sum_sq = 0.0f;
    for (size_t h = 0; h < N; ++h) { Y[h] = X[h]; sum_sq += X[h] * X[h]; }
    std_dev = std::sqrt(sum_sq / static_cast<float>(N) + eps);
  } else {
    float M2 = 0.0f;
    for (size_t h = 0; h < N; ++h) {
      Y[h] = X[h];
      float delta = X[h] - mean;
      mean += delta / static_cast<float>(h + 1);
      float delta2 = X[h] - mean;
      M2 += delta * delta2;
    }
    std_dev = std::sqrt(M2 / static_cast<float>(N) + eps);
  }
  for (size_t h = 0; h < N; ++h) {
    if (simplified) Y[h] = Y[h] / std_dev * Scale[h];
    else if (Bias == nullptr) Y[h] = (Y[h] - mean) / std_dev * Scale[h];
    else Y[h] = (Y[h] - mean) / std_dev * Scale[h] + Bias[h];
  }
  if (mean_out) *mean_out = mean;
  if (inv_out) *inv_out = 1.0f / std_dev;
}

int main(int argc, char** argv) {
  const int repeats = argc >= 2 ? std::max(1, std::atoi(argv[1])) : 20;
  const std::vector<size_t> sizes = {320, 560, 1280, 321};
  std::mt19937 rng(12345);
  std::normal_distribution<float> dist(0.0f, 1.0f);
  bool all_ok = true;
  for (size_t N : sizes) {
    const size_t rows = (N == 1280 ? 13 : (N == 560 ? 3 : 79));
    std::vector<float> X(rows * N), S(N), B(N);
    for (auto& v : X) v = dist(rng);
    for (size_t i = 0; i < N; ++i) { S[i] = 0.9f + 0.02f * static_cast<float>(i % 13); B[i] = 0.01f * static_cast<float>(static_cast<int>(i % 7) - 3); }
    for (int mode = 0; mode < 4; ++mode) {
      const bool simplified = (mode & 1) != 0;
      const bool has_bias = (mode & 2) == 0;
      std::vector<float> ref(rows * N), got(rows * N);
      float rmean, rinv, gmean, ginv;
      for (size_t r = 0; r < rows; ++r) {
        ScalarRef(X.data() + r * N, S.data(), has_bias ? B.data() : nullptr, ref.data() + r * N, &rmean, &rinv, N, 1e-5f, simplified);
        f300_ln::MlasLayerNormF32Neon32(X.data() + r * N, S.data(), has_bias ? B.data() : nullptr, got.data() + r * N, &gmean, &ginv, N, 1e-5f, simplified);
      }
      double max_abs = 0.0, max_rel = 0.0;
      for (size_t i = 0; i < ref.size(); ++i) {
        const double a = std::fabs(static_cast<double>(got[i]) - ref[i]);
        if (a > max_abs) max_abs = a;
        const double rel = a / std::max(1e-6, std::fabs(static_cast<double>(ref[i])));
        if (rel > max_rel) max_rel = rel;
      }
      const bool ok = max_abs < 2e-4 && std::fabs(ginv - rinv) < 1e-3 * std::max(1.0f, std::fabs(rinv));
      if (!ok) all_ok = false;
      // Timing: rows × repeated calls.
      double t_ref = 0.0, t_neon = 0.0;
      for (int rep = 0; rep < repeats; ++rep) {
        double t0 = NowMs();
        for (size_t r = 0; r < rows; ++r) ScalarRef(X.data() + r * N, S.data(), has_bias ? B.data() : nullptr, ref.data() + r * N, &rmean, &rinv, N, 1e-5f, simplified);
        t_ref += NowMs() - t0;
        t0 = NowMs();
        for (size_t r = 0; r < rows; ++r) f300_ln::MlasLayerNormF32Neon32(X.data() + r * N, S.data(), has_bias ? B.data() : nullptr, got.data() + r * N, &gmean, &ginv, N, 1e-5f, simplified);
        t_neon += NowMs() - t0;
      }
      std::printf("{\"N\":%zu,\"rows\":%zu,\"simplified\":%s,\"bias\":%s,\"ok\":%s,\"maxAbs\":%.3g,\"maxRel\":%.3g,\"scalarMs\":%.3f,\"neonMs\":%.3f,\"speedup\":%.2f}\n",
                  N, rows, simplified ? "true" : "false", has_bias ? "true" : "false", ok ? "true" : "false", max_abs, max_rel,
                  t_ref / repeats, t_neon / repeats, t_ref / t_neon);
    }
  }
  return all_ok ? 0 : 1;
}
