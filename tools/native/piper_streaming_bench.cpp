// ARMv7 on-device benchmark for the official Piper split encoder/decoder.
//
// Unlike the earlier single-utterance probe, this loads the two ORT sessions
// once and evaluates a manifest of sentences, saving every repetition.  It
// preserves the probe's encoder settings, stochastic duration sampling,
// streaming chunk policy and direct PCM16 WAV capture so numbers remain
// comparable with verification/tts-eval-2026-12-20/splitprobe-f300.
#include <onnxruntime/core/session/onnxruntime_cxx_api.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <iostream>
#include <sstream>
#include <string>
#include <vector>

namespace {

constexpr int64_t kHop = 256;
constexpr int64_t kContext = 12;
constexpr int kSampleRate = 16000;

struct Case {
  std::string id;
  std::vector<int64_t> ids;
};

std::vector<Case> read_manifest(const std::string& path) {
  std::ifstream stream(path);
  if (!stream) throw std::runtime_error("cannot open manifest " + path);
  std::vector<Case> cases;
  std::string line;
  while (std::getline(stream, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line[0] == '#') continue;
    const auto tab = line.find('\t');
    if (tab == std::string::npos) throw std::runtime_error("manifest line missing tab: " + line);
    Case entry;
    entry.id = line.substr(0, tab);
    std::stringstream csv(line.substr(tab + 1));
    std::string token;
    while (std::getline(csv, token, ',')) {
      if (!token.empty()) entry.ids.push_back(std::stoll(token));
    }
    if (entry.ids.empty()) throw std::runtime_error("manifest case has no phoneme IDs: " + entry.id);
    cases.push_back(std::move(entry));
  }
  if (cases.empty()) throw std::runtime_error("manifest is empty");
  return cases;
}

void write_wav(const std::string& path, const std::vector<float>& samples) {
  std::ofstream file(path, std::ios::binary);
  if (!file) throw std::runtime_error("cannot write " + path);
  const uint32_t data_bytes = static_cast<uint32_t>(samples.size() * 2);
  const uint32_t riff_bytes = 36 + data_bytes;
  const uint32_t sample_rate = kSampleRate;
  const uint32_t byte_rate = sample_rate * 2;
  const uint32_t fmt_bytes = 16;
  const uint16_t pcm = 1, channels = 1, align = 2, bits = 16;
  file.write("RIFF", 4);
  file.write(reinterpret_cast<const char*>(&riff_bytes), 4);
  file.write("WAVEfmt ", 8);
  file.write(reinterpret_cast<const char*>(&fmt_bytes), 4);
  file.write(reinterpret_cast<const char*>(&pcm), 2);
  file.write(reinterpret_cast<const char*>(&channels), 2);
  file.write(reinterpret_cast<const char*>(&sample_rate), 4);
  file.write(reinterpret_cast<const char*>(&byte_rate), 4);
  file.write(reinterpret_cast<const char*>(&align), 2);
  file.write(reinterpret_cast<const char*>(&bits), 2);
  file.write("data", 4);
  file.write(reinterpret_cast<const char*>(&data_bytes), 4);
  for (float value : samples) {
    const int16_t pcm16 = static_cast<int16_t>(std::lrint(std::max(-1.0f, std::min(1.0f, value)) * 32767.0f));
    file.write(reinterpret_cast<const char*>(&pcm16), 2);
  }
}

struct ChunkStats {
  int index;
  int64_t start;
  int64_t end;
  int64_t context;
  double decode_ms;
  double at_ms;
  int64_t samples;
};

}  // namespace

int main(int argc, char** argv) {
  if (argc < 7) {
    std::fprintf(stderr, "usage: %s ENCODER DECODER MANIFEST_TSV OUT_DIR REPS MIN_CHUNK [WARMUP_RUNS] [PROFILE_PREFIX]\n", argv[0]);
    return 2;
  }
  try {
    const std::string encoder_path = argv[1];
    const std::string decoder_path = argv[2];
    const std::string manifest_path = argv[3];
    std::string out_dir = argv[4];
    if (!out_dir.empty() && out_dir.back() != '/') out_dir.push_back('/');
    const int reps = std::stoi(argv[5]);
    const int64_t min_chunk = std::stoll(argv[6]);
    const int warmups = argc > 7 ? std::stoi(argv[7]) : 0;
    const std::string profile_prefix = argc > 8 ? argv[8] : "";
    auto env_integer = [](const char* name, int64_t fallback) {
      const char* text = std::getenv(name);
      return text && *text ? std::stoll(text) : fallback;
    };
    auto env_double = [](const char* name, double fallback) {
      const char* text = std::getenv(name);
      return text && *text ? std::stod(text) : fallback;
    };
    // Defaults reproduce upstream libpiper streaming exactly.  The environment
    // overrides are experiment knobs for chunk/context/RTF trade-off studies.
    const int64_t first_chunk = env_integer("PIPER_FIRST_CHUNK", 32);
    const int64_t single_chunk_max = env_integer("PIPER_SINGLE_CHUNK_MAX", 0);
    const int64_t context_frames = env_integer("PIPER_CONTEXT", kContext);
    const int64_t max_chunk = env_integer("PIPER_MAX_CHUNK", 256);
    const int64_t fixed_chunk = env_integer("PIPER_FIXED_CHUNK", 0);
    const double buffer_share = env_double("PIPER_BUFFER_SHARE", 0.5);
    const int encoder_threads = static_cast<int>(env_integer("PIPER_ENCODER_THREADS", 4));
    const int decoder_threads = static_cast<int>(env_integer("PIPER_DECODER_THREADS", 4));
    const int encoder_spin = static_cast<int>(env_integer("PIPER_ENCODER_SPIN", 1));
    const int decoder_spin = static_cast<int>(env_integer("PIPER_DECODER_SPIN", 1));
    const auto cases = read_manifest(manifest_path);
    if (reps < 1) throw std::runtime_error("REPS must be >= 1");

    using Clock = std::chrono::steady_clock;
    Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "piper-streaming-bench");
    Ort::SessionOptions encoder_options;
    encoder_options.SetIntraOpNumThreads(encoder_threads);
    encoder_options.SetInterOpNumThreads(1);
    encoder_options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
    Ort::SessionOptions decoder_options;
    decoder_options.SetIntraOpNumThreads(decoder_threads);
    decoder_options.SetInterOpNumThreads(1);
    decoder_options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
    // Split streaming creates two ORT sessions (and two intra-op pools) on a
    // four-core device.  Letting the idle pool spin can steal cores from the
    // active stage; allow experiments with ORT's spin-wait policy disabled.
    if (encoder_spin == 0) encoder_options.AddConfigEntry("session.intra_op.allow_spinning", "0");
    if (decoder_spin == 0) decoder_options.AddConfigEntry("session.intra_op.allow_spinning", "0");
    if (!profile_prefix.empty()) {
      encoder_options.EnableProfiling((profile_prefix + "_encoder").c_str());
      decoder_options.EnableProfiling((profile_prefix + "_decoder").c_str());
    }
    Ort::MemoryInfo memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    const char* encoder_inputs[] = {"input", "input_lengths", "scales"};
    const char* encoder_outputs[] = {"z"};
    const char* decoder_inputs[] = {"z"};
    const char* decoder_outputs[] = {"output"};

    const auto init_begin = Clock::now();
    Ort::Session encoder(env, encoder_path.c_str(), encoder_options);
    Ort::Session decoder(env, decoder_path.c_str(), decoder_options);
    const double init_ms = std::chrono::duration<double, std::milli>(Clock::now() - init_begin).count();
    std::printf("INIT ms=%.1f encoder=%s decoder=%s cases=%zu reps=%d minChunk=%lld warmups=%d\n",
                init_ms, encoder_path.c_str(), decoder_path.c_str(), cases.size(), reps,
                static_cast<long long>(min_chunk), warmups);
    std::printf("POLICY first=%lld singleMax=%lld context=%lld min=%lld max=%lld fixed=%lld share=%.3f\n",
                static_cast<long long>(first_chunk), static_cast<long long>(single_chunk_max), static_cast<long long>(context_frames),
                static_cast<long long>(min_chunk), static_cast<long long>(max_chunk),
                static_cast<long long>(fixed_chunk), buffer_share);
    std::printf("THREADS encoder=%d decoder=%d\n", encoder_threads, decoder_threads);
    std::printf("SPIN encoder=%d decoder=%d\n", encoder_spin, decoder_spin);
    std::fflush(stdout);

    auto run_encoder = [&](const std::vector<int64_t>& ids) {
      std::vector<int64_t> lengths{static_cast<int64_t>(ids.size())};
      std::vector<float> scales{0.667f, 1.0f, 0.8f};
      std::array<int64_t, 2> input_shape{1, static_cast<int64_t>(ids.size())};
      std::array<int64_t, 1> length_shape{1};
      std::array<int64_t, 1> scale_shape{3};
      std::vector<Ort::Value> inputs;
      inputs.push_back(Ort::Value::CreateTensor<int64_t>(memory, const_cast<int64_t*>(ids.data()), ids.size(), input_shape.data(), 2));
      inputs.push_back(Ort::Value::CreateTensor<int64_t>(memory, lengths.data(), 1, length_shape.data(), 1));
      inputs.push_back(Ort::Value::CreateTensor<float>(memory, scales.data(), 3, scale_shape.data(), 1));
      return encoder.Run(Ort::RunOptions{nullptr}, encoder_inputs, inputs.data(), 3, encoder_outputs, 1);
    };

    for (int warm = 0; warm < warmups; ++warm) {
      auto output = run_encoder(cases.front().ids);
      auto decoded = decoder.Run(Ort::RunOptions{nullptr}, decoder_inputs, &output[0], 1, decoder_outputs, 1);
      std::printf("WARMUP idx=%d encoder+decoder\n", warm);
      std::fflush(stdout);
    }

    for (const auto& item : cases) {
      for (int rep = 0; rep < reps; ++rep) {
        const auto t0 = Clock::now();
        auto elapsed_ms = [&](Clock::time_point time) {
          return std::chrono::duration<double, std::milli>(time - t0).count();
        };
        auto encoded = run_encoder(item.ids);
        const auto encoder_end = Clock::now();
        const double encoder_ms = elapsed_ms(encoder_end);
        const auto latent_shape = encoded[0].GetTensorTypeAndShapeInfo().GetShape();
        const int64_t channels = latent_shape[1];
        const int64_t frames = latent_shape[2];
        const int64_t case_first_chunk = (single_chunk_max > 0 && frames <= single_chunk_max) ? frames : first_chunk;
        const float* latent = encoded[0].GetTensorData<float>();
        std::printf("CASE id=%s REP=%d ENC ms=%.1f channels=%lld frames=%lld\n", item.id.c_str(), rep,
                    encoder_ms, static_cast<long long>(channels), static_cast<long long>(frames));
        std::fflush(stdout);

        int64_t position = 0;
        bool started = false;
        Clock::time_point playback_start;
        double audio_seconds = 0.0;
        double seconds_per_frame = 0.0;
        std::vector<float> samples_out;
        std::vector<ChunkStats> chunks;
        while (position < frames) {
          int64_t wanted;
          if (!started || seconds_per_frame <= 0.0) {
            wanted = case_first_chunk;
          } else if (fixed_chunk > 0) {
            wanted = fixed_chunk;
          } else {
            const double elapsed = std::chrono::duration<double>(Clock::now() - playback_start).count();
            const double buffered = audio_seconds - elapsed;
            wanted = static_cast<int64_t>(buffer_share * buffered / seconds_per_frame) - 2 * context_frames;
            wanted = std::max<int64_t>(min_chunk, std::min<int64_t>(max_chunk, wanted));
          }
          const int64_t end = std::min(frames, position + wanted);
          const int64_t context_start = std::max<int64_t>(0, position - context_frames);
          const int64_t context_end = std::min(frames, end + context_frames);
          const int64_t context = context_end - context_start;
          std::vector<float> latent_window(static_cast<size_t>(channels * context));
          for (int64_t channel = 0; channel < channels; ++channel) {
            std::copy(latent + channel * frames + context_start, latent + channel * frames + context_end,
                      latent_window.begin() + channel * context);
          }
          std::array<int64_t, 3> input_shape{1, channels, context};
          std::vector<Ort::Value> decoder_feed;
          decoder_feed.push_back(Ort::Value::CreateTensor<float>(memory, latent_window.data(), latent_window.size(), input_shape.data(), 3));
          const auto decode_begin = Clock::now();
          auto decoded = decoder.Run(Ort::RunOptions{nullptr}, decoder_inputs, decoder_feed.data(), 1, decoder_outputs, 1);
          const auto decode_end = Clock::now();
          const double decode_ms = std::chrono::duration<double, std::milli>(decode_end - decode_begin).count();
          seconds_per_frame = (decode_ms / 1000.0) / static_cast<double>(context);
          const auto output_shape = decoded[0].GetTensorTypeAndShapeInfo().GetShape();
          const int64_t output_length = output_shape.back();
          const float* audio = decoded[0].GetTensorData<float>();
          const int64_t offset = std::min<int64_t>(output_length, (position - context_start) * kHop);
          const int64_t count = std::min<int64_t>(output_length - offset, (end - position) * kHop);
          samples_out.insert(samples_out.end(), audio + offset, audio + offset + count);
          const double at_ms = elapsed_ms(decode_end);
          std::printf("CHUNK idx=%zu start=%lld end=%lld ctx=%lld decodeMs=%.1f atMs=%.1f samples=%lld audioMs=%.1f secPerFrameUs=%.2f\n",
                      chunks.size(), static_cast<long long>(position), static_cast<long long>(end),
                      static_cast<long long>(context), decode_ms, at_ms, static_cast<long long>(count),
                      count * 1000.0 / kSampleRate, seconds_per_frame * 1e6);
          std::fflush(stdout);
          chunks.push_back({static_cast<int>(chunks.size()), position, end, context, decode_ms, at_ms, count});
          position = end;
          if (!started) {
            started = true;
            playback_start = decode_end;
          }
          audio_seconds += count / static_cast<double>(kSampleRate);
        }
        const double total_ms = elapsed_ms(Clock::now());
        const double audio_ms = samples_out.size() * 1000.0 / kSampleRate;
        const double rtf = total_ms / audio_ms;
        const std::string wav_path = out_dir + item.id + ".r" + std::to_string(rep) + ".wav";
        const std::string json_path = out_dir + item.id + ".r" + std::to_string(rep) + ".json";
        write_wav(wav_path, samples_out);
        std::ofstream json(json_path);
        if (!json) throw std::runtime_error("cannot write " + json_path);
        json.precision(10);
        json << "{\"id\":\"" << item.id << "\",\"rep\":" << rep << ",\"warmupRuns\":" << warmups
             << ",\"encoderMs\":" << encoder_ms << ",\"channels\":" << channels << ",\"frames\":" << frames
             << ",\"policy\":{\"firstChunk\":" << first_chunk << ",\"contextFrames\":" << context_frames
             << ",\"singleChunkMax\":" << single_chunk_max
             << ",\"minChunk\":" << min_chunk << ",\"maxChunk\":" << max_chunk << ",\"fixedChunk\":" << fixed_chunk
             << ",\"bufferShare\":" << buffer_share << "}"
             << ",\"chunks\":[";
        for (size_t index = 0; index < chunks.size(); ++index) {
          const auto& chunk = chunks[index];
          if (index) json << ',';
          json << "{\"index\":" << chunk.index << ",\"start\":" << chunk.start << ",\"end\":" << chunk.end
               << ",\"ctx\":" << chunk.context << ",\"decodeMs\":" << chunk.decode_ms << ",\"atMs\":" << chunk.at_ms
               << ",\"samples\":" << chunk.samples << '}';
        }
        json << "],\"totalMs\":" << total_ms << ",\"audioMs\":" << audio_ms << ",\"rtf\":" << rtf
             << ",\"firstChunkAtMs\":" << (chunks.empty() ? 0.0 : chunks.front().at_ms)
             << ",\"firstChunkDecodeMs\":" << (chunks.empty() ? 0.0 : chunks.front().decode_ms) << "}\n";
        std::printf("TOTAL id=%s rep=%d ms=%.1f audioMs=%.1f rtf=%.4f chunks=%zu\n", item.id.c_str(), rep,
                    total_ms, audio_ms, rtf, chunks.size());
        std::fflush(stdout);
      }
    }
    if (!profile_prefix.empty()) {
      Ort::AllocatorWithDefaultOptions allocator;
      auto encoder_profile = encoder.EndProfilingAllocated(allocator);
      auto decoder_profile = decoder.EndProfilingAllocated(allocator);
      std::printf("PROFILE encoder=%s decoder=%s\n", encoder_profile.get(), decoder_profile.get());
    }
  } catch (const std::exception& error) {
    std::fprintf(stderr, "ERR %s\n", error.what());
    return 1;
  }
  return 0;
}
