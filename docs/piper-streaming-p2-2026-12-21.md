# Piper streaming P2a/P2b 工程与签收记录（2026-12-21）

> P3 后续（2026-12-21）：安全路由、encoder 前帧数预估与 T2 真实热重标定已完成，默认仍为 OFF、仍未晋级。见 [piper-streaming-p3-2026-12-21.md](piper-streaming-p3-2026-12-21.md)。本文保留为 P2 历史记录；其中“两块 streaming”描述已被 P3 safe-auto 取代。

## 状态

- P2a：默认关闭的生产接缝已实现并在 T2 真机验证，候选**未晋级**。
- P2b：真实 AudioTrack/热长稳、电平/回退、host ASR 与 DNSMOS 代理评估已完成；结论是**保持默认 OFF，不启用 streaming 两块模式**。
- T2 最终已恢复原生产 APK 并回拉校验 `9700B6CA…C453ED2`，前台生产 `MainActivity`、Lock Task `LOCKED`，仪器化测试包已卸载；生产 ORT 仍为 `C59A8113…F0D1BB`。实验候选 APK 与原始证据在 `verification/tts-eval-2026-12-21/p2-integration/`，完整数字、残余风险和复现见该目录 `REPORT.md`。

## 生产接缝

- `PiperStreamingHost.MODE_OFF=0` 是唯一默认值。服务启动不加载候选 JNI/Session/模型；只有本地 Binder 显式配置 `MODE_STREAMING=1` 或 `MODE_REFERENCE=2` 才启用。
- 候选模型/库与生产 `tts-piper-en`、`libonnxruntime.so` 分开；候选 `.so` 由 Gradle `buildPiperStreamingJni` 从 `app/src/main/cpp` 构建，哈希与 P1 最终库一致。
- 默认 float `onChunk` 路径不变；新增的 `onPcm16(byte[] little-endian)` 只由候选调用。`SpeechPlayer` 对 raw PCM16 不再二次处理；真实回退仍走原 float `PcmPlayback.prepare` 路径。
- `FallbackHandler` 真实调用 sherpa `OfflineTts` FP32 生产语音，支持取消与失败传播。候选已交付 PCM 后 native 失败时不再整句重放。
- 测试注入（坏模型、回退异常、热读数）只在 debug 构建生效。

## P2b 关键发现

1. **真实 AudioTrack 暴露欠载。** P1 的立即播放模拟不能替代真实音轨。流式首块 176 frames=2.816 s；生产紧凑前端 `en_date` 编码为约 500+ frames 时，第二块在约 7.9–8.2 s 才到，而首块在约 4.4–4.6 s 开播，真实 `AudioTrack.underrunCount` 增加 2，第二块写入前 `bufferedFramesBeforeWrite=0`、`starvedBeforeWrite=true`。因此不把 `MODE_STREAMING` 设为默认。
2. **多块电平仍是估计。** streaming 单块精确；多块 RMS 在受控采集中为 0.11928–0.14275（nominal 0.135），接缝独立样本低至 0.11583。reference 多块约 0.1349 但等全句、首音更晚。
3. **真实回退可用但可能白跑 encoder。** `en_digits` 经生产紧凑前端得到 F≈1003–1103，大于已验证的 688；真实回退音频正确产生/播放，但先浪费 5.07–5.81 s encoder，总耗时 20.9–22.3 s，比生产 OFF 中位约 19.1 s 更慢。启用前应预判并直接走生产路径。
4. **热阈值未标定。** 真实 T2 soak 的 CPU 热区远低于默认 70/78/85°C；合成读数只验证状态机契约，不能当作真实热保护证据。
5. **质量残余非候选独有。** 13句×3 host ASR：候选 streaming/reference 总体 WER 约 8.7%，生产当前 FP32 整句基线约 21.3%（紧凑前端数字/日期/长句失真）。`en_fox` 定向30次中，streaming/reference/生产 FP32 都出现 `dog→doll`，生产 FP32 次数更多；但不能把代理结果当成人工签收。DNSMOS 代理未显示候选优于基线。

## 晋级门槛

保持默认 OFF。后续若继续，先实现按 utterance 的安全路由（仅单块精确或 reference，避免长第二块欠载）、在 encoder 前预判 F>688 直接回退、基于真实平台热数据重新标定阈值；然后补人工回听、设备端 ASR 与更长跨场景热/稳定性验证，再单独评审生产晋级。
