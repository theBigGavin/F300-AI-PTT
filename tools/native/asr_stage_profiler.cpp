// Test-only ASR operator profiler for F300 (ARMv7).
// Loads the production Paraformer int8 ONNX model with the exact libonnxruntime.so shipped in
// jniLibs and runs a [1, T, 560] speech feature tensor, optionally emitting an ORT profile JSON.
// No production process or app data is touched.
#include <onnxruntime_cxx_api.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;

int64_t MillisSince(Clock::time_point started) {
  return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - started).count();
}
}  // namespace

int main(int argc, char** argv) {
  if (argc < 5 || argc > 7) {
    std::cerr << "Usage: asr_stage_profiler MODEL THREADS FEAT_LEN REPEATS [PROFILE_PREFIX] [RAW_FEATURES_F32]\n";
    return 2;
  }
  try {
    const std::string model = argv[1];
    const int threads = std::max(1, std::min(4, std::stoi(argv[2])));
    const int feat_len = std::max(8, std::min(400, std::stoi(argv[3])));
    const int repeats = std::max(1, std::min(20, std::stoi(argv[4])));
    const std::string profile_prefix = (argc >= 6 && std::string(argv[5]) != "-") ? argv[5] : "";
    const std::string features_file = argc >= 7 ? argv[6] : "";

    Ort::Env env(ORT_LOGGING_LEVEL_ERROR, "asr-stage-profiler");
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(threads);
    options.SetInterOpNumThreads(threads);
    if (!profile_prefix.empty()) options.EnableProfiling(profile_prefix.c_str());

    // Load the model into memory like sherpa-onnx does for Android assets.
    std::ifstream model_stream(model, std::ios::binary | std::ios::ate);
    if (!model_stream) throw std::runtime_error("cannot open model: " + model);
    const std::streamsize model_size = model_stream.tellg();
    model_stream.seekg(0, std::ios::beg);
    std::vector<char> model_bytes(static_cast<size_t>(model_size));
    if (!model_stream.read(model_bytes.data(), model_size)) throw std::runtime_error("short model read");

    auto init_started = Clock::now();
    Ort::Session session(env, model_bytes.data(), model_bytes.size(), options);
    const int64_t init_ms = MillisSince(init_started);

    const int64_t feat_dim = 560;
    std::vector<int64_t> speech_shape = {1, static_cast<int64_t>(feat_len), feat_dim};
    std::vector<int64_t> lengths_shape = {1};
    std::vector<float> speech(static_cast<size_t>(feat_len) * feat_dim);
    if (!features_file.empty()) {
      // Real LFR+CMVN features exported from test audio ([T, 560] little-endian float32).
      FILE* fp = std::fopen(features_file.c_str(), "rb");
      if (!fp) throw std::runtime_error("cannot open features file: " + features_file);
      const size_t want = speech.size() * sizeof(float);
      const size_t got = std::fread(speech.data(), 1, want, fp);
      std::fclose(fp);
      if (got != want) throw std::runtime_error("features file size mismatch");
    } else {
      // Deterministic synthetic features (may yield zero decoder tokens on this model).
      for (size_t i = 0; i < speech.size(); ++i) {
        speech[i] = static_cast<float>(std::sin(static_cast<double>(i) * 0.013) * 1.7 +
                                       std::cos(static_cast<double>(i) * 0.007) * 0.6);
      }
    }
    std::vector<int32_t> lengths = {static_cast<int32_t>(feat_len)};
    std::cout << "debug lengths0=" << lengths[0] << " speech0=" << speech[0]
              << " speechMid=" << speech[speech.size() / 2] << " speechLast=" << speech.back()
              << " speechBytes=" << speech.size() * sizeof(float) << "\n";
    auto memory = Ort::MemoryInfo::CreateCpu(OrtDeviceAllocator, OrtMemTypeDefault);
    std::vector<Ort::Value> inputs;
    inputs.push_back(Ort::Value::CreateTensor<float>(memory, speech.data(), speech.size(),
                                                     speech_shape.data(), speech_shape.size()));
    inputs.push_back(Ort::Value::CreateTensor<int32_t>(memory, lengths.data(), lengths.size(),
                                                       lengths_shape.data(), lengths_shape.size()));
    const char* input_names[] = {"speech", "speech_lengths"};
    const char* output_names[] = {"logits", "token_num"};

    std::cout << "init_ms=" << init_ms << " threads=" << threads << " feat_len=" << feat_len
              << " repeats=" << repeats << "\n";
    for (int r = 0; r < repeats; ++r) {
      auto started = Clock::now();
      auto outputs = session.Run(Ort::RunOptions{nullptr}, input_names, inputs.data(), inputs.size(),
                                 output_names, 2);
      const int64_t ms = MillisSince(started);
      const auto logits_shape = outputs[0].GetTensorTypeAndShapeInfo().GetShape();
      const int32_t token_num = outputs[1].GetTensorData<int32_t>()[0];
      std::cout << "run=" << r << " ms=" << ms << " token_num=" << token_num << " logits_shape=";
      for (size_t i = 0; i < logits_shape.size(); ++i) std::cout << (i ? "x" : "") << logits_shape[i];
      std::cout << "\n";
      if (r + 1 == repeats && !profile_prefix.empty()) {
        // The profile JSON is written by ORT when the session is destroyed.
        std::cout << "profile_prefix=" << profile_prefix << "\n";
      }
    }
  } catch (const std::exception& e) {
    std::cerr << "ERROR: " << e.what() << "\n";
    return 1;
  }
  return 0;
}
