// Experimental ARMv7 3x16 SGEMM microkernel. It preserves MLAS's packed-B
// layout and accumulation order while reducing packed-B loads by one third.
#include "mlasi.h"

namespace {

template <bool ZeroMode>
inline void StoreBlock(float* C, size_t CountN, float32x4_t Block0,
                       float32x4_t Block1, float32x4_t Block2,
                       float32x4_t Block3) {
    if (CountN >= 16) {
        if (!ZeroMode) {
            Block0 = vaddq_f32(Block0, vld1q_f32(C));
            Block1 = vaddq_f32(Block1, vld1q_f32(C + 4));
            Block2 = vaddq_f32(Block2, vld1q_f32(C + 8));
            Block3 = vaddq_f32(Block3, vld1q_f32(C + 12));
        }
        vst1q_f32(C, Block0);
        vst1q_f32(C + 4, Block1);
        vst1q_f32(C + 8, Block2);
        vst1q_f32(C + 12, Block3);
        return;
    }

    alignas(16) float values[16];
    vst1q_f32(values, Block0);
    vst1q_f32(values + 4, Block1);
    vst1q_f32(values + 8, Block2);
    vst1q_f32(values + 12, Block3);
    for (size_t n = 0; n < CountN; ++n) {
        C[n] = ZeroMode ? values[n] : C[n] + values[n];
    }
}

template <bool ZeroMode>
size_t Sgemm3x16(const float* A, const float* B, float* C, size_t CountK,
                 size_t CountN, size_t lda, size_t ldc, float alpha) {
    float32x4_t c00, c01, c02, c03;
    float32x4_t c10, c11, c12, c13;
    float32x4_t c20, c21, c22, c23;

    do {
        c00 = c01 = c02 = c03 = vdupq_n_f32(0.0f);
        c10 = c11 = c12 = c13 = vdupq_n_f32(0.0f);
        c20 = c21 = c22 = c23 = vdupq_n_f32(0.0f);

        const float* a = A;
        size_t k = CountK;
        if (k >= 2) {
            const float* a1 = a + lda;
            const float* a2 = a + 2 * lda;
            size_t pairs = k / 2;
            // q0-q2 hold A pairs because ARMv7 lane scalars must be d0-d15.
            // q3-q14 hold accumulators and q15 is the packed-B temporary.
            asm volatile(
                "1:\n"
                "vld1.32 {d0}, [%[a0]]!\n"
                "vld1.32 {d2}, [%[a1]]!\n"
                "vld1.32 {d4}, [%[a2]]!\n"
#define MLAS_ASM_B_LANE(lane)                                                  \
                "vld1.32 {d30, d31}, [%[b]]!\n"                               \
                "vmla.f32 %q[c00], q15, d0[" lane "]\n"                     \
                "vmla.f32 %q[c10], q15, d2[" lane "]\n"                     \
                "vmla.f32 %q[c20], q15, d4[" lane "]\n"                     \
                "vld1.32 {d30, d31}, [%[b]]!\n"                               \
                "vmla.f32 %q[c01], q15, d0[" lane "]\n"                     \
                "vmla.f32 %q[c11], q15, d2[" lane "]\n"                     \
                "vmla.f32 %q[c21], q15, d4[" lane "]\n"                     \
                "vld1.32 {d30, d31}, [%[b]]!\n"                               \
                "vmla.f32 %q[c02], q15, d0[" lane "]\n"                     \
                "vmla.f32 %q[c12], q15, d2[" lane "]\n"                     \
                "vmla.f32 %q[c22], q15, d4[" lane "]\n"                     \
                "vld1.32 {d30, d31}, [%[b]]!\n"                               \
                "vmla.f32 %q[c03], q15, d0[" lane "]\n"                     \
                "vmla.f32 %q[c13], q15, d2[" lane "]\n"                     \
                "vmla.f32 %q[c23], q15, d4[" lane "]\n"
                MLAS_ASM_B_LANE("0")
                MLAS_ASM_B_LANE("1")
#undef MLAS_ASM_B_LANE
                "subs %[pairs], %[pairs], #1\n"
                "bne 1b\n"
                : [a0] "+r"(a), [a1] "+r"(a1), [a2] "+r"(a2),
                  [b] "+r"(B), [pairs] "+r"(pairs),
                  [c00] "+w"(c00), [c01] "+w"(c01),
                  [c02] "+w"(c02), [c03] "+w"(c03),
                  [c10] "+w"(c10), [c11] "+w"(c11),
                  [c12] "+w"(c12), [c13] "+w"(c13),
                  [c20] "+w"(c20), [c21] "+w"(c21),
                  [c22] "+w"(c22), [c23] "+w"(c23)
                :
                : "cc", "memory", "q0", "q1", "q2", "q15");
            k &= 1;
        }

        if (k > 0) {
            const float32x2_t a0 = vld1_dup_f32(a);
            const float32x2_t a1 = vld1_dup_f32(a + lda);
            const float32x2_t a2 = vld1_dup_f32(a + 2 * lda);
            const float32x4_t b0 = vld1q_f32(B + 0);
            const float32x4_t b1 = vld1q_f32(B + 4);
            const float32x4_t b2 = vld1q_f32(B + 8);
            const float32x4_t b3 = vld1q_f32(B + 12);
            c00 = vmlaq_lane_f32(c00, b0, a0, 0);
            c01 = vmlaq_lane_f32(c01, b1, a0, 0);
            c02 = vmlaq_lane_f32(c02, b2, a0, 0);
            c03 = vmlaq_lane_f32(c03, b3, a0, 0);
            c10 = vmlaq_lane_f32(c10, b0, a1, 0);
            c11 = vmlaq_lane_f32(c11, b1, a1, 0);
            c12 = vmlaq_lane_f32(c12, b2, a1, 0);
            c13 = vmlaq_lane_f32(c13, b3, a1, 0);
            c20 = vmlaq_lane_f32(c20, b0, a2, 0);
            c21 = vmlaq_lane_f32(c21, b1, a2, 0);
            c22 = vmlaq_lane_f32(c22, b2, a2, 0);
            c23 = vmlaq_lane_f32(c23, b3, a2, 0);
            B += 16;
        }

        c00 = vmulq_n_f32(c00, alpha);
        c01 = vmulq_n_f32(c01, alpha);
        c02 = vmulq_n_f32(c02, alpha);
        c03 = vmulq_n_f32(c03, alpha);
        c10 = vmulq_n_f32(c10, alpha);
        c11 = vmulq_n_f32(c11, alpha);
        c12 = vmulq_n_f32(c12, alpha);
        c13 = vmulq_n_f32(c13, alpha);
        c20 = vmulq_n_f32(c20, alpha);
        c21 = vmulq_n_f32(c21, alpha);
        c22 = vmulq_n_f32(c22, alpha);
        c23 = vmulq_n_f32(c23, alpha);

        StoreBlock<ZeroMode>(C, CountN, c00, c01, c02, c03);
        StoreBlock<ZeroMode>(C + ldc, CountN, c10, c11, c12, c13);
        StoreBlock<ZeroMode>(C + 2 * ldc, CountN, c20, c21, c22, c23);
        if (CountN < 16) break;
        C += 16;
        CountN -= 16;
    } while (CountN > 0);

    return 3;
}

}  // namespace

size_t MLASCALL MlasSgemmKernelZero3x16(
    const float* A, const float* B, float* C, size_t CountK, size_t CountM,
    size_t CountN, size_t lda, size_t ldc, float alpha) {
    (void)CountM;
    return Sgemm3x16<true>(A, B, C, CountK, CountN, lda, ldc, alpha);
}

size_t MLASCALL MlasSgemmKernelAdd3x16(
    const float* A, const float* B, float* C, size_t CountK, size_t CountM,
    size_t CountN, size_t lda, size_t ldc, float alpha) {
    (void)CountM;
    return Sgemm3x16<false>(A, B, C, CountK, CountN, lda, ldc, alpha);
}
