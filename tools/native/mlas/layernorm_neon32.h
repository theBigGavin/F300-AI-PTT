// ARMv7 NEON LayerNorm/RMSNorm for contiguous float rows. Included by the ORT MLAS layernorm.cpp
// patch and by the standalone microbenchmark.
#if defined(__arm__) && defined(__ARM_NEON)
#include <arm_neon.h>
#include <cmath>

namespace f300_ln {
inline float HSum(float32x4_t v) {
  float32x2_t s = vadd_f32(vget_low_f32(v), vget_high_f32(v));
  return vget_lane_f32(s, 0) + vget_lane_f32(s, 1);
}

inline void MlasLayerNormF32Neon32(const float* Input, const float* Scale, const float* Bias,
                                   float* Output, float* MeanOut, float* InvStdDevOut,
                                   size_t NormSize, float Epsilon, bool Simplified) {
  if (NormSize == 0) {
    if (MeanOut) *MeanOut = 0.0f;
    if (InvStdDevOut) *InvStdDevOut = 0.0f;
    return;
  }
  const float inv_n = 1.0f / static_cast<float>(NormSize);
  float mean = 0.0f;
  float inv_std = 0.0f;

  if (Simplified) {
    // RMSNorm: single pass sum of squares.
    float32x4_t s0 = vdupq_n_f32(0.0f), s1 = s0, s2 = s0, s3 = s0;
    size_t i = 0;
    for (; i + 16 <= NormSize; i += 16) {
      const float32x4_t x0 = vld1q_f32(Input + i);
      const float32x4_t x1 = vld1q_f32(Input + i + 4);
      const float32x4_t x2 = vld1q_f32(Input + i + 8);
      const float32x4_t x3 = vld1q_f32(Input + i + 12);
      s0 = vmlaq_f32(s0, x0, x0);
      s1 = vmlaq_f32(s1, x1, x1);
      s2 = vmlaq_f32(s2, x2, x2);
      s3 = vmlaq_f32(s3, x3, x3);
    }
    float sum = HSum(vaddq_f32(vaddq_f32(s0, s1), vaddq_f32(s2, s3)));
    for (; i + 4 <= NormSize; i += 4) {
      const float32x4_t x = vld1q_f32(Input + i);
      sum += HSum(vmulq_f32(x, x));
    }
    for (; i < NormSize; ++i) sum += Input[i] * Input[i];
    inv_std = 1.0f / sqrtf(sum * inv_n + Epsilon);
  } else {
    // Pass 1: mean.
    float32x4_t s0 = vdupq_n_f32(0.0f), s1 = s0, s2 = s0, s3 = s0;
    size_t i = 0;
    for (; i + 16 <= NormSize; i += 16) {
      s0 = vaddq_f32(s0, vld1q_f32(Input + i));
      s1 = vaddq_f32(s1, vld1q_f32(Input + i + 4));
      s2 = vaddq_f32(s2, vld1q_f32(Input + i + 8));
      s3 = vaddq_f32(s3, vld1q_f32(Input + i + 12));
    }
    float sum = HSum(vaddq_f32(vaddq_f32(s0, s1), vaddq_f32(s2, s3)));
    for (; i + 4 <= NormSize; i += 4) sum += HSum(vld1q_f32(Input + i));
    for (; i < NormSize; ++i) sum += Input[i];
    mean = sum * inv_n;
    // Pass 2: variance around the mean.
    const float32x4_t m = vdupq_n_f32(mean);
    float32x4_t v0 = vdupq_n_f32(0.0f), v1 = v0, v2 = v0, v3 = v0;
    i = 0;
    for (; i + 16 <= NormSize; i += 16) {
      const float32x4_t d0 = vsubq_f32(vld1q_f32(Input + i), m);
      const float32x4_t d1 = vsubq_f32(vld1q_f32(Input + i + 4), m);
      const float32x4_t d2 = vsubq_f32(vld1q_f32(Input + i + 8), m);
      const float32x4_t d3 = vsubq_f32(vld1q_f32(Input + i + 12), m);
      v0 = vmlaq_f32(v0, d0, d0);
      v1 = vmlaq_f32(v1, d1, d1);
      v2 = vmlaq_f32(v2, d2, d2);
      v3 = vmlaq_f32(v3, d3, d3);
    }
    float var_sum = HSum(vaddq_f32(vaddq_f32(v0, v1), vaddq_f32(v2, v3)));
    for (; i + 4 <= NormSize; i += 4) {
      const float32x4_t d = vsubq_f32(vld1q_f32(Input + i), m);
      var_sum += HSum(vmulq_f32(d, d));
    }
    for (; i < NormSize; ++i) {
      const float d = Input[i] - mean;
      var_sum += d * d;
    }
    float var = var_sum * inv_n;
    if (var < 0.0f) var = 0.0f;
    inv_std = 1.0f / sqrtf(var + Epsilon);
  }

  // Pass 3: normalize and apply per-row scale/bias.
  const float32x4_t vm = vdupq_n_f32(mean);
  const float32x4_t vi = vdupq_n_f32(inv_std);
  const bool has_bias = !Simplified && Bias != nullptr;
  size_t i = 0;
  for (; i + 16 <= NormSize; i += 16) {
    const float32x4_t x0 = vld1q_f32(Input + i);
    const float32x4_t x1 = vld1q_f32(Input + i + 4);
    const float32x4_t x2 = vld1q_f32(Input + i + 8);
    const float32x4_t x3 = vld1q_f32(Input + i + 12);
    const float32x4_t sc0 = vld1q_f32(Scale + i);
    const float32x4_t sc1 = vld1q_f32(Scale + i + 4);
    const float32x4_t sc2 = vld1q_f32(Scale + i + 8);
    const float32x4_t sc3 = vld1q_f32(Scale + i + 12);
    float32x4_t y0, y1, y2, y3;
    if (Simplified) {
      y0 = vmulq_f32(vmulq_f32(x0, vi), sc0);
      y1 = vmulq_f32(vmulq_f32(x1, vi), sc1);
      y2 = vmulq_f32(vmulq_f32(x2, vi), sc2);
      y3 = vmulq_f32(vmulq_f32(x3, vi), sc3);
    } else {
      y0 = vmulq_f32(vmulq_f32(vsubq_f32(x0, vm), vi), sc0);
      y1 = vmulq_f32(vmulq_f32(vsubq_f32(x1, vm), vi), sc1);
      y2 = vmulq_f32(vmulq_f32(vsubq_f32(x2, vm), vi), sc2);
      y3 = vmulq_f32(vmulq_f32(vsubq_f32(x3, vm), vi), sc3);
      if (has_bias) {
        y0 = vaddq_f32(y0, vld1q_f32(Bias + i));
        y1 = vaddq_f32(y1, vld1q_f32(Bias + i + 4));
        y2 = vaddq_f32(y2, vld1q_f32(Bias + i + 8));
        y3 = vaddq_f32(y3, vld1q_f32(Bias + i + 12));
      }
    }
    vst1q_f32(Output + i, y0);
    vst1q_f32(Output + i + 4, y1);
    vst1q_f32(Output + i + 8, y2);
    vst1q_f32(Output + i + 12, y3);
  }
  for (; i + 4 <= NormSize; i += 4) {
    const float32x4_t x = vld1q_f32(Input + i);
    const float32x4_t sc = vld1q_f32(Scale + i);
    float32x4_t y = Simplified ? vmulq_f32(vmulq_f32(x, vi), sc)
                               : vmulq_f32(vmulq_f32(vsubq_f32(x, vm), vi), sc);
    if (has_bias) y = vaddq_f32(y, vld1q_f32(Bias + i));
    vst1q_f32(Output + i, y);
  }
  for (; i < NormSize; ++i) {
    float y;
    if (Simplified) {
      y = Input[i] * inv_std * Scale[i];
    } else {
      y = (Input[i] - mean) * inv_std * Scale[i];
      if (has_bias) y += Bias[i];
    }
    Output[i] = y;
  }
  if (MeanOut) *MeanOut = mean;
  if (InvStdDevOut) *InvStdDevOut = inv_std;
}
}  // namespace f300_ln
#endif
