// Small hardware probe: sustained NEON VMLA.F32 throughput on independent accumulators.
#include <arm_neon.h>
#include <chrono>
#include <cstdint>
#include <cstdio>

using Clock = std::chrono::steady_clock;

__attribute__((noinline)) float FmaBurst(uint32_t count) {
    float32x4_t c0 = vdupq_n_f32(0.1f), c1 = c0, c2 = c0, c3 = c0;
    float32x4_t c4 = c0, c5 = c0, c6 = c0, c7 = c0, c8 = c0, c9 = c0, c10 = c0, c11 = c0;
    float32x4_t a = vdupq_n_f32(1.0001f), b = vdupq_n_f32(0.9999f);
    asm volatile(
        "vmov.f32 q12, q0\n"
        "vmov.f32 q13, q0\n"
        "mov r4, %[n]\n"
        "1:\n"
        "vfma.f32 q0, q12, q13\n"
        "vfma.f32 q1, q12, q13\n"
        "vfma.f32 q2, q12, q13\n"
        "vfma.f32 q3, q12, q13\n"
        "vfma.f32 q4, q12, q13\n"
        "vfma.f32 q5, q12, q13\n"
        "vfma.f32 q6, q12, q13\n"
        "vfma.f32 q7, q12, q13\n"
        "vfma.f32 q8, q12, q13\n"
        "vfma.f32 q9, q12, q13\n"
        "vfma.f32 q10, q12, q13\n"
        "vfma.f32 q11, q12, q13\n"
        "subs r4, r4, #1\n"
        "bne 1b\n"
        : [n] "+r"(count)
        : "r"(a), "r"(b)
        : "cc", "r4", "q0","q1","q2","q3","q4","q5","q6","q7","q8","q9","q10","q11","q12","q13");
    return vgetq_lane_f32(vaddq_f32(vaddq_f32(vaddq_f32(c0,c1),vaddq_f32(c2,c3)),
        vaddq_f32(vaddq_f32(vaddq_f32(c4,c5),vaddq_f32(c6,c7)),
                  vaddq_f32(vaddq_f32(vaddq_f32(vaddq_f32(c8,c9),vaddq_f32(c10,c11)),a),b))), 0);
}

int main() {
    const uint32_t loops = 20000000;
    FmaBurst(1000);
    auto begin = Clock::now();
    volatile float sink = FmaBurst(loops);
    double ms = std::chrono::duration<double, std::milli>(Clock::now() - begin).count();
    double instructions = double(loops) * 12.0;
    double flops = instructions * 8.0;
    std::printf("{\"loops\":%u,\"instructions\":%.0f,\"ms\":%.2f,\"millionVmlaPerSecond\":%.2f,\"gflops\":%.3f,\"sink\":%.3f}\n",
                loops, instructions, ms, instructions / ms / 1000.0, flops / ms / 1e6, double(sink));
    return 0;
}
