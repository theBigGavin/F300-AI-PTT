# 声谈 TTS 连续性专项：中英切换 / 中文多句 / 英文多句

目标：播放开始后，句间不出现由合成速度不足导致的音频断流。验证介质为实际连接的 `HYST DOSMONO T2`（Android 7.0 / API 24 / Cortex-A7 四核 1.3 GHz / ARMv7 NEON），F300 软件路径相同。

## 结论

采用“**算子降本 + 预取/自适应预缓冲**”两层方案后，最终真机 `AudioTrack` 实测四种负载 **underrunCount 全部为 0**：

| 最终负载（实际 AudioTrack） | 预缓冲 | 首音频 | 播报结束 | 分块 | 实际欠载 |
|---|---:|---:|---:|---:|---:|
| 中文多句 | 3000 ms | 9185 ms | 17717 ms | 9 | **0** |
| 英文多句 | 4500 ms | 12552 ms | 21299 ms | 11 | **0** |
| 中英句级切换 | 5500 ms | 14678 ms | 24039 ms | 11 | **0** |
| 中英词级高频切换 | 5500 ms | 19862 ms | 29318 ms | 13 | **0** |

首块写完后，各负载每个后续块的 `bufferedMsBeforeWrite` 最小值为 327/327/327/345 ms，从未为 0。证据：[playback-adaptive-v2.json](../verification/device-candidates/tts-2026-12-18/playback-adaptive-v2.json)、[playback-adaptive-v2-instrument.txt](../verification/device-candidates/tts-2026-12-18/playback-adaptive-v2-instrument.txt)。

**代价与未完成项**：原始引擎仍未达到 RTF<1；为了不中途断流，首音频等待由旧版约 3.8–6.6 s 增至 9.2–19.9 s。句间中断已实际消除，但首音延迟仍明显，属于后续必须继续压缩的体验债。不能把“零 underrun”说成“引擎已经快于实时”。

## 基线：旧生产链路

基线用真实 `:tts` Binder 服务测得。每块回调按其时长模拟 AudioTrack 连续消费，若下一块晚于预计播尽时间即记一次 starvation。

| 基线负载 | 首块 | 合成总耗时 | 音频时长 | 合成 RTF | 断流次数 | 累计断流 | 最大单次 |
|---|---:|---:|---:|---:|---:|---:|---:|
| 中文多句 | 3812 ms | 16074 ms | 8990 ms | 1.79 | 3 | 5388 ms | 3703 ms |
| 英文多句 | 6123 ms | 19706 ms | 8818 ms | 2.23 | 3 | 7037 ms | 3666 ms |
| 中英句级切换 | 6646 ms | 18698 ms | 9227 ms | 2.03 | 3 | 6000 ms | 3964 ms |
| 中英词级切换 | 4512 ms | 24054 ms | 9531 ms | 2.52 | 5 | 10958 ms | 3703 ms |

证据：[baseline-continuity.json](../verification/device-candidates/tts-2026-12-18/baseline-continuity.json)。旧实现 PiPPiper/Matcha 两 worker 在四核上同时 2+4/4+4 线程，播放队列仅2块，播放开始即等待下一句，出现秒级静音。

## 本轮落地的性能工作

### 1. Vocos：MatMul 动态 int8 真正提速

- 对 53.9 MB FP32 Vocos 的17个 MatMul 做标准动态 int8 权重量化（per-channel、QInt8、对称），生成14.7 MB `vocos-16khz-univ-int8.onnx`。激活仍动态量化，不依赖训练后校准数据。
- 板载阶段基准：Vocos 2087/2095/2378 ms → int8 981–1269 ms；新式 NEON quantize 后独立稳定值约 **837 ms**，相对旧约1876 ms 接近 **−55%**。
- 中文合成不再被 Vocos 占去近半时间；Vocos 仅 MatMul 为热点，量化收益直接。

### 2. Matcha 声学：动态 int8 + 原生多句合批

- `model-steps-3-int8.onnx`（71.8 MB）动态量化 MatMul/Gemm；`VoiceEngine` 使用该声学模型 + int8 Vocos。
- 仅量化声学收益较小（Stage 稳态约3.0 s→2.9 s），但使 vocoder 与声学组合后可作为统一 int8 路径。
- 将 Matcha 原生 `maxNumSentences` 从默认1设为8：同段中文多句合并为一次 acoustic+vocoder 调用，消除每句整轮固定开销；纯中文多句 RTF 1.79→约1.17，音频回来后连续吐出，不再每句断一次。
- 注意：合批用首音延迟换总吞吐（首块由3.8 s到约9 s）。它用于中文整段连续播报；中英混排各中文短段仍分别调用。

### 3. ARMv7 NEON 手写 `QuantizeLinear` 算子（汇编/算子层）

- 审阅 ONNX Runtime MLAS 源码发现：`quantize.cpp` 的向量实现只在 `MLAS_NEON64_INTRINSICS`（ARM64）或 SSE2 启用，**ARMv7 32-bit 回退到逐元素 `std::nearbyintf(Input/Scale)` 标量循环**。
- 在 [ORT patch](../tools/native/patches/onnxruntime-1.28.2-armv7-neon.patch) 新增 `MLAS_NEON32_INTRINSICS` 路径：`vld1q_f32`×2 → `vmulq_f32`（单次标量倒数，ARMv7无vector VDIV）→ 精确 `1.5*2^23` magic number ties-to-even舍入 → `vcvtq_s32_f32` → s32 clamp → `vmovn_s32`/`vmovn_s16` 饱和窄化 → `vst1_s8/u8`。尾部标量。
- 独立 ARMv7 微基准：每1M元素标量约4615 ms、NEON约311 ms，**14.9×**；随机数据量化值与标量参考仅在极少数 `.5` 边界出现±1（4组中1组1/1M，其余逐位一致），无内存越界。见 [quantize_neon_bench.cpp](../tools/native/mlas/quantize_neon_bench.cpp)。
- 集成到量化 Piper 实验图后，ORT profile 的 `QuantizeLinear` 总耗时 780.8 ms→约104 ms（约7.5×）；完整诉求图算子总耗时4079.9→3399.5 ms（含其他算子）。
- 重新构建 `libonnxruntime.so`：14,236,128字节，SHA-256 `DD90554D8C371EA390FC60FCE486845F4E3331E3EB329F73EDE8AB29330FE87C`；已放入 `app/src/main/jniLibs/armeabi-v7a/`。旧的 `MlasSgemmKernel3x16` 保持原样；本轮另试的软件流水3x16与纯VMLA峰值微基准（独立累加器约2.47 GFLOP/s单核）未超过现有集成，不纳入生产。

### 4. Piper 线程与失败实验（未采用）

- FP32 Piper 原生产为2线程；纯英文实测2线程 RTF约2.2，改4线程（`PIPER_THREADS=4`）后纯英文 RTF约1.44、首块6.1→约4.3 s，吞吐明显提升。但其仍是 RTF>1，混合并发4+4会争抢CPU，因此必须靠预缓冲兜底。
- 实验的静态 int8 Piper（QDQ / 仅Conv QOperator / per-channel与per-tensor）部分句子3.4–3.7 s，但“The weather is nice today.”等句子在**改动前的旧 ONNX Runtime 二进制上也发生 SIGBUS**，属于量化图/ARMv7运行时稳定性问题，不能交付；实验资产与量化代码未进入生产依赖（仅保留实验记录）。Final APK只使用FP32 Piper。

## 5. 播放端：扩大预取并自适应预缓冲

- [SpeechPlayer.kt](../app/src/main/java/com/f300/aiptt/SpeechPlayer.kt)：远程 Binder 生产/消费队列容量2→32，允许 `:tts` 在 AudioTrack 阻塞写期间继续合成后续句；首次播放前按真实到达的 PCM 时长做启动门控。短回复（不足门限即合成完）在 producer finished 时立即开播，不会卡住。
- [BoundedPipeline.kt](../app/src/main/java/com/f300/aiptt/BoundedPipeline.kt)：增加 `startWhen(producerFinished)` 启动门控，保留取消、异常传播、有界背压。
- 自适应门限：纯中文批处理3.0 s；纯英文串行突发4.5 s；中英混合5.5 s。实测对比：统一3 s时中英句级/词级切换实际 AudioTrack出现3次欠载；统一5 s一次词级实验出现1次欠载；最终更保守门限在最后一轮实测所有场景0欠载。旧3s/5s实验数据保留于 `verification/device-candidates/tts-2026-12-18/playback-prebuffer*.json`，证明门限不是拍脑袋。
- `TtsClient.generate` 新增可选 `timeoutMs`（默认生产仍180 s；仅基准用30 s防失败候选挂死），生产行为不变。

## 6. 最终模型质量验证

最终 int8 中文与 FP32 Piper 真机合成，非有限值0、削波0，中文离线 Paraformer 回听：

- “今天天气不错，我们继续测试语音播报。”→识别逐字一致。
- “请核对每句话是否完整。”→识别一致（句号变问号）。
- “请在明天上午九点提醒我开会。”→逐字一致。
- 英文 “Hello, welcome to ShengTan. This is an offline English test.” 音频4.944 s、RMS0.0929、峰值0.553、无NaN/削波；中文ASR模型不能用于英文回听，英文自然度仍建议人工听感验收。

证据：[tts-quality.json](../verification/device-candidates/tts-2026-12-18/tts-quality.json)、[quality-instrument.txt](../verification/device-candidates/tts-2026-12-18/quality-instrument.txt)。

## 复现入口

- `TtsContinuityInstrumentedTest.measureChineseEnglishAndSwitchingContinuity`：真实 Binder 服务分块时间线。
- `TtsContinuityInstrumentedTest.realAudioTrackPlaybackUsesPrebufferToAvoidUnderruns`：生产 `SpeechPlayer` + 真实 AudioTrack 欠载计数。
- `TtsQualityInstrumentedTest`：量化模型回听/波形指标。
- `tools/native/mlas/quantize_neon_bench.cpp`、`piper_profiler.cpp`、`matcha_stage_profiler.cpp`：算子微基准/ORT profile。

**后续性能债**：需要继续从 FP32 Conv/ConvTranspose（Piper解码器占约80%）与 Matcha acoustic Conv/MatMul/非线性算子抠时间，让原始 RTF<1，以降低当前9–20 s首音等待；在不突破该瓶颈前，自适应预缓冲是保证已开始播报后不断音的可靠生产策略。

## 2026-12-19 续研：ARM 生态、微码、超频与直接反卷积算子

- 设备 root 可读（Magisk `su`）。`sprd-cpufreq` 的原厂 OPP 仅 `768000/950000/1150000/1300000` Hz，`scaling_available_governors` 为 `sprdemand userspace interactive performance`；sysfs 无更高频点。采样器见 `verification/device-candidates/tts-2026-12-18/cpu-probe.txt`、`cpu-sampler-under-tts.log`。
- 真实 TTS 负载下240个0.2 s采样中：199次 `online=0-3`/1.3 GHz，39次空闲回落为仅CPU0/768 MHz；温度36.6–49.4 ℃。TTS `:tts` 线程处于 `/foreground` cpuset `0-3`，因此系统在真正计算时已能用四核满频，并非一直单核。
- 临时 root 实验把四核强制常在线、`performance`、min/max=1.3 GHz后测同组 TTS：`zh_weather` 5019→3976 ms，`zh_check` 2987→2988 ms，`zh_book` 3463→3505 ms，`en_hello` 6973→7333 ms；总体仅约2%且英文变慢，说明收益主要是冷启动/调度抖动，不是持续算力提升。已恢复 `interactive min768000 max1300000`。更高频需改内核/电压表重刷，风险高且约10–20%上限不足以让 RTF从1.2–1.44降到稳定<1；Cortex-A7 无x86式可刷微码，故不采用。
- Arm KleidiAI 的 i8mm/dotprod/SVE 微内核需要 Armv8.2+，Cortex-A7（ARMv7 VFPv4 NEON）不可用；XNNPACK/KleidiAI 不能作为此机的直接答案。OpenBLAS/ACL 的 Cortex-A7 SGEMM、ncnn/MNN ARMv7 kernel 可做后续对照，但需真实微基准证明胜过现有 MLAS。
- 已尝试在 ORT CPU provider 内写 ARM NEON 直接输出驻留 ConvTranspose1D（避免约10 MB col buffer 和 Col2im 回写），独立增量重编成功；真机 Piper 候选发生 native crash，未通过正确性/稳定性门槛，已完全回退。恢复后的 `libonnxruntime.so` 与已验证生产版本哈希一致：`DD90554D8C371EA390FC60FCE486845F4E3331E3EB329F73EDE8AB29330FE87C`。此路线需继续用可单独验证的确定性小算子单测定位（权重转置布局/线程分块）后再集成，不进入当前 APK。

目标尚未完成：原始引擎 RTF 仍未全部<1，首音等待仍需压缩；现有生产保持“零欠载但高首音延迟”的安全状态，后续继续攻有效算子加速。

### Round 2 直接反卷积原型结果（拒绝）

- 将候选简化为独立 `std::thread` 四路按输出通道并行且使用 `std::vector` 临时时间主序缓冲后，Piper 真机三次推理 4114/4041/4308 ms，相比原MLAS路径约4.2–4.8 s有约10–20%潜力。
- 但集成后质量探针显示波形幅度明显偏小：中文RMS约0.15→0.105、英文0.093→0.052，峰值同步下降。说明预打包 `transposed_filter_` 的实际内存布局/累加索引假设不正确（虽然输出长度和非有限值检查正常）。这是**数值错误候选，绝不发布**。
- 已回退缓存源码、强制重编并重装安全APK；最终生产 `libonnxruntime.so` 哈希重新核对为 `DD90554D8C371EA390FC60FCE486845F4E3331E3EB329F73EDE8AB29330FE87C`。下一步应先用单个小型确定性反卷积张量同ORT参考逐元素比对权重布局，再谈并行和性能。
- 后续源码审计定位到原型的具体错误：预打包权重布局 `[co*K+k][ci]` 与 Col2im 的 `out=in*S-pad+k` 均正确；错误在候选内核把 `num=r+pad-k` 为负的整个 kernel tap 用 `if(num<0) continue` 丢弃。实际上应只要求 `num % S == 0`，再以 `i0=num/S`、`i=i0+s` 判断每个输出位置是否在 `[0,Lin)`；例如 ups2 的 `r=0,k=6` 有 `i0=-1`，对 `s>=1` 的 `i=s-1` 全部有效。该条件使每个相位漏掉部分 tap，解释了 RMS 约降30–45%。修复后需重新做质量探针与性能测试；目前生产仍为安全哈希版本。

### Round 3：修复并采纳 ARMv7 NEON 输出驻留 ConvTranspose1D（2026-12-19）

**结论：修复后的候选通过了真机确定性逐元素对照、单/多线程检查、实际 APK 质量回听和真实 AudioTrack 连续性验证，已纳入生产调试包。** 最终 `libonnxruntime.so`：14,239,808 字节，SHA-256 `3DDFCED35E9986A95521A3AA5748DE00E7397700AC5E0D70865E873A7757906A`；debug APK SHA-256 `425A01FE170B3C2B450FB848CCFFB2AD6BB85F3B8E6705981EAD1169FE8A9EA7`。证据汇总见 [convtranspose-verification.json](../verification/device-candidates/convt-2026-12-19/convtranspose-verification.json)。

#### 修复内容

- 仅对 ARMv7 NEON、FP32 预打包权重、3D `[N,Cin,L]`、`group=1`、`Cin/Cout` 为4的倍数且核大小/步长在受限范围内的 ConvTranspose 启用直通内核；其余形状、分组、非预打包路径保留原 MLAS GEMM+Col2im 回退。目标 Piper 三层与 Matcha acoustic 层均命中直通路径。
- 权重布局沿用 `transposed_filter_[co,k,ci]`（即 ORT `MlasTranspose` 的 `[N,K]→[K,N]` 结果，无需再次转置）。输入每次调用转置为时间主序小缓冲 `XT[i,ci]`，不再分配 `(Cout*K)×Lin` 的巨型 col buffer。
- 按输出相位 `r = y mod S` 分相；taps 不再以中间量 `num` 是否为负筛掉，而是对每个 tap `k` 归到唯一相位 `r ≡ k*D - pad_head (mod S)`，得到带符号 `i0 = (r + pad_head - k*D) / S`，再取有效输入范围 `i=i0+s`、`0≤i<Lin` 且 `0≤y<Lout`。因此 `i0<0` 的高 tap 在其有效 `s` 区间正常贡献，左右边界和 output_padding 尾部按真实输出长度处理。
- 边界测试额外暴露并修复一处问题：当 `dilation>stride`（如 `K=7,S=4,D=2,pad=[5,1],output_padding=1`）时，偶数相位没有任何 tap，但每个输出仍必须写入 `bias`（无 bias 则写0）；不能因为 tap 列表为空就跳过整段输出。修复后该例及无 bias 变体均逐元素通过。
- 内核用 8 个独立 NEON 累加器同时累加4个输出通道×2个相邻输出位置：每个输入向量复用4次、每个权重向量复用2次，末尾只做向量水平归约和加 bias。按 `Cout/4` 个输出通道块经 ORT `ThreadPool::TrySimpleParallelFor` 并行，各块写互不相交的输出通道；无静态可变状态。对应源码补丁已加入 [onnxruntime-1.28.2-armv7-neon.patch](../tools/native/patches/onnxruntime-1.28.2-armv7-neon.patch)，并验证可无冲突应用于原始 1.28.2 源码。

#### 真机确定性数值对照

验证介质：实际连接 `DOSMONO T2`（Android 7.0 / API 24 / armeabi-v7a / 四核 Cortex-A7）。工具：[conv_transpose_verifier.cpp](../tools/native/conv_transpose_verifier.cpp) 在设备上跑单个 FP32 ConvTranspose 节点；[conv_transpose_vectors.py](../tools/native/conv_transpose_vectors.py) 用固定随机种子生成权重、输入及桌面 ONNX Runtime CPU 参考输出。所有张量逐元素比较，而不只看长度/RMS。

- 4 线程：26 个用例全部通过，其中22个命中新直通内核（含4个真实 TTS 形状/链式长度基准）、4个专测不满足条件时回退（group=2、Cout/Cin 非4倍数、stride=40）。候选相对桌面参考的最坏绝对误差 **5.722e-6**，最坏相对 RMS **3.609e-7**；旧生产库同批最坏绝对误差约2.0e-6。此前“RMS/峰值整体掉30–45%”的幅度错误不再出现。
- 单线程：22个数值用例全部通过，最坏绝对误差同为 **5.722e-6**，确认无并发竞争依赖、偏置和边界处理正确。
- 覆盖目标形状：Piper `ups0` Cin256→Cout128,K16,S8,pad4；`ups1` 128→64同核参数；`ups2` 64→32,K8,S4,pad2；Matcha acoustic 256→256,K4,S2,pad1；以及无 bias、K=1、非对称 pad、dilation=2/3、多相位/空相位、output_padding、batch=2、尾部截断等。以上为小张量确定性单算子测试，不替代完整模型质量测试。

#### 真机性能：分层微基准与实际 Piper A/B

分层微基准在同一设备上装库后热机，再对每层交错运行旧生产库/新库各3轮、每轮7次推理，共每库每层21个样本取中位数（单位 ms，越小越好）：

| ConvTranspose 层 | 输入/输出形状 | 旧生产库 | 新库 | 加速 | 节省 |
|---|---|---:|---:|---:|---:|
| Piper `ups0` | Cin256/Cout128,K16,S8,Lin176→Lout1408 | 77.406 | 49.456 | 1.565× | 27.950 ms（−36.1%） |
| Piper `ups1` | Cin128/Cout64,K16,S8,Lin1408→Lout11264 | 253.096 | 132.321 | 1.913× | 120.775 ms（−47.7%） |
| Piper `ups2` | Cin64/Cout32,K8,S4,Lin11264→Lout45056 | 443.158 | 174.661 | 2.537× | 268.497 ms（−60.6%） |
| Matcha acoustic `up_blocks.0.2/conv` | Cin256/Cout256,K4,S2,Lin152→Lout304 | 35.480 | 20.558 | 1.726× | 14.922 ms（−42.1%） |

三个 Piper 上采样层微基准之和：**773.660 → 356.438 ms，节省417.222 ms（−53.93%，2.171×）**。这是纯算子微基准，不能直接当作整包延迟降幅。

完整 FP32 Piper 实际模型回归（生产 `en_US-lessac-low.onnx`，53个 phoneme ids，4线程；每库3次独立进程、每次5遍推理，共15个有效计时样本；旧/新交替顺序）：

- 旧生产库：中位 **1958 ms**（区间1858–2829 ms，含偶发调度离群），原生推理中位 RTF **1.332**。
- 新库：中位 **1683 ms**（区间1585–1840 ms），原生推理中位 RTF **1.182**。中位节省 **275 ms（−14.04%）**；剔除每次进程首遍后，稳态中位1948.5→1655.0 ms，节省293.5 ms（−15.06%）。原始日志：[piper-ab-native.log](../verification/device-candidates/convt-2026-12-19/piper-ab-native.log)。
- **仍未达到 RTF<1**：本轮只把原始 Piper 从约1.33×实时降到约1.18×实时，主瓶颈仍在大量 FP32 Conv/其他算子及整图调度；不能把零欠载宣传成引擎已快于实时，自适应预缓冲继续保留。

#### 安装最终 APK 后的端到端真机验证

- **TTS 质量回听**：`TtsQualityInstrumentedTest` 通过（59 s）。中文三条经实际 `:tts` Binder 服务合成 Matcha int8+Vocos int8，再离线 Paraformer 回听：天气句逐字一致、提醒句逐字一致、核对句仅句号变问号；`zh_weather/zh_check/zh_book` RMS 0.1436/0.1494/0.1568、峰值0.8367/0.8364/0.6978、耗时4279/2964/3541 ms，均为非有限值0、削波0。英文 FP32 Piper 句子 “Hello, welcome to ShengTan. This is an offline English test.”：RMS0.09245、峰值0.5798、无NaN/削波、耗时6138 ms；旧基线对应约0.0929/0.5529/6973 ms，波形量级一致，英文听感仍建议人工验收。结果：[tts-quality.json](../verification/device-candidates/convt-2026-12-19/tts-quality.json)、[quality-instrument.txt](../verification/device-candidates/convt-2026-12-19/quality-instrument.txt)。
- **真实 AudioTrack 连续播放**：`TtsContinuityInstrumentedTest.realAudioTrackPlaybackUsesPrebufferToAvoidUnderruns` 通过（OK，123 s；tag `convt-final`）。四种中英负载全部 `finished:true`、**underrunCount=0**；首音/结束为中文多句8809/17339 ms、英文多句8601/17657 ms、中英句级15052/24644 ms、中英词级17961/27534 ms；首块后最小缓冲327/327/327/331 ms，未再跌到0。证据：[tts-playback-convt-final.json](../verification/device-candidates/convt-2026-12-19/tts-playback-convt-final.json)、[playback-final-instrument.txt](../verification/device-candidates/convt-2026-12-19/playback-final-instrument.txt)。
- 测试环境注记：该 Android 7 ROM 的 `am instrument -w -r` 在每次测试完成并上报 `OK` 后，会由系统进程 `InstrumentationWatcher` 抛出与 `targetPackage` 空值有关的 NPE 并软重启 framework；这是 `com.android.server` 的既有测试框架缺陷，不是本库 native 崩溃，结果文件已在测试结束时落盘。旧生产应用日志中未发现由新直通内核导致的 SIGBUS/SIGSEGV/非法指令或错误识别。

#### 当前状态

新库已放入 `app/src/main/jniLibs/armeabi-v7a/libonnxruntime.so`，debug APK 已重新构建并安装到真机；旧安全基线保留于 `.cache/ort-quant-neon.so`，最终候选副本为 `.cache/ort-convt1d-neon-final.so`。本轮完成了“修复数值错误并真机采纳有效算子”，但 **RTF<1 与首音延迟压缩的总体目标仍未完成**；后续应继续从其余 FP32 Conv/整图开销压缩，而非继续把已修复的 ConvTranspose 视作错误候选。

## Round 4：继续攻中文 Matcha/Vocos 热点，与 Piper 做真机对比（2026-12-19）

> 以下为最新状态，版本/哈希覆盖上文 Round 3 的“当前生产”标记；Round 3 的记录保留为历史与回退基线。完整机器可读证据：[round4-verification.json](../verification/device-candidates/matcha-round4-2026-12-19/round4-verification.json)。

### 1. 先定位：中文生产路径当前由谁承担，钱花在哪里

- 实际 `:tts` 服务中，**中文纯文本走 Matcha int8 acoustic + Vocos int8 vocoder**（同一 `VoiceEngine.ensureTts()`），**英文走 FP32 Piper**；中英混合由两个 worker 并发合成后按原顺序回传。因此“中文 vs Matcha”不是两套独立产品路径：中文就是 Matcha，而 Piper 主要承担英文。
- Round 3 的 ConvTranspose 修复对中文也有收益但有限：Matcha acoustic 约 `2918.5 → 2867.5 ms`（约 −51 ms），Vocos 不使用 ConvTranspose。中文 Matcha 的大头在 FP32 Conv、FP32 MatMul、Softplus 以及 Vocos 的 `DynamicQuantizeMatMul`；继续只抠 ConvTranspose 已很难推动中文明显加速。
- Round 3 库在真机的 Matcha acoustic ORT profile（每次推理摊销）：Conv 约1176 ms、MatMul约689 ms、Softplus约234 ms、Sin约234 ms、Mul约179 ms、Add约164 ms、DynamicQuantizeMatMul约122 ms、Tanh约81 ms、ConvTranspose约61 ms。Vocos int8 profile：DynamicQuantizeMatMul约684 ms、Gelu约89 ms、Conv约73 ms。由此选定两个低风险、与算子数值等价的 ARMv7 线程化缺口：**Sin/Cos 单线程执行**与 **Tanh 成本估计过低导致未分片**。

### 2. Round 4 落地的两个优化

- **Sin/Cos：ARMv7 大张量分片到 ORT intra-op 线程池。** 上游 `Sin<float>` / `Cos<float>` 直接对整张量调用 Eigen `.sin()`/`.cos()`，没有并行；真机上一个 `[1,304,1024]` Sin 在一个核上约20 ms，Matcha instant-FFT/位置编码每轮有18个Sin节点。新实现仅在 ARMv7 NEON、float、元素数≥32768时用 `ThreadPool::TryParallelFor` 把互不重叠的连续区间分给线程，每个区间仍执行原来的 `ConstEigenVectorArrayMap::sin()/cos()`；小张量保持原路径。Vocos 的位置编码 Sin/Cos 同样受益。
- **Tanh：修正 ARMv7 上的成本估计，让已有线程化框架真正分片。** `MlasComputeTanh<float>` 在 ARMv7 已是 NEON 向量化多项式，但 `Tanh::Cost()` 上游返回1，ORT `ElementWiseKernel` 因此不拆分，整个张量只在调用线程执行。仅在 ARMv7 NEON 把成本估计改为24后，原有并行循环把连续切片分别调用**同一个** `MlasComputeTanh`；数值算法未改，也没有新增自写近似。
- 两处改动均已加入 [onnxruntime-1.28.2-armv7-neon.patch](../tools/native/patches/onnxruntime-1.28.2-armv7-neon.patch)（现含7个文件），并在原始 ORT 1.28.2 解包副本上 `git apply --check`/实际应用验证可复现当前构建源码。

### 3. 单算子逐元素验证：不是“差不多”，是逐 bit 相同

设备上使用同一单节点 FP32 ONNX 模型，对 Round 3 库（`3DDF…`）与 Round 4 最终库（`4A6E…`）输出做原始位模式比较，并与桌面 ONNX Runtime 1.32 CPU 参考比较。14个用例覆盖大张量、奇数尾部、阈值上下和广域输入：

| 算子用例（元素数） | Round 3 | Round 4 | 加速 | Round3→Round4 不同bit数 |
|---|---:|---:|---:|---:|
| Sin `[1,304,1024]`，311,296 | 20.594 ms | 5.547 ms | 3.713× | **0** |
| Sin `[1,152,1024]`，155,648 | 10.491 ms | 2.797 ms | 3.751× | **0** |
| Cos `[1,304,1024]`，311,296 | 38.167 ms | 9.983 ms | 3.823× | **0** |
| Tanh `[1,256,304]`，77,824 | 3.457 ms | 1.027 ms | 3.366× | **0** |
| Tanh `[1,65537]`，广域输入 | 2.878 ms | 0.901 ms | 3.194× | **0** |

全部 **14/14** 用例 Round3 与 Round4 **逐 bit 一致**；最终库4线程与1线程输出也 **逐 bit 一致**；对桌面 ORT 的最大绝对差仅来自既有 MLAS Tanh 多项式与桌面实现（≤4.2e-7），Sin/Cos 为0。低于阈值的 Sin 16384/ Cos 4096/小 Tanh 走原路径，耗时与原库相当。

### 4. 中文 Matcha + Vocos 原生阶段真机 A/B

使用生产 `model-steps-3-int8.onnx` 与 `vocos-16khz-univ-int8.onnx`，设备端原生 `matcha_stage_profiler`，固定22个中文 token、4线程、speed1.0、noise_scale1.0、每进程连续6遍；每库两轮独立进程（旧/新交替），丢弃每进程首遍冷启动，每库每阶段10个稳态样本取中位（ms）：

| 原生阶段（同一 mel，约4.816 s 音频） | Round3前旧生产 `DD905…` | Round3 `3DDF…` | **Round4 最终 `4A6E…`** | Round4 vs Round3 |
|---|---:|---:|---:|---:|
| Matcha int8 acoustic | 2918.5 | 2867.5 | **2637.0** | **−230.5 ms（−8.04%）** |
| Vocos int8 vocoder | 841.5 | 842.5 | **824.0** | −18.5 ms（−2.20%） |
| Vocos频谱结果转置（profile 中的 transpose） | 12.0 | 11.0 | 12.0 | — |
| ISTFT | 39.0 | 39.0 | 39.0 | — |
| **合计（中位开销相加）** | **3811.0** | **3760.0** | **3512.0** | **−248.0 ms（−6.60%）** |
| **单次合成总 RTF** | 0.791 | 0.781 | **0.729** | 已快于实时 |

- 相对 Round3，Round4 主要收益是 acoustic **−230.5 ms** 中 Sin/Tanh 合计；相对 Round3前旧生产库，总计 **−299 ms（−7.85%）**。Vocos −18.5 ms 来自位置编码 Sin/Cos 分片。无profile实测；ORT profile中的 Sin 总耗时约 `233.8→64.1 ms/run`，Tanh约 `81.3→26.9 ms/run`，Vocos Sin与Cos各约 `10.3→2.9 ms/run`，与墙钟收益方向一致（profile逐节点开销较大，不做绝对值相加结论）。
- **隔离原生中文单次合成已明显快于实时：** Matcha int8 acoustic 2637 ms + Vocos int8 824 ms + 谱重排/ISTFT约51 ms ≈3512 ms生成约4816 ms音频，总RTF约 **0.729**；仅acoustic就约0.548×实时。此为固定22 token单次原生路径，不等于真实多句Binder服务整体RTF。
- 最终profile剩余大头（每次运行摊销）：Matcha acoustic仍为 FP32 Conv约1145.6 ms、MatMul约691.2 ms、Softplus约232.4 ms、Mul约180.3 ms、Add约166.9 ms、DynamicQuantizeMatMul约122.1 ms、Sin约64.1 ms、Transpose约62.9 ms、ConvTranspose约61.6 ms、Tanh约26.9 ms；Vocos仍为 DynamicQuantizeMatMul约661.1 ms、Gelu约93.2 ms、Conv约78.2 ms。下一步应评估 FP32 Conv/MatMul微内核、Softplus向量化与 Vocos 动态量化GEMM；本轮不把未验证的近似数学塞进生产。

### 5. 安装 Round 4 最终 APK 后的真实服务对比（中文 / 英文 Piper / 混合）

- 最终库 `libonnxruntime.so`：14,241,912字节，SHA-256 `4A6E78B558CE55632297C6F7E6D829363C6C6E6EFC5067163C06F740D8622094`。debug APK：474,964,250字节，SHA-256 `1F1153D38D37D9F0B6673709066183F69442D3C2BD309C1262C5FA79BABF153E`；已于 `2026-12-19 02:23:51` 安装到真机 `/data/app/com.f300.aiptt-2/base.apk`，设备内APK MD5 `30E9196759CB233E46694222D2B6CB4C` 与本地一致。版本号仍为 `0.3.20 / versionCode 31`（仅native二进制与debug包更新）。最终副本保留于 `.cache/ort-matcha-parallel-final.so`，Round3基线仍为 `.cache/ort-convt1d-neon-final.so`。
- **实际 APK 质量回听通过（TtsQualityInstrumentedTest，OK，53.6 s）：** 中文三条仍经真实 `:tts` Binder 服务输出并离线 Paraformer 回听：天气句逐字一致、提醒句逐字一致、核对句仅句号变问号；RMS 0.14547/0.15413/0.162995、峰值0.78866/0.72233/0.70880、耗时 **3777/2750/3237 ms**（Round3同测试为4279/2964/3541 ms、旧生产基线约5019/2987/3463 ms）；全部 nonFinite=0、clipped99=0。英文 Piper：RMS0.09335、峰值0.57815、耗时6050 ms（Round3约6138 ms），仍为合理波形。质量指标为单次运行，随机时长与设备热状态会带来波动，但回听正确性和信号量级一致。证据：[Round4 tts-quality.json](../verification/device-candidates/matcha-round4-2026-12-19/tts-quality.json)、[quality-instrument.txt](../verification/device-candidates/matcha-round4-2026-12-19/quality-instrument.txt)。
- **原始 Binder 合成时间线（measureChineseEnglishAndSwitchingContinuity，repeats=1；非生产预缓冲播放路径）：**

| 负载 | Round3 首块/合成总/RTF | **Round4 首块/合成总/RTF** | 说明 |
|---|---|---|---|
| 纯中文多句 `zh_multi` | 9442 ms / 9798 ms / **1.158** | **8448 ms / 8808 ms / 1.041** | 合成总耗时约−990 ms（−10.1%），仍略慢于实时 |
| 纯英文多句 `en_multi` | 3796 ms / 11790 ms / 1.331 | 3823 ms / 11520 ms / **1.289** | 英文流式首块明显早于中文，但总吞吐慢于纯中文；Piper仍>1 |
| 中英句级切换 | 9348 / 20031 / 2.140 | **7726 / 19080 / 2.065** | Matcha与Piper并发争抢四核 |
| 中英词级切换 | 4832 / 23619 / 2.603 | **3637 / 23528 / 2.460** | 仍是最大体验债 |

  实际纯中文 `zh_multi` 本轮到 RTF **1.041**，仍高于隔离原生 Matcha 的 **0.729**：真实服务有前端/调度的额外开销与常驻组件竞争，不能把原生阶段0.73直接外推为APK实时。英文Piper该轮RTF1.289、此前完整Piper原生中位RTF约1.182，也仍>1。混合并发明显更慢，后续需考虑CPU配额/调度隔离。
- **真实生产 `SpeechPlayer` + AudioTrack 连续播放通过（OK，123.2 s，tag `round4-final`）：**

| 负载 | 预缓冲 | Round4 首音 / 播报结束 | 分块 | 实际欠载 | 首块后最小缓冲 |
|---|---:|---:|---:|---:|---:|
| 中文多句 `zh_multi` | 3000 ms | **8285 ms / 16807 ms** | 9 | **0** | 327 ms |
| 英文多句 `en_multi` | 4500 ms | 8624 ms / 17554 ms | 11 | **0** | 327 ms |
| 中英句级切换 | 5500 ms | **14601 ms / 24157 ms** | 12 | **0** | 327 ms |
| 中英词级切换 | 5500 ms | 19406 ms / 28815 ms | 13 | **0** | 329 ms |

  纯中文首音比Round3的8809 ms提前约524 ms、结束提前约532 ms；所有负载仍零欠载，Round3的预缓冲策略与最终库兼容。证据：[tts-playback-round4-final.json](../verification/device-candidates/matcha-round4-2026-12-19/tts-playback-round4-final.json)、[playback-instrument.txt](../verification/device-candidates/matcha-round4-2026-12-19/playback-instrument.txt)、[tts-continuity-round4-final.json](../verification/device-candidates/matcha-round4-2026-12-19/tts-continuity-round4-final.json)。

### Round 4 小结

- **已采纳并真实安装验证。** 中文 Matcha/Vocos从“只能靠ConvTranspose小修”推进到真正的激活热点治理：原生隔离单次合成总RTF约 **0.729**，相对Round3约−6.6%、相对Round3前生产库约−7.85%；实际APK纯中文吞吐约提升10%，真实AudioTrack仍零欠载，中文回听正确。
- **尚未全面实时：** 真实纯中文服务RTF约1.041（仍略>1），纯英文Piper约1.18–1.29（>1），中英混合约2.1–2.5（远>1）。剩余主战场是 FP32 Conv/MatMul、Softplus、Vocos DynamicQuantizeMatMul/Gelu，以及并发worker的四核争用；当前仍保留自适应预缓冲，不宣称目标已完成。

## Round 5：ARMv7 NEON 向量 Softplus，真实纯中文服务首次降到 RTF<1（2026-12-19）

> 以下为最新生产状态，版本/哈希覆盖 Round 4。机器可读证据：[round5-verification.json](../verification/device-candidates/matcha-round5-2026-12-19/round5-verification.json)。

### 1. 目标选择与实际输入分布

Round 4后 Matcha acoustic中 Softplus仍是约232 ms/run的大头。用桌面ORT运行生产 `model-steps-3-int8.onnx` 并把42个Softplus节点的输入加入图输出，采样到2,104,320个真实激活值：范围 **−35.25…+20.36**，中位约0.006，99%在约[−2.36, 2.52]，约49.2%为负；仅0.069%绝对值>10。原实现 `Eigen exp/log1p` 在ARMv7上每元素标量昂贵。由此设计无溢出的等价向量化路径，而不是改模型或近似整段网络。

### 2. 实现：`softplus(x)=max(x,0)+log1p(exp(-|x|))`

- 在 `activations.h` 为 `Softplus<float>` 增加显式特化声明，在 `activations.cc` 实现 ARMv7 NEON路径；其他架构/类型继续走原Eigen代码。
- `y=exp(-|x|)` 由 ORT已有 `MlasComputeExp<float>` 的ARMv7 NEON向量exp计算；每256个float分块，原地安全（输入输出可重叠）。
- `log1p(y)=y*P12(y)`，`P12` 是 `log1p(y)/y` 在 `[0,1]` 上的12次Chebyshev拟合（`P(0)=1`，保证很小的负输入尾部有正确相对精度），用4路NEON Horner求值；float32标量/向量Horner对libm log1p的最大相对误差设计值约2e-7。
- 尾部不足4元素走标量；NaN保持为NaN，+Inf→+Inf，−Inf→0，与桌面ORT/旧实现一致。
- 补丁现含8个修改文件：[onnxruntime-1.28.2-armv7-neon.patch](../tools/native/patches/onnxruntime-1.28.2-armv7-neon.patch)（33,161字节，SHA-256 `00981D8AFFDEAA37B5C8A35499B3E457D04C0792896FC1574BE515F28CE4BEFF`），重新在原始ORT 1.28.2副本上验证 `git apply --check`/实际应用，与构建源码哈希一致。

### 3. 单算子真机数值与性能（Round 4 `4A6E…` → Round 5 `D77C…`）

| Softplus 输入（4线程） | 元素数 | Round4 | **Round5** | 加速 | Round5 vs Round4 最大绝对差 | 4线程vs1线程 |
|---|---:|---:|---:|---:|---:|---:|
| 实际Matcha采样，范围−35.25…20.36 | 77,824 | 12.433 ms | **1.787 ms** | **6.96×** | 1.192e-7 | 逐bit相同 |
| 实际采样随机打乱，奇数长度 | 100,003 | 11.308 ms | **2.316 ms** | **4.88×** | 2.384e-7 | 逐bit相同 |
| 均匀广域 −40…40 | 65,537 | 6.997 ms | **1.467 ms** | **4.77×** | 2.384e-7 | 逐bit相同 |
| 极端广域 −100…100 | 32,768 | 3.335 ms | **0.822 ms** | **4.06×** | 2.384e-7 | 逐bit相同 |
| 近零正态 N(0,1) | 32,768 | 3.950 ms | **0.828 ms** | **4.77×** | 2.384e-7 | 逐bit相同 |
| 线性网格 −20…20 | 65,537 | 7.314 ms | **1.482 ms** | **4.94×** | 4.768e-7 | 逐bit相同 |
| 极广线性网格 −105…90 | 65,537 | 6.368 ms | **1.503 ms** | **4.24×** | 2.384e-7 | 逐bit相同 |

- 8个有限用例对桌面ORT最大绝对差 **≤4.768e-7**；对正常范围输出最大相对差 **≤3.43e-7**（约1–3 ulp）；全部非有限值0。特殊值用例 `[NaN,+Inf,−Inf,±0,±1e-30]`：NaN/Inf语义与Round4及桌面一致。
- 已知边界：ARMv7 MLAS exp路径会把 `x≲−87.3` 的次正规输出（<1.175e-38）冲刷为0；如x=−88时旧值6.05e-39、新值0，绝对误差6e-39。实际Matcha采样最小输出4.89e-16是正规数，不受影响。该差异只在极端压力用例出现，不能宣称极端次正规区间逐bit相同。

### 4. 真实 Matcha/Vocos 阶段收益

同一原生 `matcha_stage_profiler`，生产int8模型，固定22个中文token、4线程、noise_scale1.0、每进程6遍取后5个稳态样本；Round4最终库与Round5候选交替两轮，每库每阶段10个稳态样本中位（ms）：

| 原生阶段 | Round4 `4A6E…` | **Round5 `D77C…`** | 变化 |
|---|---:|---:|---:|
| Matcha int8 acoustic | 2646.5 | **2449.5** | **−197.0 ms（−7.44%）** |
| Vocos int8 vocoder | 825.5 | **825.5** | 0（不经过Softplus的Vocos路径未变） |
| transpose + ISTFT | 51.0 | 51.0 | — |
| **合计（单次合成约4.816 s音频）** | 3523.0 | **3326.0** | **−197.0 ms（−5.59%）** |
| **总计 RTF / 仅acoustic RTF** | 0.732 / 0.550 | **0.691 / 0.509** | 已明显快于实时 |

相对Round4前旧生产库DD905（Round4文档同口径总计约3811 ms），Round5总计 **−485 ms（约−12.7%）**。真实Matcha图中ORT profile显示 Softplus算子自体约 **232.4→49.4 ms/run**（约4.7×，中位每节点约0.974 ms）；该轮profile整体受系统负载影响其他算子偏慢，故端到端结论只取无profile交替墙钟。证据：[matcha-stage-round4-vs-round5.log](../verification/device-candidates/matcha-round5-2026-12-19/matcha-stage-round4-vs-round5.log)。

### 5. 安装 Round 5 最终 APK 后的真实服务与中文/Piper对比

- 最终 `libonnxruntime.so`：14,242,728字节，SHA-256 `D77CB6B1BD5A57383744CDC170E7552CF621FBAF1694ED9F015FB42EF17A8D62`。debug APK：474,964,250字节，SHA-256 `4E98A303225262015B6649677DEAD4F78B868080B7F3D4CE10FF137144074E9D`，MD5 `EAE617E59431C5776D6C13C056DAFB96`；于 `2026-12-19 09:04:45` 安装到真机 `/data/app/com.f300.aiptt-1/base.apk`，设备内MD5与本地一致。版本号仍 `0.3.20 / versionCode 31`。最终副本 `.cache/ort-matcha-softplus-final.so`，回退库 `.cache/ort-matcha-parallel-final.so`。
- **实际APK质量回听通过（TtsQualityInstrumentedTest，OK，53.6 s）：** 三条中文离线Paraformer回听全部正确：天气句逐字一致、提醒句逐字一致、核对句仅句号变问号；`zh_weather/zh_check/zh_book` RMS 0.15054/0.15578/0.15417、峰值0.80578/0.69791/0.74554、耗时4237/2746/3132 ms，均 nonFinite=0、clipped99=0。英文Piper（未改路径）RMS0.08666、峰值0.57222、耗时6121 ms，无NaN/削波。单次耗时与RMS受随机时长/热状态影响，不用于计算Softplus加速比。证据：[tts-quality.json](../verification/device-candidates/matcha-round5-2026-12-19/tts-quality.json)、[quality-instrument.txt](../verification/device-candidates/matcha-round5-2026-12-19/quality-instrument.txt)。
- **真实 `:tts` Binder原始合成时间线（repeats=1，非生产预缓冲播放路径）：**

| 负载 | Round4 首块/合成总/RTF | **Round5 首块/合成总/RTF** | 变化 |
|---|---|---|---|
| 纯中文多句 `zh_multi` | 8448 ms / 8808 ms / 1.041 | **7655 ms / 8019 ms / 0.948** | 首块−793 ms；合成总−789 ms（−8.96%），**首次实测RTF<1** |
| 纯英文多句 `en_multi` | 3823 / 11520 / 1.289 | 3566 / 11372 / 1.310 | Piper未改，差异属随机时长与热状态，仍约1.3×实时 |
| 中英句级切换 | 7726 / 19080 / 2.065 | **6810 / 17558 / 1.880** | 中文片段加速带来改善，但仍远>1 |
| 中英词级切换 | 3637 / 23528 / 2.460 | 4938 / 23176 / 2.502 | 并发调度主导，与Round4同量级 |

  **里程碑：纯中文真实多句服务合成总耗时从Round3的9798 ms→Round4的8808 ms→Round5的8019 ms，本轮实测RTF0.948<1，比Round3快1779 ms（−18.16%）。** 但英文Piper仍约1.3×实时，中英混合仍约1.9–2.5×，不能说整体已实时。实际纯中文0.948也仍高于隔离原生Matcha阶段0.691，真实服务前端/调度和常驻进程竞争仍需优化。
- **真实生产 `SpeechPlayer` + AudioTrack通过（OK，124.2 s，tag `round5-final`）：** 四负载全部 `finished:true`、**underrunCount=0**。中文多句首音8273 ms/结束16808 ms，剩余最小缓冲327 ms；英文多句8950/17943 ms；句级切换14799/24328 ms；词级切换18452/28065 ms；最小剩余缓冲327/327/327/335 ms。Round5合成更快但真实首音与Round4（8285 ms）基本持平：首块等待仍由前置合成延迟和3000 ms预缓冲门控共同决定；本轮没有降低生产预缓冲门限，也未牺牲零欠载安全边际。证据：[tts-playback-round5-final.json](../verification/device-candidates/matcha-round5-2026-12-19/tts-playback-round5-final.json)、[tts-continuity-round5-final.json](../verification/device-candidates/matcha-round5-2026-12-19/tts-continuity-round5-final.json)。

### Round 5 小结与后续

- **已采纳、已安装最终APK、已通过真实质量/回听/连续播放。** Softplus 单算子4–7×加速，真实Matcha acoustic约−197 ms（−7.44%），原生单次合成总RTF约0.691；真实纯中文多句服务首次实测降到RTF0.948<1，且仍零欠载。
- **剩余性能债：** 真实英文Piper约1.3×实时、中英混合约1.9–2.5×仍明显>1；中文若要继续压低首音，需要攻FP32 Conv/MatMul、Vocos `DynamicQuantizeMatMul/Gelu` 或并发调度/预缓冲门控。Softplus的次正规尾部冲刷为已知微小数值差异，不作为性能之外的精度倒退；生产未观测到异常。

## Round 6：消除中英混合的双会话CPU过度订阅，单worker按原序合成（2026-12-19）

> 最新生产状态覆盖上文 APK 哈希；native 库仍是 Round 5 的 `D77C…`，不再重复改算子。机器可读证据：[round6-verification.json](../verification/device-candidates/mixed-serial-2026-12-19/round6-verification.json)。

### 1. 问题与改动

- Round 5 的真实服务中，纯中文已RTF0.947<1，纯英文约1.25–1.31，但中英混合仍RTF1.87–2.50、AudioTrack首音9.3–18.5 s。原因不在单个算子，而在 [TtsEngineService.kt](../app/src/main/java/com/f300/aiptt/TtsEngineService.kt) 的混合请求同时启动 `f300-tts-matcha-worker` 与 `f300-tts-piper-worker`：Matcha与Piper两套ORT会话各自配置4个intra-op线程，同一四核A7上实际形成8个计算线程争用，互相冲刷权重缓存。真机原生并发探针也复现：两者重叠计算时Piper单遍从约1.7 s涨到3–6 s，Matcha也会被拖慢；串行运行时各自恢复纯语言速度。
- **Round 6只改调度器，不改模型、不改合成文本、不改返回顺序、不改native库。** `runOrderedPipeline` 仅在 `chinese.isNotEmpty() && english.isNotEmpty()` 时启动一个 `f300-tts-mixed-serial-worker`，按原始 `items.indices` 顺序逐项判断语言并调用Matcha或Piper；单个引擎继续使用全部4线程。纯中文或纯英文请求仍走原 worker 路径，完全不受混合分支影响。
- 原有每项 `slots`、`PREFETCH_WINDOW=4` 信号量、token取消/失败传播、Piper空token回退、16,384样本Binder分块全部保留。混合时只让一个计算会话实际运行，避免CPU过度订阅，同时仍按用户原文顺序返回块。
- 回退材料：Round 5 APK `.cache/app-debug-round5-d77c.apk`、旧服务源码 `.cache/TtsEngineService.round5.kt`。Round 6最终APK副本 `.cache/app-debug-round6-mixed.apk`。

### 2. 真实 `:tts` Binder 合成时间线（repeats=1，非生产预缓冲播放）

| 负载 | Round5 首块/合成总/RTF | **Round6 首块/合成总/RTF** | 结果 |
|---|---|---|---|
| 纯中文多句 `zh_multi` | 7655 ms / 8019 ms / 0.948 | 7653 / 8010 / **0.947** | 纯中文路径不变，保持RTF<1 |
| 纯英文多句 `en_multi` | 3566 / 11372 / 1.310 | 3407 / 10835 / **1.252** | 纯英文路径未改，小幅差异来自随机时长/热状态，仍>1 |
| 中英句级切换 | 6810 / 17558 / 1.880 | **2877 / 14314 / 1.562** | 首块 **−3933 ms（−57.8%）**；合成总 **−3244 ms（−18.5%）** |
| 中英词级切换 | 4938 / 23176 / 2.502 | **1817 / 17415 / 1.869** | 首块 **−3121 ms（−63.2%）**；合成总 **−5761 ms（−24.9%）** |

- 原始Binder消费者不做预缓冲，混合仍产生模拟饥饿，词级切换分块数相同（13块）但串行到达造成模拟饥饿次数9次、累计7229 ms（Round5为4次、10238 ms）；这是合成仍慢于实时与串行分块的体现，不能把生产零欠载归因于原始Binder。生产真实AudioTrack结果才是交付判据。

### 3. 真实安装 APK 与 AudioTrack 回归

- 最终debug APK：474,964,250字节，SHA-256 `A2704D4395E0FDA1890C46670264F94D3E966181CE519BE30A7CE4E899AA4685`，MD5 `7C797938B21F89AD2B5F1D1528ED5693`；于 `2026-12-19 09:34:35` 安装至 `/data/app/com.f300.aiptt-2/base.apk`，设备内MD5与本地一致。打包的 `libonnxruntime.so` 仍是 Round5的D77C最终库（SHA-256 `D77CB6B1…17A8D62`）。版本号仍 `0.3.20 / versionCode 31`。
- **真实生产 `SpeechPlayer` + AudioTrack通过（OK，111.1 s，tag `mixed-serial-1`）：**

| 负载 | 预缓冲 | Round5 首音 / 结束 | **Round6 首音 / 结束** | 首音改善 | 欠载 |
|---|---:|---:|---:|---:|---:|
| 中文多句 | 3000 ms | 8273 / 16808 ms | **8098 / 16624 ms** | 小幅/波动 | **0** |
| 英文多句 | 4500 ms | 8950 / 17943 ms | **8755 / 17927 ms** | 小幅/波动 | **0** |
| 中英句级切换 | 5500 ms | 14799 / 24328 ms | **9275 / 18656 ms** | **首音−5524 ms（−37.3%），结束−5672 ms** | **0** |
| 中英词级切换 | 5500 ms | 18452 / 28065 ms | **11604 / 20886 ms** | **首音−6848 ms（−37.1%），结束−7179 ms** | **0** |

  四负载均 `finished:true`、**underrunCount=0**；首块后最小剩余缓冲327/327/327/359 ms。中英混合真实播放首音从约15–18.5 s降到约9.3–11.6 s，结束时间同步提前约5.7–7.2 s，且未牺牲连续性安全边际；预缓冲门限本轮未改。
- **最终APK质量回听通过（TtsQualityInstrumentedTest，OK，55.0 s）：** 三条中文离线Paraformer回听仍全部正确（核对句仅句号变问号），`nonFinite=0`、`clipped99=0`；英文Piper波形量级正常。单次耗时/RMS受随机时长与热状态影响，纯语言吞吐以重复/多轮测量为准。证据：[tts-quality.json](../verification/device-candidates/mixed-serial-2026-12-19/tts-quality.json)、[tts-playback-mixed-serial-1.json](../verification/device-candidates/mixed-serial-2026-12-19/tts-playback-mixed-serial-1.json)、[tts-continuity-mixed-serial-1.json](../verification/device-candidates/mixed-serial-2026-12-19/tts-continuity-mixed-serial-1.json)。

### Round 6 小结

- **已采纳并安装验证。** 不改一行业务模型或native算子，仅消除双神经TTS会话在四核A7上的8线程过度订阅，真实中英混合首音提前约5.5–6.8 s、合成吞吐提升约18–25%，真实AudioTrack仍零欠载；纯中文继续保持RTF0.947<1。
- **剩余：** 纯英文Piper仍约1.25×实时且原始首块较早但整句合成偏慢；混合原始合成RTF仍1.56–1.87>1、真实首音仍9.3–11.6 s。后续若继续提升，优先考虑Piper Conv/整句开销或进一步压缩混合调度的等待时间；单纯再降低预缓冲会威胁当前零欠载安全边际，不采用。
