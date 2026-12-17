// Test-only Matcha stage profiler. It uses the exact ONNX Runtime shared
// library shipped by the app and never modifies the production process.
#include <onnxruntime_cxx_api.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <iostream>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "kaldi-native-fbank/csrc/istft.h"
#include "kaldi-native-fbank/csrc/stft.h"

namespace {
using Clock = std::chrono::steady_clock;

int64_t MillisSince(Clock::time_point started) {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             Clock::now() - started)
      .count();
}

Ort::SessionOptions SessionOptions(int threads, const std::string &provider,
                                   const std::string &profile_prefix) {
  Ort::SessionOptions options;
  options.SetIntraOpNumThreads(threads);
  options.SetInterOpNumThreads(threads);
  if (!profile_prefix.empty()) options.EnableProfiling(profile_prefix.c_str());
  if (provider == "xnnpack") {
    options.AppendExecutionProvider(
        "XNNPACK", std::unordered_map<std::string, std::string>{
                       {"intra_op_num_threads", std::to_string(threads)}});
  } else if (provider != "cpu") {
    throw std::invalid_argument("provider must be cpu or xnnpack");
  }
  return options;
}

std::vector<int64_t> Shape(const Ort::Value &value) {
  return value.GetTensorTypeAndShapeInfo().GetShape();
}

std::string Metadata(const Ort::ModelMetadata &metadata, const char *key,
                     const char *fallback) {
  Ort::AllocatorWithDefaultOptions allocator;
  auto value = metadata.LookupCustomMetadataMapAllocated(key, allocator);
  return value ? std::string(value.get()) : std::string(fallback);
}

uint64_t WaveformHash(const std::vector<float> &samples) {
  uint64_t hash = 1469598103934665603ULL;
  for (float sample : samples) {
    uint32_t bits = 0;
    static_assert(sizeof(bits) == sizeof(sample), "Unexpected float size");
    std::memcpy(&bits, &sample, sizeof(bits));
    for (int i = 0; i < 4; ++i) {
      hash ^= (bits >> (i * 8)) & 0xff;
      hash *= 1099511628211ULL;
    }
  }
  return hash;
}
}  // namespace

int main(int argc, char **argv) {
  if (argc < 3 || argc > 9) {
    std::cerr << "Usage: matcha_stage_profiler MODEL_DIR THREADS [REPEATS] [SPEED] [ACOUSTIC_NAME] [PROVIDER] [PROFILE_PREFIX] [NOISE_SCALE]\n";
    return 2;
  }

  try {
    const std::string model_dir = argv[1];
    const int threads = std::max(1, std::min(4, std::stoi(argv[2])));
    const int repeats = argc >= 4 ? std::max(1, std::stoi(argv[3])) : 2;
    const float speed = argc >= 5 ? std::stof(argv[4]) : 1.0f;
    const std::string acoustic_name =
        argc >= 6 ? argv[5] : "model-steps-3.onnx";
    const std::string provider = argc >= 7 ? argv[6] : "cpu";
    const std::string profile_prefix = argc >= 8 ? argv[7] : "";
    float noise_scale = argc >= 9 ? std::stof(argv[8]) : 1.0f;
    if (speed <= 0) throw std::invalid_argument("speed must be positive");
    if (noise_scale < 0) throw std::invalid_argument("noise scale cannot be negative");
    if (provider != "cpu" && provider != "xnnpack") {
      throw std::invalid_argument("provider must be cpu or xnnpack");
    }

    Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "matcha-stage-profiler");
    const auto available_providers = Ort::GetAvailableProviders();
    auto started = Clock::now();
    Ort::Session acoustic(
        env, (model_dir + "/" + acoustic_name).c_str(),
        SessionOptions(threads, provider,
                       profile_prefix.empty() ? "" : profile_prefix + "-acoustic"));
    const int64_t acoustic_init_ms = MillisSince(started);
    started = Clock::now();
    Ort::Session vocoder(
        env, (model_dir + "/vocos-16khz-univ.onnx").c_str(),
        SessionOptions(threads, provider,
                       profile_prefix.empty() ? "" : profile_prefix + "-vocoder"));
    const int64_t vocoder_init_ms = MillisSince(started);
    const auto vocoder_metadata = vocoder.GetModelMetadata();
    knf::StftConfig stft_config;
    stft_config.n_fft = std::stoi(Metadata(vocoder_metadata, "n_fft", "1024"));
    stft_config.hop_length =
        std::stoi(Metadata(vocoder_metadata, "hop_length", "256"));
    stft_config.win_length =
        std::stoi(Metadata(vocoder_metadata, "win_length", "1024"));
    stft_config.center =
        std::stoi(Metadata(vocoder_metadata, "center", "1")) != 0;
    stft_config.normalized =
        std::stoi(Metadata(vocoder_metadata, "normalized", "0")) != 0;
    stft_config.window_type =
        Metadata(vocoder_metadata, "window_type", "hann");
    stft_config.pad_mode = Metadata(vocoder_metadata, "pad_mode", "reflect");

    // Real pinyin token IDs for “你好欢迎使用声谈今天我们来测试中英文混合播报”.
    std::vector<int64_t> tokens = {
        1223, 703, 756, 1957, 1623, 1969, 1616, 1722,
        811, 1751, 1843, 1110, 947, 249, 1624, 2086,
        1956, 1832, 774, 707, 211, 164,
    };
    std::vector<int64_t> token_shape = {1,
                                        static_cast<int64_t>(tokens.size())};
    std::vector<int64_t> token_length = {token_shape[1]};
    std::vector<int64_t> scalar_shape = {1};
    float length_scale = 1.0f / speed;
    int64_t speaker = 0;
    auto memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);

    std::vector<Ort::Value> inputs;
    inputs.push_back(Ort::Value::CreateTensor<int64_t>(
        memory, tokens.data(), tokens.size(), token_shape.data(),
        token_shape.size()));
    inputs.push_back(Ort::Value::CreateTensor<int64_t>(
        memory, token_length.data(), token_length.size(), scalar_shape.data(),
        scalar_shape.size()));
    inputs.push_back(Ort::Value::CreateTensor<float>(
        memory, &noise_scale, 1, scalar_shape.data(), scalar_shape.size()));
    inputs.push_back(Ort::Value::CreateTensor<float>(
        memory, &length_scale, 1, scalar_shape.data(), scalar_shape.size()));

    size_t acoustic_input_count = acoustic.GetInputCount();
    std::vector<const char *> acoustic_input_names;
    std::vector<Ort::AllocatedStringPtr> acoustic_name_storage;
    for (size_t i = 0; i < acoustic_input_count; ++i) {
      acoustic_name_storage.push_back(
          acoustic.GetInputNameAllocated(i, Ort::AllocatorWithDefaultOptions{}));
      acoustic_input_names.push_back(acoustic_name_storage.back().get());
    }
    // The icefall model has no speaker input; this also supports its 5-input form.
    if (acoustic_input_count == 5) {
      inputs.push_back(Ort::Value::CreateTensor<int64_t>(
          memory, &speaker, 1, scalar_shape.data(), scalar_shape.size()));
    }
    if (inputs.size() != acoustic_input_count) {
      throw std::runtime_error("Unexpected Matcha acoustic input signature");
    }
    auto acoustic_output_name =
        acoustic.GetOutputNameAllocated(0, Ort::AllocatorWithDefaultOptions{});
    const char *acoustic_output_names[] = {acoustic_output_name.get()};

    std::vector<int64_t> acoustic_times;
    std::vector<int64_t> vocoder_times;
    std::vector<int64_t> transpose_times;
    std::vector<int64_t> istft_init_times;
    std::vector<int64_t> istft_times;
    std::vector<int64_t> waveform_sizes;
    std::vector<std::string> waveform_hashes;
    Ort::Value mel = Ort::Value{nullptr};
    for (int i = 0; i < repeats; ++i) {
      started = Clock::now();
      auto outputs = acoustic.Run(Ort::RunOptions{nullptr},
                                  acoustic_input_names.data(), inputs.data(),
                                  inputs.size(), acoustic_output_names, 1);
      acoustic_times.push_back(MillisSince(started));
      if (i == 0) mel = std::move(outputs[0]);
    }
    const auto mel_shape = Shape(mel);
    if (mel_shape.size() != 3 || mel_shape[1] != 80 || mel_shape[2] <= 0) {
      throw std::runtime_error("Unexpected mel shape");
    }

    auto vocoder_input_name =
        vocoder.GetInputNameAllocated(0, Ort::AllocatorWithDefaultOptions{});
    const char *vocoder_input_names[] = {vocoder_input_name.get()};
    const size_t vocoder_output_count = vocoder.GetOutputCount();
    std::vector<const char *> vocoder_output_names;
    std::vector<Ort::AllocatedStringPtr> vocoder_output_storage;
    for (size_t i = 0; i < vocoder_output_count; ++i) {
      vocoder_output_storage.push_back(
          vocoder.GetOutputNameAllocated(i, Ort::AllocatorWithDefaultOptions{}));
      vocoder_output_names.push_back(vocoder_output_storage.back().get());
    }
    for (int i = 0; i < repeats; ++i) {
      // Clone the mel tensor because Run takes ownership of its inputs.
      const auto shape = Shape(mel);
      const auto count = mel.GetTensorTypeAndShapeInfo().GetElementCount();
      std::vector<float> mel_copy(
          mel.GetTensorData<float>(), mel.GetTensorData<float>() + count);
      std::vector<Ort::Value> vocoder_inputs;
      vocoder_inputs.push_back(Ort::Value::CreateTensor<float>(
          memory, mel_copy.data(), count, shape.data(), shape.size()));
      started = Clock::now();
      auto audio = vocoder.Run(Ort::RunOptions{nullptr}, vocoder_input_names,
                               vocoder_inputs.data(), vocoder_inputs.size(),
                               vocoder_output_names.data(), vocoder_output_count);
      vocoder_times.push_back(MillisSince(started));
      if (audio.size() != 3) {
        throw std::runtime_error("Unexpected Vocos output signature");
      }

      started = Clock::now();
      const auto spectrum_shape = Shape(audio[0]);
      if (spectrum_shape.size() != 3 || spectrum_shape[0] != 1) {
        throw std::runtime_error("Unexpected Vocos spectrum shape");
      }
      const int32_t bins = static_cast<int32_t>(spectrum_shape[1]);
      const int32_t frames = static_cast<int32_t>(spectrum_shape[2]);
      knf::StftResult stft_result;
      stft_result.num_frames = frames;
      stft_result.real.resize(bins * frames);
      stft_result.imag.resize(bins * frames);
      const float *p_mag = audio[0].GetTensorData<float>();
      const float *p_x = audio[1].GetTensorData<float>();
      const float *p_y = audio[2].GetTensorData<float>();
      for (int32_t frame = 0; frame < frames; ++frame) {
        for (int32_t bin = 0; bin < bins; ++bin) {
          const int32_t source = bin * frames + frame;
          const int32_t target = frame * bins + bin;
          stft_result.real[target] = p_mag[source] * p_x[source];
          stft_result.imag[target] = p_mag[source] * p_y[source];
        }
      }
      transpose_times.push_back(MillisSince(started));

      started = Clock::now();
      knf::IStft istft(stft_config);
      istft_init_times.push_back(MillisSince(started));
      started = Clock::now();
      auto waveform = istft.Compute(stft_result);
      istft_times.push_back(MillisSince(started));
      waveform_sizes.push_back(static_cast<int64_t>(waveform.size()));
      waveform_hashes.push_back(std::to_string(WaveformHash(waveform)));
    }

    if (!profile_prefix.empty()) {
      Ort::AllocatorWithDefaultOptions allocator;
      auto acoustic_profile = acoustic.EndProfilingAllocated(allocator);
      auto vocoder_profile = vocoder.EndProfilingAllocated(allocator);
      std::cerr << "Acoustic profile: " << acoustic_profile.get() << '\n'
                << "Vocoder profile: " << vocoder_profile.get() << '\n';
    }

    auto print_array = [](const char *name, const std::vector<int64_t> &values) {
      std::cout << "\"" << name << "\":[";
      for (size_t i = 0; i < values.size(); ++i) {
        if (i) std::cout << ',';
        std::cout << values[i];
      }
      std::cout << ']';
    };
    std::cout << "{\"ortVersion\":\"" << Ort::GetVersionString()
              << "\",\"acousticModel\":\"" << acoustic_name << "\",\"provider\":\""
              << provider << "\",\"availableProviders\":[";
    for (size_t i = 0; i < available_providers.size(); ++i) {
      if (i) std::cout << ',';
      std::cout << "\"" << available_providers[i] << "\"";
    }
    std::cout << "],\"threads\":" << threads << ",\"speed\":" << speed
              << ",\"noiseScale\":" << noise_scale
              << ",\"acousticInitMs\":" << acoustic_init_ms
              << ",\"vocoderInitMs\":" << vocoder_init_ms << ",";
    print_array("acousticMs", acoustic_times);
    std::cout << ',';
    print_array("vocoderMs", vocoder_times);
    std::cout << ',';
    print_array("transposeMs", transpose_times);
    std::cout << ',';
    print_array("istftInitMs", istft_init_times);
    std::cout << ',';
    print_array("istftMs", istft_times);
    std::cout << ',';
    print_array("waveformSamples", waveform_sizes);
    std::cout << ",\"waveformHashes\":[";
    for (size_t i = 0; i < waveform_hashes.size(); ++i) {
      if (i) std::cout << ',';
      std::cout << "\"" << waveform_hashes[i] << "\"";
    }
    std::cout << "],\"melFrames\":" << mel_shape[2]
              << ",\"vocoderOutputs\":" << vocoder_output_count
              << ",\"estimatedAudioMs\":" << mel_shape[2] * 256 * 1000 / 16000
              << ",\"stft\":{\"nFft\":" << stft_config.n_fft
              << ",\"hopLength\":" << stft_config.hop_length
              << ",\"winLength\":" << stft_config.win_length
              << ",\"center\":" << stft_config.center
              << ",\"normalized\":" << stft_config.normalized << "}}\n";
    return 0;
  } catch (const std::exception &e) {
    std::cerr << "Profiler failed: " << e.what() << '\n';
    return 1;
  }
}
