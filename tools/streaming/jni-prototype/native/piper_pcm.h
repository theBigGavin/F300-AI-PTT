// PCM level matching and soft limiting shared by the Piper streaming JNI prototype.
//
// The arithmetic deliberately mirrors app/src/main/java/com/f300/aiptt/PcmPlayback.kt.
// Reference mode computes one utterance-wide RMS gain; streaming mode freezes the gain
// after the first decoded chunk so later chunks can be emitted without look-ahead.
#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace piper_pcm {

constexpr float kKnee = 0.70f;
constexpr float kCeiling = 0.85f;
constexpr float kRange = kCeiling - kKnee;
constexpr double kTargetRms = 0.135;
constexpr double kMaxGain = 2.0;
constexpr double kMinRms = 0.005;
constexpr float kGainThreshold = 1.01f;

inline double match_gain(const float* samples, std::size_t count,
                         double targetRms = kTargetRms, double maxGain = kMaxGain) {
  if (samples == nullptr || count == 0) return 1.0;
  double sum = 0.0;
  std::size_t finiteCount = 0;
  for (std::size_t i = 0; i < count; ++i) {
    const float value = samples[i];
    if (std::isfinite(value)) {
      sum += static_cast<double>(value) * static_cast<double>(value);
      ++finiteCount;
    }
  }
  if (finiteCount == 0) return 1.0;
  const double rms = std::sqrt(sum / static_cast<double>(finiteCount));
  if (rms < kMinRms) return 1.0;
  const double wanted = targetRms / rms;
  if (wanted <= static_cast<double>(kGainThreshold)) return 1.0;
  return std::min(maxGain, wanted);
}

inline float limit_sample(float value) {
  const float magnitude = std::fabs(value);
  if (magnitude <= kKnee) return value;
  const float compressed = kKnee + kRange * (1.0f - std::exp(-(magnitude - kKnee) / kRange));
  return value < 0.0f ? -compressed : compressed;
}

inline int16_t quantize(float value, float edgeGain) {
  const float finite = std::isfinite(value) ? value : 0.0f;
  const float limited = limit_sample(finite) * edgeGain;
  const float bounded = std::max(-kCeiling, std::min(kCeiling, limited));
  // Kotlin Float.roundToInt() maps to Java Math.round: floor(x + 0.5f).
  const float scaled = bounded * 32767.0f;
  const int32_t rounded = static_cast<int32_t>(std::floor(scaled + 0.5f));
  return static_cast<int16_t>(std::max(-32768, std::min(32767, rounded)));
}

// Applies a previously selected gain plus the sample-local soft limiter. fadeIn/fadeOut
// are enabled only on the outer edges of the utterance, never on internal chunk joins.
inline void prepare_segment(const float* samples, std::size_t count, double gain,
                            int sampleRate, bool fadeIn, bool fadeOut, int16_t* output) {
  if (count == 0) return;
  const int64_t maxFade = static_cast<int64_t>(sampleRate) * 6 / 1000;
  const int64_t fadeFrames = std::min<int64_t>(static_cast<int64_t>(count / 2), maxFade);
  for (std::size_t i = 0; i < count; ++i) {
    float edgeGain = 1.0f;
    if (fadeFrames > 0) {
      const int64_t index = static_cast<int64_t>(i);
      if (fadeIn && index < fadeFrames) {
        edgeGain = static_cast<float>(index) / static_cast<float>(fadeFrames);
      } else if (fadeOut && index >= static_cast<int64_t>(count) - fadeFrames) {
        edgeGain = static_cast<float>(static_cast<int64_t>(count) - 1 - index) /
                   static_cast<float>(fadeFrames);
      }
    }
    const float raw = std::isfinite(samples[i]) ? samples[i] * static_cast<float>(gain) : samples[i];
    output[i] = quantize(raw, edgeGain);
  }
}

}  // namespace piper_pcm
