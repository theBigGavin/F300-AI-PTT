# R204 TTS 首声延迟优化候选（BUILD46）
- 真机旧路径日志：95字最终回复 TTS WORKER start17:52:45.344→done17:52:57.080 ms11736；音频首条17:52:57.261，首声等待约12秒。
- `LowLatencySpeechSegments`按自然标点把最终答复切成短句，首段上限16字符、后续28字符，英文/数字/URL作为原子不拆，避免在版本号或链接中截断。
- `SpeechPlayer.playRemote`改为逐短句合成同一 AudioTrack流水线，第一块音频到达即启动播放，同时继续合成后续句；不改官方最终答复筛选，不加中间过渡话，不朗读后台消息。
- JVM LowLatencySpeechSegmentsTest3/3，提交流程中将补全量/真机首声实测。BUILD46 kiosk d21a23...安装F300 t133 LOCKED。

## 自动回归
- Fresh 全量 JVM：81 suites / 374 tests / 0 failures / 0 errors / 0 skipped（4m10s）。
- 截至2026-12-30 18:31:23尚无BUILD46真实语音TTS WORKER记录；首声延迟实测、克隆归一、VPS发布仍待。
