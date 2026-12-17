// Correctness and performance harness for the isolated ARMv7 MLAS kernels.
#include "mlasi.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <iomanip>
#include <iostream>
#include <random>
#include <string>
#include <vector>

namespace {
using Kernel = size_t (*)(const float*, const float*, float*, size_t, size_t,
                          size_t, size_t, size_t, float);
using Clock = std::chrono::steady_clock;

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

void RunBaseline(const float* a, const float* b, float* c, size_t m, size_t k,
                 size_t n, bool zero, float alpha = 1.0f) {
    size_t row = 0;
    while (row < m) {
        const size_t handled = zero
            ? MlasSgemmKernelZeroBaseline(a + row * k, b, c + row * n, k,
                                          m - row, n, k, n, alpha)
            : MlasSgemmKernelAddBaseline(a + row * k, b, c + row * n, k,
                                         m - row, n, k, n, alpha);
        row += handled;
    }
}

void RunCandidate(const float* a, const float* b, float* c, size_t m, size_t k,
                  size_t n, bool zero, float alpha = 1.0f) {
    size_t row = 0;
    while (row + 3 <= m) {
        const size_t handled = zero
            ? MlasSgemmKernelZero3x16(a + row * k, b, c + row * n, k,
                                      m - row, n, k, n, alpha)
            : MlasSgemmKernelAdd3x16(a + row * k, b, c + row * n, k,
                                     m - row, n, k, n, alpha);
        row += handled;
    }
    if (row < m) {
        RunBaseline(a + row * k, b, c + row * n, m - row, k, n, zero, alpha);
    }
}

bool CheckCorrectness() {
    std::mt19937 random(30016);
    std::uniform_real_distribution<float> distribution(-1.0f, 1.0f);
    for (size_t m = 1; m <= 7; ++m) {
        for (size_t k = 1; k <= 9; ++k) {
            for (size_t n = 1; n <= 33; ++n) {
                std::vector<float> a(m * k), b(k * n), initial(m * n);
                std::generate(a.begin(), a.end(), [&] { return distribution(random); });
                std::generate(b.begin(), b.end(), [&] { return distribution(random); });
                std::generate(initial.begin(), initial.end(), [&] { return distribution(random); });
                std::vector<float> packed;
                PackB(b, k, n, &packed);
                for (bool zero : {false, true}) {
                    for (float alpha : {1.0f, 0.5f, -1.25f}) {
                        std::vector<float> expected = initial;
                        std::vector<float> actual = initial;
                        RunBaseline(a.data(), packed.data(), expected.data(), m, k, n, zero, alpha);
                        RunCandidate(a.data(), packed.data(), actual.data(), m, k, n, zero, alpha);
                        if (std::memcmp(expected.data(), actual.data(), expected.size() * sizeof(float)) != 0) {
                            std::cerr << "Mismatch: M=" << m << " K=" << k << " N=" << n
                                      << " Zero=" << zero << " Alpha=" << alpha << '\n';
                            return false;
                        }
                    }
                }
            }
        }
    }
    return true;
}

void BenchmarkShape(size_t m, size_t k, size_t n, int repeats) {
    std::mt19937 random(static_cast<uint32_t>(m + k + n));
    std::uniform_real_distribution<float> distribution(-1.0f, 1.0f);
    std::vector<float> a(m * k), b(k * n);
    std::generate(a.begin(), a.end(), [&] { return distribution(random); });
    std::generate(b.begin(), b.end(), [&] { return distribution(random); });
    std::vector<float> packed;
    PackB(b, k, n, &packed);
    std::vector<float> baseline(m * n, 0.0f), candidate(m * n, 0.0f);

    RunBaseline(a.data(), packed.data(), baseline.data(), m, k, n, true);
    RunCandidate(a.data(), packed.data(), candidate.data(), m, k, n, true);
    const bool identical = std::memcmp(baseline.data(), candidate.data(),
                                       baseline.size() * sizeof(float)) == 0;
    std::cout << "{\"M\":" << m << ",\"K\":" << k << ",\"N\":" << n
              << ",\"bitwiseEqual\":" << (identical ? "true" : "false")
              << ",\"baselineMs\":[";
    for (int repeat = 0; repeat < repeats; ++repeat) {
        const auto started = Clock::now();
        RunBaseline(a.data(), packed.data(), baseline.data(), m, k, n, true);
        const double elapsed = std::chrono::duration<double, std::milli>(
            Clock::now() - started).count();
        if (repeat) std::cout << ',';
        std::cout << std::fixed << std::setprecision(3) << elapsed;
    }
    std::cout << "],\"candidateMs\":[";
    for (int repeat = 0; repeat < repeats; ++repeat) {
        const auto started = Clock::now();
        RunCandidate(a.data(), packed.data(), candidate.data(), m, k, n, true);
        const double elapsed = std::chrono::duration<double, std::milli>(
            Clock::now() - started).count();
        if (repeat) std::cout << ',';
        std::cout << std::fixed << std::setprecision(3) << elapsed;
    }
    std::cout << "]}\n";
}

}  // namespace

int main(int argc, char** argv) {
    const int repeats = argc > 1 ? std::max(1, std::stoi(argv[1])) : 3;
    if (!CheckCorrectness()) return 1;
    std::cout << "{\"correctness\":\"passed\",\"cases\":2079,\"modes\":[\"zero\",\"add\"],\"alphas\":[1.0,0.5,-1.25],\"tails\":\"M1-7,K1-9,N1-33\"}\n";
    BenchmarkShape(301, 512, 1536, repeats);
    BenchmarkShape(301, 1536, 512, repeats);
    BenchmarkShape(303, 127, 131, repeats);
    return 0;
}
