# Piper split-decoder streaming：P1 JNI 原型

本目录实现并验证 a12 的直接 JNI 接入原型。它**不修改生产源码、生产模型或生产 native**：生产英文仍由 `TtsEngineService` → sherpa `OfflineTts` 的 FP32 整句路径合成；本原型编译为独立 debug APK `com.f300.aiptt.piperstream.probe`，可以单独卸载，不替换 `com.f300.aiptt`。

## 1. 组成

| 文件 | 职责 |
|---|---|
| `native/piper_streaming_jni.cpp` | JNI 边界；直接加载 encoder/decoder 两个 ORT Session；warmup；a12 路由；分块解码；调用 Java PCM 回调；统计耗时 |
| `native/piper_pcm.h` | 生产 `PcmPlayback` 电平/软限幅参考链的原生实现；供逐块处理和 reference 模式共用 |
| `java/.../PiperStreamingNative.java`、`SynthMetrics.java` | JNI 轻封装与计时/路由结果 |
| `java/.../PiperStreamingController.java` | 单 worker、有界有序队列、协作取消、热准入、失败/超长回退接缝、生命周期 |
| `java/.../ThermalGovernor.java` | 纯 Java 分级与滞回策略 |
| `harness/.../ProbeActivity.java` | 独立 APK 的真机验证入口；`parity` / `smoke` / `functional` / `hot` 四种模式 |
| `tests/ThermalGovernorTest.java` | host 热策略确定性测试（26 个断言） |
| `build.ps1` | 交叉编译 ARMv7 `.so`、编译/去糖 Java、跑 host 单测、打包并签名独立 APK |

构建产物位于 `.cache/piper-streaming/jni-prototype/`。`libpiper_streaming_jni.so` 静态链接本库自身的 C++ 运行库，仅依赖生产 `libonnxruntime.so` 和 Android 系统库；实验 APK 内打包了原样复制的生产 ORT，未改其字节。

## 2. JNI 数据面

```text
PiperEnglishFrontend.tokenize(text)                 （现有 Kotlin 前端，输出 token 字符）
        ↓ token -> Piper phoneme IDs                （BOS/PAD/EOS 规则；原生只接收 int[]）
PiperStreamingController.submit(requestId, ids, speed, mode)
        ↓ 单 worker / 热准入 / 原生错误捕获
PiperStreamingNative.synthesize(handle, ids, speed, mode, requestId, callback)
        ↓ 直接 ORT C++ API
encoder(input,input_lengths,scales={0.667,1/speed,0.8}) -> z[1,192,F]
        ↓ a12 路由
decoder(z_window) -> float PCM -> level + soft limiter + edge fade -> PCM16 short[]
        ↓ 每个解码块一次 onPcm(...)
Listener.onPcm(requestId,pcm,chunkIndex,chunkCount,start,end,ctx,last)
```

两个 `Ort::Session` 都使用 4 intra-op、1 inter-op、`ORT_ENABLE_ALL`，并设置 `session.intra_op.allow_spinning=0`。原生 handle 有互斥保护，`destroy` 使用 `shared_ptr` 注册表，不会在同步 `synthesize` 尚持有时释放 Engine。`warmup(ids,speed)` 各跑一次 encoder 和整 latent decoder 后丢弃输出；控制器 `preload()` 可把两 Session 和分配器提前驻留。

输入保护：ID 数量 1..2048，ID 值 0..4096，`speed` 有限且位于 `(0,4]`，latent `F≤8192`，encoder 输出必须是 `[1,192,F]` 的有限 float；decoder 输出不足预期样本或含非有限值会抛错交控制器回退。

### 2.1 a12 长度路由（在编码得到真实 `F` 后决定）

| 条件 | 块 | 每块 `(start,end)` | 实际 decoder context |
|---|---|---|---|
| `F≤272` | 1 块整句 | `(0,F)` | `F`，无边界冗余 |
| `272<F≤688` | 2 块 | `(0,176)`、`(176,F)` | 首块 `[0,182)` 即 182；次块 `[170,F)` 即 `F-170` |
| `F>688` 或异常 | 不启动未经验证的第三块 | — | 返回 `STATUS_FALLBACK_REQUIRED` 交整句回退；此时 encoder 已运行、decoder 未运行 |

每块取 `context_start=max(0,pos-6)`、`context_end=min(F,end+6)`，仅截取 `(end-start)*256` 个属于本块的样本，因此各块拼接长度严格为 `F*256`。通用规划器虽能列更多块，但原型显式只允许至多 2 块，避免把报告标注为未验证的 `>688` 第三块路径带入生产。

## 3. PCM：生产电平、软限幅与流式取舍

增益/限幅常量与 `PcmPlayback` 相同：目标 RMS `0.135`、最大增益 `2.0`、RMS 下限 `0.005`、增益阈值 `1.01`；限幅膝点 `0.70`、上限 `0.85`、指数软压缩，6 ms 起止淡入淡出，最后 `round(value*32767)` 转 PCM16。

`PiperStreamingNative.MODE_REFERENCE`（整句参考）：缓存完整 utterance 的 decoder float，按全句 RMS 求一次增益，再做全句限幅/首尾淡化，最后按解码块切片回调。它与 P0 主机归一化链一致，但长句要等第二块也解码完才出首 PCM，失去早首音。

`PiperStreamingNative.MODE_STREAMING`（控制器默认）：单块 `F≤272` 时首块就是整句，增益与 reference 完全相同，可立即回调。多块时在首块解码后按首块原始 RMS 计算一次增益并在本句后续块冻结；每块立即做无记忆软限幅，仅首块淡入、末块淡出，不在内部接缝重复淡化。这样保留 a12 长句的早首音，但多块增益是**首块估计**，不保证与整句 RMS 逐样本等价。真机 `smoke` 同时记录两种模式的增益、输出 RMS 和首 PCM 时刻。

`nativeProcessReference(float[],16000)` 是纯 PCM 测试入口，不调用 ORT。`parity` 模式把 P0 的 raw WAV PCM 还原为 float，与主机 `out-eval/production` 经 `matchSpeechLevel`+`prepare` 的 PCM16 逐样本比较。

## 4. 队列、取消、热管理和回退

- **单 worker + 有界 pending 队列**：`submit(id,ids,speed,mode)` 入队；同 id 不得重复；队列满返回 `false`。活动任务串行，输出保持提交顺序，不并发两个 ORT Session，避免再次形成 8 线程争 4 核。
- **协作取消**：`cancel(id)` 对 pending 立即移除并回 `CANCELLED/user_cancelled_before_start`；对 active 置标志，下一块 PCM 回调返回 `false`，原生在调用下一个 decoder 前退出并返回 `STATUS_CANCELLED`。encoder 或已开始的单次 `decoder.Run` 内部不可抢占；原型不宣称毫秒级硬实时中断。`close()` 取消全部并等 worker 退出后销毁两 Session。
- **热管理**：`ThermalSource` 每次读 CPU/电池温度，`ThermalGovernor` 默认 `NORMAL<70°C / WARM≥70°C / HOT≥78°C / CRITICAL≥85°C`，电池 `40/43/46°C`，退出分别留 CPU 5°C、电池 2°C 滞回；传感器无效保持原状态。`NORMAL/WARM → ALLOW`，`HOT → FALLBACK`（新句不走候选，交现有整句路径），`CRITICAL → ABORT`（新句不运行；活动任务在回调边界停止，且消费首块后若已升温可在第二块解码前停止）。这些阈值是原型起点，**尚未做热 soak/生产标定**。
- **整句回退**：`FallbackHandler.generate(requestId,ids,speed,reason,metrics)` 是适配接缝。原生初始化失败、native 异常、`F>688`、热 HOT 都会带原因调用；handler 返回成功/失败分别形成 `FALLBACK_COMPLETED/FALLBACK_FAILED`。独立 probe 中 handler 只记录原因和指标，不合成音频；生产接入时应把它绑定到现有 `OfflineTts`/`TtsEngineService` 整句路径，本次没有改生产服务。

## 5. 构建与运行

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools/streaming/jni-prototype/build.ps1
```

依赖仓库已有 `.toolchain/android-sdk`（API 35、build-tools 35.0.0、NDK 27.2）、`.toolchain/jdk17`、`.cache/onnxruntime-1.28.2/include`、`app/src/main/jniLibs/armeabi-v7a/libonnxruntime.so` 与 `~/.android/debug.keystore`。

真机部署（实验包名独立；T2 的生产 Kiosk 处于 Lock Task 时需临时 `am task lock stop` 才能启动实验 Activity）：

```powershell
$adb = 'dist/F300-ShengTan-flash-kit/tools/adb.exe'
$out = '.cache/piper-streaming/jni-prototype'
& $adb -s 2435319090000740 install -r -t "$out/piper-jni-p1-probe.apk"
$pkg = '/sdcard/Android/data/com.f300.aiptt.piperstream.probe/files'
& $adb -s 2435319090000740 shell "mkdir -p $pkg/models $pkg/fixtures $pkg/frontend $pkg/parity/raw $pkg/parity/expected"
# 按 verification/tts-eval-2026-12-21/p1-jni/README.md 推送已验证 a12 模型、evaluation.tsv、生产词表/词典及 raw/production 对照 WAV。
& $adb -s 2435319090000740 shell "am force-stop com.f300.aiptt.piperstream.probe; am task lock stop"
& $adb -s 2435319090000740 shell "am start -n com.f300.aiptt.piperstream.probe/.ProbeActivity --es mode smoke --es tag smoke"
& $adb -s 2435319090000740 pull "$pkg/evidence/smoke" verification/tts-eval-2026-12-21/p1-jni/smoke
```

`mode` 可替换为 `parity`、`functional`、`hot`；`hot` 可加 `--ei reps 3`，输出文件/进度写到外部私有目录 `evidence/<tag>/`。验证结果与模型来源见 `verification/tts-eval-2026-12-21/p1-jni/`。

## 6. 边界

这是 P1 原型，不是生产晋级。尚未完成：把控制器接进 `TtsEngineService`/`SpeechPlayer` 的 `:tts` 进程与 Binder 流、用真实 `OfflineTts` 绑定 fallback、真实 AudioTrack 零欠载回放、多句连续播报热 soak、DNSMOS/人工回听/设备端 ASR 签收、生产级热阈值。生产 APK、native、模型及补丁基线保持原样。

P2 已将本原型的 JNI/PCM 源码与模型复制到生产 app 的独立默认关闭路径，并完成真实 `:tts`/Binder/AudioTrack
接缝与真实 `OfflineTts` 回退验证；本目录仍保留为 P1 隔离实验与原始证据，不被 P2 改写。P2 的实现、签收
数据和晋级结论见 `verification/tts-eval-2026-12-21/p2-integration/REPORT.md`。
