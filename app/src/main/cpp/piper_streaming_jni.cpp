// JNI prototype for the validated a12 Piper split encoder/decoder candidate.
//
// This library is intentionally independent of the production TTS service. It loads
// two ONNX Runtime sessions directly, exposes a synchronous streaming primitive and
// returns PCM16 after the production gain/soft-limiter stage. Queueing, cancellation,
// thermal policy and whole-sentence fallback live in PiperStreamingController.java.
#include <jni.h>
#include <onnxruntime/core/session/onnxruntime_cxx_api.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <functional>
#include <limits>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "piper_pcm.h"

namespace {

using Clock = std::chrono::steady_clock;

constexpr int kSampleRate = 16000;
constexpr int64_t kHop = 256;
constexpr int64_t kLatentChannels = 192;
constexpr int64_t kFirstChunkFrames = 176;
constexpr int64_t kSingleChunkMaxFrames = 272;
constexpr int64_t kContextFrames = 6;
constexpr int64_t kMaxChunkFrames = 512;
constexpr int64_t kMaxTwoChunkFrames = kFirstChunkFrames + kMaxChunkFrames;
constexpr int kEncoderThreads = 4;
constexpr int kDecoderThreads = 4;
constexpr int kInterOpThreads = 1;
constexpr jint kMaxPhonemeIds = 2048;
constexpr int64_t kMaxFrames = 8192;

constexpr int kStatusOk = 0;
constexpr int kStatusCancelled = 1;
constexpr int kStatusFallbackRequired = 2;
constexpr int kModeReference = 0;
constexpr int kModeStreaming = 1;

constexpr const char* kEncoderInputs[] = {"input", "input_lengths", "scales"};
constexpr const char* kEncoderOutputs[] = {"z"};
constexpr const char* kDecoderInputs[] = {"z"};
constexpr const char* kDecoderOutputs[] = {"output"};

double elapsed_ms(Clock::time_point start) {
  return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
}

struct Chunk {
  int64_t start;
  int64_t end;
  int64_t contextStart;
  int64_t contextEnd;

  int64_t context() const { return contextEnd - contextStart; }
  int64_t samples() const { return (end - start) * kHop; }
};

std::vector<Chunk> plan_chunks(int64_t frames) {
  if (frames <= kSingleChunkMaxFrames) return {{0, frames, 0, frames}};
  std::vector<Chunk> chunks;
  int64_t position = 0;
  while (position < frames) {
    const int64_t wanted = position == 0 ? kFirstChunkFrames : kMaxChunkFrames;
    const int64_t end = std::min(frames, position + wanted);
    chunks.push_back({position, end, std::max<int64_t>(0, position - kContextFrames),
                      std::min(frames, end + kContextFrames)});
    position = end;
  }
  return chunks;
}

struct LatentInfo {
  int64_t channels = 0;
  int64_t frames = 0;
  float minimum = 0.0f;
  float maximum = 0.0f;
};

LatentInfo inspect_latent(const Ort::Value& value) {
  const auto info = value.GetTensorTypeAndShapeInfo();
  if (info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
    throw std::runtime_error("encoder output z is not float32");
  }
  const auto shape = info.GetShape();
  if (shape.size() != 3 || shape[0] != 1 || shape[1] != kLatentChannels || shape[2] <= 0) {
    throw std::runtime_error("unexpected encoder latent shape");
  }
  if (shape[2] > kMaxFrames) throw std::runtime_error("encoder latent frame count exceeds prototype limit");
  const int64_t channels = shape[1];
  const int64_t frames = shape[2];
  const float* data = value.GetTensorData<float>();
  const size_t count = static_cast<size_t>(channels * frames);
  float minimum = std::numeric_limits<float>::infinity();
  float maximum = -std::numeric_limits<float>::infinity();
  for (size_t i = 0; i < count; ++i) {
    const float sample = data[i];
    if (!std::isfinite(sample)) throw std::runtime_error("encoder latent contains non-finite values");
    minimum = std::min(minimum, sample);
    maximum = std::max(maximum, sample);
  }
  return {channels, frames, minimum, maximum};
}

double finite_min(const Ort::Value& value) {
  const auto info = value.GetTensorTypeAndShapeInfo();
  if (info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
    throw std::runtime_error("decoder output is not float32");
  }
  const size_t count = info.GetElementCount();
  if (count == 0) throw std::runtime_error("decoder returned empty audio");
  const float* data = value.GetTensorData<float>();
  double minimum = std::numeric_limits<double>::infinity();
  for (size_t i = 0; i < count; ++i) {
    if (!std::isfinite(data[i])) throw std::runtime_error("decoder output contains non-finite samples");
    minimum = std::min(minimum, static_cast<double>(data[i]));
  }
  return minimum;
}

struct SynthMetrics {
  int status = kStatusOk;
  double encoderMs = 0.0;
  double decoderMs = 0.0;
  double totalMs = 0.0;
  int64_t frames = 0;
  int64_t channels = 0;
  int64_t chunksDecoded = 0;
  int64_t chunksDelivered = 0;
  double firstChunkDecodeMs = 0.0;
  double firstPcmAtMs = 0.0;
  int64_t audioSamples = 0;
  double gain = 1.0;
  double latentMin = 0.0;
  double latentMax = 0.0;
  // P3: effective per-utterance route. -1 means no PCM route was selected (fallback/cancel).
  int effectiveMode = -1;
};

using ChunkCallback = std::function<bool(int chunkIndex, int chunkCount, int64_t startFrame,
                                         int64_t endFrame, int64_t contextFrames,
                                         const int16_t* pcm, size_t samples, bool last)>;

class PiperStreamingEngine {
 public:
  PiperStreamingEngine(const std::string& encoderPath, const std::string& decoderPath)
      : env_(std::make_unique<Ort::Env>(ORT_LOGGING_LEVEL_WARNING, "f300-piper-streaming-jni")),
        memory_(Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault)) {
    auto encoderOptions = session_options(kEncoderThreads);
    auto decoderOptions = session_options(kDecoderThreads);
    encoder_ = std::make_unique<Ort::Session>(*env_, encoderPath.c_str(), encoderOptions);
    decoder_ = std::make_unique<Ort::Session>(*env_, decoderPath.c_str(), decoderOptions);
  }

  std::vector<double> warmup(const std::vector<int64_t>& ids, float speed) {
    std::lock_guard<std::mutex> lock(mutex_);
    const auto started = Clock::now();
    auto encoded = encode(ids, speed);
    const double encoderMs = elapsed_ms(started);
    const LatentInfo latent = inspect_latent(encoded[0]);
    const auto decodeStarted = Clock::now();
    auto decoded = decoder_->Run(Ort::RunOptions{nullptr}, kDecoderInputs, &encoded[0], 1,
                                 kDecoderOutputs, 1);
    const double decoderMs = elapsed_ms(decodeStarted);
    const double minimum = finite_min(decoded[0]);
    const auto outputInfo = decoded[0].GetTensorTypeAndShapeInfo();
    const auto outputShape = outputInfo.GetShape();
    if (outputShape.empty() || outputShape.back() <= 0) {
      throw std::runtime_error("decoder warmup returned an invalid shape");
    }
    return {elapsed_ms(started), encoderMs, decoderMs, static_cast<double>(latent.frames),
            static_cast<double>(latent.channels), static_cast<double>(outputShape.back()), minimum,
            static_cast<double>(latent.minimum), static_cast<double>(latent.maximum)};
  }

  SynthMetrics synthesize(const std::vector<int64_t>& ids, float speed, int mode,
                          const ChunkCallback& callback) {
    std::lock_guard<std::mutex> lock(mutex_);
    const auto started = Clock::now();
    SynthMetrics metrics;
    auto encoded = encode(ids, speed);
    metrics.encoderMs = elapsed_ms(started);
    const LatentInfo latent = inspect_latent(encoded[0]);
    metrics.frames = latent.frames;
    metrics.channels = latent.channels;
    metrics.latentMin = latent.minimum;
    metrics.latentMax = latent.maximum;
    const std::vector<Chunk> chunks = plan_chunks(latent.frames);
    // a12 has only been validated for one block or first176 + remainder<=512. Longer
    // inputs are reported to the controller so it can take the existing whole-sentence path.
    if (latent.frames > kMaxTwoChunkFrames || chunks.size() > 2) {
      metrics.status = kStatusFallbackRequired;
      metrics.totalMs = elapsed_ms(started);
      return metrics;
    }
    if (chunks.empty()) throw std::runtime_error("empty chunk plan");

    const float* latentData = encoded[0].GetTensorData<float>();
    const int64_t frames = latent.frames;
    const int64_t channels = latent.channels;
    // P2b proved that the two-chunk streaming estimate is unsafe on a real AudioTrack:
    // the frozen first-chunk gain drifts and a long second chunk can starve playback.
    // MODE_STREAMING is therefore safe-auto: only an actual single chunk may use the
    // immediate streaming path. Every multi-chunk utterance uses the exact whole-utterance
    // reference gain, even when the caller requested streaming. F>688 was rejected above.
    const bool reference = mode == kModeReference || latent.frames > kSingleChunkMaxFrames;
    metrics.effectiveMode = reference ? kModeReference : kModeStreaming;
    std::vector<float> rawUtterance;
    if (reference) rawUtterance.reserve(static_cast<size_t>(frames * kHop));
    double frozenGain = 1.0;
    bool cancelled = false;

    for (size_t index = 0; index < chunks.size(); ++index) {
      const Chunk& chunk = chunks[index];
      const int64_t context = chunk.context();
      std::vector<float> window(static_cast<size_t>(channels * context));
      for (int64_t channel = 0; channel < channels; ++channel) {
        const float* source = latentData + channel * frames + chunk.contextStart;
        std::copy(source, source + context, window.begin() + channel * context);
      }
      std::array<int64_t, 3> shape{1, channels, context};
      auto decoderInput = Ort::Value::CreateTensor<float>(memory_, window.data(), window.size(),
                                                          shape.data(), shape.size());
      const auto decodeStarted = Clock::now();
      auto decoded = decoder_->Run(Ort::RunOptions{nullptr}, kDecoderInputs, &decoderInput, 1,
                                   kDecoderOutputs, 1);
      const double decodeMs = elapsed_ms(decodeStarted);
      ++metrics.chunksDecoded;
      metrics.decoderMs += decodeMs;
      if (index == 0) metrics.firstChunkDecodeMs = decodeMs;
      const auto outputInfo = decoded[0].GetTensorTypeAndShapeInfo();
      if (outputInfo.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
        throw std::runtime_error("decoder output is not float32");
      }
      const auto outputShape = outputInfo.GetShape();
      if (outputShape.empty() || outputShape.back() <= 0) {
        throw std::runtime_error("decoder returned an invalid output shape");
      }
      const int64_t outputLength = outputShape.back();
      const int64_t offset = std::min<int64_t>(outputLength, (chunk.start - chunk.contextStart) * kHop);
      const int64_t count = std::min<int64_t>(outputLength - offset, chunk.samples());
      if (count != chunk.samples()) throw std::runtime_error("decoder returned fewer samples than expected");
      const float* audio = decoded[0].GetTensorData<float>() + offset;
      for (int64_t i = 0; i < count; ++i) {
        if (!std::isfinite(audio[i])) throw std::runtime_error("decoder output contains non-finite samples");
      }
      const bool last = index + 1 == chunks.size();
      if (reference) {
        rawUtterance.insert(rawUtterance.end(), audio, audio + count);
        continue;
      }
      if (index == 0) frozenGain = piper_pcm::match_gain(audio, static_cast<size_t>(count));
      metrics.gain = frozenGain;
      std::vector<int16_t> pcm(static_cast<size_t>(count));
      piper_pcm::prepare_segment(audio, static_cast<size_t>(count), frozenGain, kSampleRate,
                                 index == 0, last, pcm.data());
      ++metrics.chunksDelivered;
      metrics.audioSamples += count;
      if (metrics.chunksDelivered == 1) metrics.firstPcmAtMs = elapsed_ms(started);
      const bool keepGoing = callback(static_cast<int>(index), static_cast<int>(chunks.size()),
                                      chunk.start, chunk.end, context, pcm.data(),
                                      static_cast<size_t>(count), last);
      if (!keepGoing) {
        cancelled = true;
        break;
      }
    }

    if (reference) {
      const double gain = piper_pcm::match_gain(rawUtterance.data(), rawUtterance.size());
      metrics.gain = gain;
      std::vector<int16_t> pcm(rawUtterance.size());
      piper_pcm::prepare_segment(rawUtterance.data(), rawUtterance.size(), gain, kSampleRate,
                                 true, true, pcm.data());
      size_t offset = 0;
      for (size_t index = 0; index < chunks.size(); ++index) {
        const size_t count = static_cast<size_t>(chunks[index].samples());
        const bool last = index + 1 == chunks.size();
        ++metrics.chunksDelivered;
        metrics.audioSamples += static_cast<int64_t>(count);
        if (metrics.chunksDelivered == 1) metrics.firstPcmAtMs = elapsed_ms(started);
        const bool keepGoing = callback(static_cast<int>(index), static_cast<int>(chunks.size()),
                                        chunks[index].start, chunks[index].end, chunks[index].context(),
                                        pcm.data() + offset, count, last);
        offset += count;
        if (!keepGoing) {
          cancelled = true;
          break;
        }
      }
      if (offset != pcm.size()) throw std::runtime_error("reference PCM size mismatch");
    }
    if (cancelled) metrics.status = kStatusCancelled;
    metrics.totalMs = elapsed_ms(started);
    return metrics;
  }

 private:
  static Ort::SessionOptions session_options(int threads) {
    Ort::SessionOptions options;
    options.SetIntraOpNumThreads(threads);
    options.SetInterOpNumThreads(kInterOpThreads);
    options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
    // Two four-thread pools on a four-core A7: idle spinning must be disabled in both.
    options.AddConfigEntry("session.intra_op.allow_spinning", "0");
    return options;
  }

  std::vector<Ort::Value> encode(const std::vector<int64_t>& ids, float speed) {
    if (ids.empty() || ids.size() > static_cast<size_t>(kMaxPhonemeIds)) {
      throw std::invalid_argument("phoneme id count outside prototype limits");
    }
    if (!std::isfinite(speed) || speed <= 0.0f || speed > 4.0f) {
      throw std::invalid_argument("speed must be finite and in (0,4]");
    }
    std::vector<int64_t> lengths{static_cast<int64_t>(ids.size())};
    std::array<float, 3> scales{0.667f, 1.0f / speed, 0.8f};
    std::array<int64_t, 2> inputShape{1, static_cast<int64_t>(ids.size())};
    std::array<int64_t, 1> lengthShape{1};
    std::array<int64_t, 1> scaleShape{3};
    std::vector<Ort::Value> inputs;
    inputs.reserve(3);
    inputs.push_back(Ort::Value::CreateTensor<int64_t>(
        memory_, const_cast<int64_t*>(ids.data()), ids.size(), inputShape.data(), inputShape.size()));
    inputs.push_back(Ort::Value::CreateTensor<int64_t>(memory_, lengths.data(), lengths.size(),
                                                       lengthShape.data(), lengthShape.size()));
    inputs.push_back(Ort::Value::CreateTensor<float>(memory_, scales.data(), scales.size(),
                                                     scaleShape.data(), scaleShape.size()));
    return encoder_->Run(Ort::RunOptions{nullptr}, kEncoderInputs, inputs.data(), inputs.size(),
                         kEncoderOutputs, 1);
  }

  std::unique_ptr<Ort::Env> env_;
  Ort::MemoryInfo memory_;
  std::unique_ptr<Ort::Session> encoder_;
  std::unique_ptr<Ort::Session> decoder_;
  std::mutex mutex_;
};

std::mutex gRegistryMutex;
std::unordered_map<jlong, std::shared_ptr<PiperStreamingEngine>> gEngines;
std::atomic<jlong> gNextHandle{1};

std::shared_ptr<PiperStreamingEngine> lookup(jlong handle) {
  std::lock_guard<std::mutex> lock(gRegistryMutex);
  const auto found = gEngines.find(handle);
  if (found == gEngines.end()) throw std::runtime_error("Piper streaming handle is closed or invalid");
  return found->second;
}

void throw_java(JNIEnv* env, const char* type, const std::string& message) {
  if (env->ExceptionCheck()) env->ExceptionClear();
  jclass cls = env->FindClass(type);
  if (cls != nullptr) {
    env->ThrowNew(cls, message.c_str());
    env->DeleteLocalRef(cls);
  }
}

std::string java_string(JNIEnv* env, jstring value) {
  if (value == nullptr) throw std::invalid_argument("null string");
  const char* chars = env->GetStringUTFChars(value, nullptr);
  if (chars == nullptr) throw std::bad_alloc();
  std::string result(chars);
  env->ReleaseStringUTFChars(value, chars);
  return result;
}

std::vector<int64_t> read_ids(JNIEnv* env, jintArray array) {
  if (array == nullptr) throw std::invalid_argument("phoneme ids must not be null");
  const jsize length = env->GetArrayLength(array);
  if (length <= 0 || length > kMaxPhonemeIds) {
    throw std::invalid_argument("phoneme id count outside prototype limits");
  }
  std::vector<jint> raw(static_cast<size_t>(length));
  env->GetIntArrayRegion(array, 0, length, raw.data());
  if (env->ExceptionCheck()) throw std::runtime_error("unable to read phoneme ids");
  std::vector<int64_t> ids;
  ids.reserve(raw.size());
  for (jint value : raw) {
    if (value < 0 || value > 4096) throw std::invalid_argument("phoneme id outside vocabulary guard");
    ids.push_back(static_cast<int64_t>(value));
  }
  return ids;
}

jdoubleArray metrics_array(JNIEnv* env, const SynthMetrics& metrics) {
  const std::array<double, 15> values{
      static_cast<double>(metrics.status), metrics.encoderMs, metrics.decoderMs, metrics.totalMs,
      static_cast<double>(metrics.frames), static_cast<double>(metrics.channels),
      static_cast<double>(metrics.chunksDecoded), static_cast<double>(metrics.chunksDelivered),
      metrics.firstChunkDecodeMs, metrics.firstPcmAtMs, static_cast<double>(metrics.audioSamples),
      metrics.gain, metrics.latentMin, metrics.latentMax, static_cast<double>(metrics.effectiveMode)};
  jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(values.size()));
  if (result != nullptr) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
  return result;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_f300_aiptt_piperstream_PiperStreamingNative_nativeCreate(
    JNIEnv* env, jclass, jstring encoderPath, jstring decoderPath) {
  try {
    const std::string encoder = java_string(env, encoderPath);
    const std::string decoder = java_string(env, decoderPath);
    if (encoder.empty() || decoder.empty()) throw std::invalid_argument("model path must not be empty");
    auto engine = std::make_shared<PiperStreamingEngine>(encoder, decoder);
    const jlong handle = gNextHandle.fetch_add(1);
    std::lock_guard<std::mutex> lock(gRegistryMutex);
    gEngines.emplace(handle, std::move(engine));
    return handle;
  } catch (const std::exception& error) {
    throw_java(env, "java/lang/IllegalStateException", error.what());
    return 0;
  }
}

JNIEXPORT void JNICALL Java_com_f300_aiptt_piperstream_PiperStreamingNative_nativeDestroy(
    JNIEnv*, jclass, jlong handle) {
  std::shared_ptr<PiperStreamingEngine> removed;
  {
    std::lock_guard<std::mutex> lock(gRegistryMutex);
    const auto found = gEngines.find(handle);
    if (found != gEngines.end()) {
      removed = std::move(found->second);
      gEngines.erase(found);
    }
  }
  removed.reset();
}

JNIEXPORT jdoubleArray JNICALL Java_com_f300_aiptt_piperstream_PiperStreamingNative_nativeWarmup(
    JNIEnv* env, jclass, jlong handle, jintArray idsArray, jfloat speed) {
  try {
    auto engine = lookup(handle);
    const auto ids = read_ids(env, idsArray);
    const auto values = engine->warmup(ids, static_cast<float>(speed));
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(values.size()));
    if (result != nullptr) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    return result;
  } catch (const std::invalid_argument& error) {
    throw_java(env, "java/lang/IllegalArgumentException", error.what());
  } catch (const std::exception& error) {
    throw_java(env, "java/lang/IllegalStateException", error.what());
  }
  return nullptr;
}

JNIEXPORT jdoubleArray JNICALL Java_com_f300_aiptt_piperstream_PiperStreamingNative_nativeSynthesize(
    JNIEnv* env, jclass, jlong handle, jintArray idsArray, jfloat speed, jint mode,
    jlong requestId, jobject callback) {
  try {
    if (callback == nullptr) throw std::invalid_argument("callback must not be null");
    if (mode != kModeReference && mode != kModeStreaming) {
      throw std::invalid_argument("unknown PCM mode");
    }
    auto engine = lookup(handle);
    const auto ids = read_ids(env, idsArray);
    jclass callbackClass = env->GetObjectClass(callback);
    if (callbackClass == nullptr) throw std::runtime_error("unable to inspect callback");
    jmethodID onPcm = env->GetMethodID(callbackClass, "onPcm", "(J[SIIIIIZ)Z");
    if (onPcm == nullptr) {
      env->DeleteLocalRef(callbackClass);
      throw std::runtime_error("callback does not implement onPcm");
    }
    ChunkCallback forward = [&](int chunkIndex, int chunkCount, int64_t startFrame,
                                int64_t endFrame, int64_t contextFrames, const int16_t* pcm,
                                size_t samples, bool last) -> bool {
      jshortArray array = env->NewShortArray(static_cast<jsize>(samples));
      if (array == nullptr) return false;
      env->SetShortArrayRegion(array, 0, static_cast<jsize>(samples), reinterpret_cast<const jshort*>(pcm));
      const jboolean keepGoing = env->CallBooleanMethod(
          callback, onPcm, requestId, array, static_cast<jint>(chunkIndex), static_cast<jint>(chunkCount),
          static_cast<jint>(startFrame), static_cast<jint>(endFrame), static_cast<jint>(contextFrames),
          last ? JNI_TRUE : JNI_FALSE);
      env->DeleteLocalRef(array);
      if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
      }
      return keepGoing == JNI_TRUE;
    };
    const SynthMetrics metrics = engine->synthesize(ids, static_cast<float>(speed), mode, forward);
    env->DeleteLocalRef(callbackClass);
    return metrics_array(env, metrics);
  } catch (const std::invalid_argument& error) {
    throw_java(env, "java/lang/IllegalArgumentException", error.what());
  } catch (const std::exception& error) {
    throw_java(env, "java/lang/IllegalStateException", error.what());
  }
  return nullptr;
}

// Small pure-PCM entry used by the on-device parity test. It takes a raw decoder
// float waveform and applies the exact utterance-wide reference production chain.
JNIEXPORT jshortArray JNICALL Java_com_f300_aiptt_piperstream_PiperStreamingNative_nativeProcessReference(
    JNIEnv* env, jclass, jfloatArray rawArray, jint sampleRate) {
  try {
    if (rawArray == nullptr) throw std::invalid_argument("raw samples must not be null");
    if (sampleRate <= 0) throw std::invalid_argument("sample rate must be positive");
    const jsize length = env->GetArrayLength(rawArray);
    std::vector<jfloat> raw(static_cast<size_t>(length));
    if (length > 0) env->GetFloatArrayRegion(rawArray, 0, length, raw.data());
    if (env->ExceptionCheck()) throw std::runtime_error("unable to read raw samples");
    const double gain = piper_pcm::match_gain(raw.data(), raw.size());
    std::vector<int16_t> pcm(raw.size());
    piper_pcm::prepare_segment(raw.data(), raw.size(), gain, sampleRate, true, true, pcm.data());
    jshortArray result = env->NewShortArray(length);
    if (result != nullptr && length > 0) {
      env->SetShortArrayRegion(result, 0, length, reinterpret_cast<const jshort*>(pcm.data()));
    }
    return result;
  } catch (const std::exception& error) {
    throw_java(env, "java/lang/IllegalArgumentException", error.what());
  }
  return nullptr;
}

}  // extern "C"
