// Cache-resident panel benchmark for ARMv7 SGEMM microkernels.
// The previous microbenchmark streamed a multi-megabyte packed B once per row group, which mostly
// measured DRAM bandwidth. MLAS actually calls the kernel on a packed B panel of CountN=128,
// CountK=128 (64 KiB) reused across all M rows. This harness measures that compute-bound shape.
#include "mlasi.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <iomanip>
#include <iostream>
#include <random>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;
using Candidate = size_t (*)(const float*, const float*, float*, size_t, size_t,
                             size_t, size_t, size_t, float);

void PackB(const std::vector<float>& source, size_t k, size_t n,
           std::vector<float>* packed) {
    packed->assign(((n + 15) / 16) * k * 16, 0.0f);
    for (size_t column = 0; column < n; column += 16) {
        for (size_t row = 0; row < k; ++row) {
            const size_t count = std::min(size_t(16), n - column);
            std::copy_n(source.data() + row * n + column, count,
                        packed->data() + (column / 16) * k * 16 + row * 16);
        }
    }
}

double Run(size_t m, size_t k, size_t n, int repeats, Candidate candidate,
           const std::vector<float>& a, const std::vector<float>& packed,
           std::vector<float>* c) {
    // Warm caches and branch predictors.
    std::fill(c->begin(), c->end(), 0.0f);
    size_t row = 0;
    while (row < m) {
        const size_t handled = candidate(a.data() + row * k, packed.data(),
                                         c->data() + row * n, k, m - row, n, k, n, 1.0f);
        if (handled == 0) return -1;
        row += handled;
    }
    const auto started = Clock::now();
    for (int r = 0; r < repeats; ++r) {
        row = 0;
        while (row < m) {
            row += candidate(a.data() + row * k, packed.data(),
                             c->data() + row * n, k, m - row, n, k, n, 1.0f);
        }
    }
    return std::chrono::duration<double, std::milli>(Clock::now() - started).count();
}

bool RunBaseline(const float* a, const float* b, float* c, size_t rows) {
    size_t row = 0;
    while (row < rows) {
        row += MlasSgemmKernelZeroBaseline(a + row * 128, b, c + row * 128,
                                           128, rows - row, 128, 128, 128, 1.0f);
    }
    return true;
}

void Bench(size_t m, size_t k, size_t n, int repeats) {
    std::mt19937 rng(static_cast<uint32_t>(m + k * 7 + n * 13));
    std::uniform_real_distribution<float> dist(-1.0f, 1.0f);
    std::vector<float> a(m * k), b(k * n), packed;
    for (auto& v : a) v = dist(rng);
    for (auto& v : b) v = dist(rng);
    PackB(b, k, n, &packed);
    std::vector<float> baseline(m * n), candidate(m * n);

    // Correctness against the production baseline for the full panel.
    {
        size_t row = 0;
        while (row < m) {
            row += MlasSgemmKernelZeroBaseline(a.data() + row * k, packed.data(),
                                               baseline.data() + row * n, k,
                                               m - row, n, k, n, 1.0f);
        }
        row = 0;
        while (row < m) {
            row += MlasSgemmKernelZero3x16(a.data() + row * k, packed.data(),
                                           candidate.data() + row * n, k,
                                           m - row, n, k, n, 1.0f);
        }
    }
    bool exact = std::memcmp(baseline.data(), candidate.data(),
                             baseline.size() * sizeof(float)) == 0;
    double maxAbs = 0.0;
    for (size_t i = 0; i < baseline.size(); ++i) {
        maxAbs = std::max(maxAbs, std::abs(double(baseline[i]) - candidate[i]));
    }

    // Alternate implementations to reduce thermal drift.
    double base = 0.0, cand = 0.0;
    const int rounds = 5;
    for (int round = 0; round < rounds; ++round) {
        if (round & 1) {
            cand += Run(m, k, n, repeats, MlasSgemmKernelZero3x16, a, packed, &candidate);
            base += Run(m, k, n, repeats, MlasSgemmKernelZeroBaseline, a, packed, &baseline);
        } else {
            base += Run(m, k, n, repeats, MlasSgemmKernelZeroBaseline, a, packed, &baseline);
            cand += Run(m, k, n, repeats, MlasSgemmKernelZero3x16, a, packed, &candidate);
        }
    }
    base /= rounds;
    cand /= rounds;
    const double flops = 2.0 * m * k * n * repeats;
    std::cout << std::fixed << std::setprecision(3)
              << "{\"M\":" << m << ",\"K\":" << k << ",\"N\":" << n
              << ",\"repeats\":" << repeats << ",\"bitwiseEqual\":" << (exact ? "true" : "false")
              << ",\"maxAbsDiff\":" << std::scientific << maxAbs << std::fixed
              << ",\"baselineMs\":" << base << ",\"candidateMs\":" << cand
              << ",\"speedup\":" << base / cand
              << ",\"baselineGflops\":" << flops / (base * 1e6)
              << ",\"candidateGflops\":" << flops / (cand * 1e6) << "}\n";
}
}  // namespace

int main(int argc, char** argv) {
    const int repeats = argc > 1 ? std::max(1, std::stoi(argv[1])) : 4;
    Bench(300, 128, 128, repeats);
    Bench(300, 128, 384, repeats);
    Bench(300, 512, 128, repeats);
    Bench(300, 1536, 128, repeats);
    return 0;
}
