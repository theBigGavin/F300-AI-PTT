// Test-only ARMv7 fbank dumper: reads raw 16-bit mono PCM (16 kHz) and writes the exact
// kaldi-native-fbank 80-dim log-mel frames used by sherpa-onnx Paraformer (before LFR/CMVN).
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <iostream>
#include <vector>

#include "kaldi-native-fbank/csrc/feature-fbank.h"
#include "kaldi-native-fbank/csrc/online-feature.h"

int main(int argc, char** argv) {
  if (argc != 3) {
    std::cerr << "Usage: asr_fbank_dump RAW_PCM16 OUTPUT_F32\n";
    return 2;
  }
  FILE* in = std::fopen(argv[1], "rb");
  if (!in) { std::cerr << "cannot open input\n"; return 1; }
  std::fseek(in, 0, SEEK_END);
  const long bytes = std::ftell(in);
  std::fseek(in, 0, SEEK_SET);
  std::vector<int16_t> pcm(static_cast<size_t>(bytes) / 2);
  if (std::fread(pcm.data(), sizeof(int16_t), pcm.size(), in) != pcm.size()) {
    std::fclose(in); std::cerr << "short read\n"; return 1;
  }
  std::fclose(in);
  std::vector<float> samples(pcm.size());
  for (size_t i = 0; i < pcm.size(); ++i) samples[i] = static_cast<float>(pcm[i]);

  knf::FbankOptions opts;
  opts.frame_opts.samp_freq = 16000;
  opts.frame_opts.dither = 0.0f;
  opts.frame_opts.snip_edges = true;
  opts.frame_opts.frame_shift_ms = 10.0f;
  opts.frame_opts.frame_length_ms = 25.0f;
  opts.frame_opts.remove_dc_offset = true;
  opts.frame_opts.preemph_coeff = 0.97f;
  opts.frame_opts.window_type = "hamming";
  opts.frame_opts.round_to_power_of_two = true;
  opts.mel_opts.num_bins = 80;
  opts.mel_opts.high_freq = 0.0f;
  opts.mel_opts.low_freq = 20.0f;
  opts.mel_opts.is_librosa = false;
  opts.use_energy = false;
  opts.use_log_fbank = true;
  opts.use_power = true;
  opts.htk_compat = false;

  knf::OnlineFbank fbank(opts);
  fbank.AcceptWaveform(16000, samples.data(), static_cast<int32_t>(samples.size()));
  fbank.InputFinished();
  const int32_t frames = fbank.NumFramesReady();
  std::vector<float> out(static_cast<size_t>(frames) * 80);
  for (int32_t i = 0; i < frames; ++i) {
    const float* f = fbank.GetFrame(i);
    for (int j = 0; j < 80; ++j) out[static_cast<size_t>(i) * 80 + j] = f[j];
  }
  FILE* of = std::fopen(argv[2], "wb");
  if (!of) { std::cerr << "cannot open output\n"; return 1; }
  std::fwrite(out.data(), sizeof(float), out.size(), of);
  std::fclose(of);
  std::cout << "frames=" << frames << " dim=80 samples=" << samples.size() << "\n";
  return 0;
}
