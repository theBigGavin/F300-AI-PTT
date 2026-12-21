# Piper streaming experiment tools

These scripts were added for the 2026-12-21 P0 study. They do not modify the
installed app or the production model/native backups.

| Script | Purpose |
|---|---|
| `build_piper_corpus.py` | Turn disjoint calibration/evaluation texts into official espeak phonemes and Piper IDs. Run with `.cache/phonemizer-venv`. |
| `collect_piper_latents.py` | Collect repeated real FP32 encoder latents (`z`) and statistics. |
| `quantize_piper_streaming.py` | Static QDQ/QOperator quantization with explicit encoder inputs or real latent calibration. |
| `evaluate_decoder_host.py` | Compare quantized decoders against FP32 on identical real latents. |
| `normalize_piper_outputs.py` | Apply the production Android gain/soft-limiter to raw probe WAVs without changing raw files. |
| `summarize_piper_eval.py` | Aggregate RTF, encoder/decoder time, immediate/prebuffer underruns, and ASR WER. |
| `polyphase_upsample.py` | Experimental exact rewrite of `ConvTranspose(k=2s,pad=s/2)` into polyphase MatMuls. Correct on host, but not faster on ARMv7 ORT in this round; not used by the selected candidate. |

The ARMv7 on-device runner is `tools/native/piper_streaming_bench.cpp`. Its
defaults match upstream libpiper streaming. Experiment-only environment knobs:

```text
PIPER_FIRST_CHUNK       default 32
PIPER_CONTEXT           default 12
PIPER_MAX_CHUNK         default 256
PIPER_FIXED_CHUNK       default 0 (dynamic); positive value fixes later chunk output frames
PIPER_BUFFER_SHARE      default 0.5
PIPER_ENCODER_THREADS   default 4
PIPER_DECODER_THREADS   default 4
PIPER_ENCODER_SPIN      default 1; 0 disables encoder intra-op pool spinning
PIPER_DECODER_SPIN      default 1; 0 disables decoder intra-op pool spinning
PIPER_SINGLE_CHUNK_MAX  default 0; if F <= value, decode the whole utterance as one chunk
```

The dynamic-policy minimum is the positional `MIN_CHUNK` argument (24 in the
old probe; the recorded runs used 96, which is bypassed by `PIPER_FIXED_CHUNK`).

Best measured hot-state policy (a12): `PIPER_FIRST_CHUNK=176`,
`PIPER_SINGLE_CHUNK_MAX=272`, `PIPER_CONTEXT=6`, `PIPER_FIXED_CHUNK=512`,
`PIPER_ENCODER_SPIN=0`, `PIPER_DECODER_SPIN=0`, four threads for both sessions.
It reaches a median RTF of 0.967 on T2 after warmup, but the worst run was
1.047 and DNSMOS/human listening are still outstanding; it is not a production
promotion. See `verification/tts-eval-2026-12-21/REPORT.md` for full numbers,
caveats and reproduction commands.

P1 的隔离 JNI 原型（直接 ORT 两 Session、a12 路由、PCM 电平/软限幅、队列/取消/热策略/回退接缝）位于
`tools/streaming/jni-prototype/`。它只构建独立实验 APK，不接入或修改生产服务；实现、真机结果和残余风险见
`verification/tts-eval-2026-12-21/p1-jni/REPORT.md`。

## P2：默认关闭的生产接缝与签收证据（2026-12-21）

P2a 把同一已验证的 JNI 库、模型与控制器复制到生产 app 源码中，但**默认模式仍是
`PiperStreamingHost.MODE_OFF`**，生产服务启动时不会加载候选 JNI、ORT Session 或候选模型，也不会调用
`configurePiperStreaming()`。只有本地 Binder 显式选择 `MODE_STREAMING` / `MODE_REFERENCE` 后，英文路径才
使用候选；生产默认包、模型、ORT、Binder 默认路径均保持不变。

| 位置 | 作用 |
|---|---|
| `app/src/main/cpp/piper_streaming_jni.cpp`、`piper_pcm.h` | P1 验证过的 JNI/PCM 源码副本；`app/build.gradle` 的 `buildPiperStreamingJni` 在 clean build 时交叉编译到生成目录，不重写生产 ORT |
| `app/src/main/assets/models/tts-piper-streaming-a12/` | 独立候选资产，安装到 app 私有目录时按 SHA-256 校验；不替换 `tts-piper-en` |
| `app/src/main/java/com/f300/aiptt/PiperStreamingHost.kt` | 默认关闭的宿主、热源、真实 `OfflineTts` 整句回退、诊断；debug 构建才响应测试故障/热读数注入 |
| `app/src/main/java/com/f300/aiptt/piperstream/` | 控制器/热策略/原生封装的生产副本；新增“已有 PCM 到达后 native 失败不再整句重放”保护 |
| `TtsEngineService.kt`、`EngineClients.kt`、`SpeechPlayer.kt`、AIDL | 可选 PCM16 Binder 回调、真实 AudioTrack 写入与 underrun 统计、活动/待处理取消、真实回退；默认 OFF 时仍只走原 float 路径 |
| `app/src/androidTest/.../PiperStreamingP2*` | 真实 `:tts`/Binder/SpeechPlayer/AudioTrack 接缝、回退取消、质量采集和热 soak |
| `tools/streaming/analyze_p2.py` | 汇总采集 PCM、RTF、电平、热遥测、host ASR 与 DNSMOS 代理 |

真机证据在 `verification/tts-eval-2026-12-21/p2-integration/`，包含接缝测试、真实回退音频与取消、流式/
参考/生产 FP32 基线对照、fox 定向重复、DNSMOS 代理和真实热长稳 soak。**P2a 工程接缝完成不等于生产晋级；
P2b 的签收结论以该报告为准。**
