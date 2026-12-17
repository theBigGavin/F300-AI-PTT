// Standalone ARM regression equivalent to kaldi-native-fbank test-rfft.cc.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <iostream>
#include <vector>

#include "kaldi-native-fbank/csrc/rfft.h"

namespace {

bool Near(float actual, float expected, float tolerance) {
  return std::fabs(actual - expected) <= tolerance;
}

bool Check(const std::vector<float>& original, const std::vector<float>& expected,
           float tolerance) {
  knf::Rfft fft(static_cast<int32_t>(original.size()));
  std::vector<float> values = original;
  // Reuse the same plans to exercise the changed lifetime and repeated calls.
  for (int repeat = 0; repeat < 4; ++repeat) {
    values = original;
    fft.Compute(values.data());
    for (size_t i = 0; i < values.size(); ++i) {
      if (!Near(values[i], expected[i], tolerance)) {
        std::cerr << "Forward mismatch at " << i << ": " << values[i]
                  << " vs " << expected[i] << '\n';
        return false;
      }
    }
  }

  knf::Rfft inverse(static_cast<int32_t>(original.size()), true);
  for (int repeat = 0; repeat < 4; ++repeat) {
    inverse.Compute(values.data());
    for (size_t i = 0; i < values.size(); ++i) {
      values[i] /= values.size();
      if (!Near(values[i], original[i], tolerance)) {
        std::cerr << "Reverse mismatch at " << i << ": " << values[i]
                  << " vs " << original[i] << '\n';
        return false;
      }
      values[i] = expected[i];
    }
  }
  return true;
}

}  // namespace

int main() {
  const bool power_of_two = Check(
      {1, -1, 3, 8, 20, 6, 0, 2},
      {39, 9, -28.1924f, -2.2929f, 18, 5, -9.8076f, 3.7071f}, 1e-3f);
  const bool non_power_of_two = Check(
      {1, -1, 3, 8, 20, 6, 0, 2, 9, 5},
      {53, 13, -17.3262f, -8.2290f, -3.3820f, 31.7809f, -1.6738f,
       -13.3148f, -5.6180f, 3.8697f},
      1e-3f);
  if (!power_of_two || !non_power_of_two) return 1;
  std::cout << "{\"rfftReuse\":\"passed\",\"cases\":[\"8-point\",\"10-point\"],\"repeatsPerPlan\":4}\n";
  return 0;
}
