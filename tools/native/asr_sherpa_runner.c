// Test-only ARMv7 runner using the production sherpa-onnx C API and libsherpa-onnx-c-api.so.
// Usage: asr_sherpa_runner WAV MODEL TOKENS THREADS [PROVIDER]
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "sherpa-onnx/c-api/c-api.h"

static long long now_ms(void) {
  struct timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return (long long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

int main(int argc, char **argv) {
  if (argc < 5) {
    fprintf(stderr, "Usage: %s WAV MODEL TOKENS THREADS [PROVIDER]\n", argv[0]);
    return 2;
  }
  const char *provider = argc >= 6 ? argv[5] : "cpu";
  const SherpaOnnxWave *wave = SherpaOnnxReadWave(argv[1]);
  if (wave == NULL) {
    fprintf(stderr, "Failed to read %s\n", argv[1]);
    return -1;
  }
  SherpaOnnxOfflineRecognizerConfig config;
  memset(&config, 0, sizeof(config));
  config.decoding_method = "greedy_search";
  config.model_config.debug = 0;
  config.model_config.num_threads = atoi(argv[4]);
  config.model_config.provider = provider;
  config.model_config.tokens = argv[3];
  config.model_config.paraformer.model = argv[2];
  config.feat_config.sample_rate = 16000;
  config.feat_config.feature_dim = 80;

  long long t0 = now_ms();
  const SherpaOnnxOfflineRecognizer *recognizer = SherpaOnnxCreateOfflineRecognizer(&config);
  if (recognizer == NULL) {
    fprintf(stderr, "Failed to create recognizer\n");
    SherpaOnnxFreeWave(wave);
    return -1;
  }
  long long t1 = now_ms();
  const SherpaOnnxOfflineStream *stream = SherpaOnnxCreateOfflineStream(recognizer);
  SherpaOnnxAcceptWaveformOffline(stream, wave->sample_rate, wave->samples, wave->num_samples);
  long long t2 = now_ms();
  SherpaOnnxDecodeOfflineStream(recognizer, stream);
  long long t3 = now_ms();
  const SherpaOnnxOfflineRecognizerResult *result = SherpaOnnxGetOfflineStreamResult(stream);
  printf("init_ms=%lld decode_ms=%lld text=%s\n", t1 - t0, t3 - t2, result ? result->text : "(null)");
  if (result) SherpaOnnxDestroyOfflineRecognizerResult(result);
  SherpaOnnxDestroyOfflineStream(stream);
  SherpaOnnxDestroyOfflineRecognizer(recognizer);
  SherpaOnnxFreeWave(wave);
  (void)t2;
  return 0;
}
