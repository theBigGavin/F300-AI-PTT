// Correctness and throughput probe for the ARMv7 QuantizeLinear/DequantizeLinear kernels.
#include <arm_neon.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <limits>
#include <random>
#include <type_traits>
#include <vector>

template <typename OutputType>
void QuantizeNeon(const float* Input, OutputType* Output, size_t N, float Scale, OutputType ZeroPoint) {
    constexpr int32_t MinimumValue = std::numeric_limits<OutputType>::lowest();
    constexpr int32_t MaximumValue = std::numeric_limits<OutputType>::max();
    const float32x4_t InverseScale = vdupq_n_f32(1.0f / Scale);
    const float32x4_t Magic = vdupq_n_f32(12582912.0f);
    const int32x4_t Minimum = vdupq_n_s32(MinimumValue);
    const int32x4_t Maximum = vdupq_n_s32(MaximumValue);
    const int32x4_t ZeroPointVector = vdupq_n_s32(static_cast<int32_t>(ZeroPoint));
    while (N >= 8) {
        float32x4_t Value0 = vmulq_f32(vld1q_f32(Input + 0), InverseScale);
        float32x4_t Value1 = vmulq_f32(vld1q_f32(Input + 4), InverseScale);
        Value0 = vsubq_f32(vaddq_f32(Value0, Magic), Magic);
        Value1 = vsubq_f32(vaddq_f32(Value1, Magic), Magic);
        int32x4_t Integer0 = vaddq_s32(vcvtq_s32_f32(Value0), ZeroPointVector);
        int32x4_t Integer1 = vaddq_s32(vcvtq_s32_f32(Value1), ZeroPointVector);
        Integer0 = vminq_s32(vmaxq_s32(Integer0, Minimum), Maximum);
        Integer1 = vminq_s32(vmaxq_s32(Integer1, Minimum), Maximum);
        const int16x8_t Narrow16 = vcombine_s16(vmovn_s32(Integer0), vmovn_s32(Integer1));
        if constexpr (std::is_same_v<OutputType, int8_t>) {
            vst1_s8(reinterpret_cast<int8_t*>(Output), vmovn_s16(Narrow16));
        } else {
            vst1_u8(reinterpret_cast<uint8_t*>(Output), vmovn_u16(vreinterpretq_u16_s16(Narrow16)));
        }
        Input += 8; Output += 8; N -= 8;
    }
    while (N > 0) {
        float FloatValue = std::nearbyintf(Input[0] / Scale) + float(ZeroPoint);
        FloatValue = std::max(FloatValue, float(MinimumValue));
        FloatValue = std::min(FloatValue, float(MaximumValue));
        Output[0] = static_cast<OutputType>(static_cast<int32_t>(FloatValue));
        ++Input; ++Output; --N;
    }
}

template <typename T>
void QuantizeScalar(const float* Input, T* Output, size_t N, float Scale, T ZeroPoint) {
    constexpr int32_t MinimumValue = std::numeric_limits<T>::lowest();
    constexpr int32_t MaximumValue = std::numeric_limits<T>::max();
    for (size_t n = 0; n < N; ++n) {
        float v = std::nearbyintf(Input[n] / Scale) + float(ZeroPoint);
        v = std::max(v, float(MinimumValue));
        v = std::min(v, float(MaximumValue));
        Output[n] = static_cast<T>(static_cast<int32_t>(v));
    }
}

template <typename T>
void Bench(const char* name, float scale, T zp) {
    std::mt19937 rng(1234);
    std::uniform_real_distribution<float> dist(-20.0f, 20.0f);
    const size_t N = 1 << 20;
    std::vector<float> input(N);
    for (auto& v : input) v = dist(rng);
    std::vector<T> a(N), b(N);
    QuantizeScalar(input.data(), a.data(), N, scale, zp);
    QuantizeNeon(input.data(), b.data(), N, scale, zp);
    size_t mismatches = 0, maxDiff = 0;
    for (size_t i = 0; i < N; ++i) if (a[i] != b[i]) {
        ++mismatches; maxDiff = std::max(maxDiff, size_t(std::abs(int(a[i]) - int(b[i]))));
    }
    using Clock = std::chrono::steady_clock;
    auto t0 = Clock::now();
    for (int r = 0; r < 40; ++r) QuantizeScalar(input.data() + (r & 7) * 128, a.data(), N - 1024, scale, zp);
    auto t1 = Clock::now();
    for (int r = 0; r < 40; ++r) QuantizeNeon(input.data() + (r & 7) * 128, b.data(), N - 1024, scale, zp);
    auto t2 = Clock::now();
    double scalarMs = std::chrono::duration<double, std::milli>(t1 - t0).count();
    double neonMs = std::chrono::duration<double, std::milli>(t2 - t1).count();
    std::printf("%s scale=%g zp=%d mismatches=%zu maxDiff=%zu scalarMs=%.2f neonMs=%.2f speedup=%.2f first=%d,%d\n",
                name, scale, int(zp), mismatches, maxDiff, scalarMs, neonMs, scalarMs / neonMs, int(a[0]), int(b[0]));
}

int main() {
    Bench<uint8_t>("u8", 0.123f, 128);
    Bench<uint8_t>("u8", 0.00137f, 120);
    Bench<int8_t>("s8", 0.071f, -7);
    Bench<int8_t>("s8", 0.00041f, 3);
    return 0;
}
