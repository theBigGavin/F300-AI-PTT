# Piper streaming P3：安全路由、前置回退与 T2 真实热标定（2026-12-21）

## 状态

- 延续 P2b 的结论：**不晋级生产，候选仍默认 OFF**。P3 只让显式启用的候选更安全，并修正 P2 暴露的三个工程问题。最终候选 APK SHA-256 `814B5E6F924BA18E384D8F2AE1654A704358D54AA985E5560120E304AFCA3D95`，单测 **113 / 0 failures**。
- 1 已完成：`MODE_STREAMING`（Binder 数值仍为1）表示 **safe-auto**。实际 `F<=272` 才走单块即时 streaming；实际 `272<F<=688` 一律走整句精确增益 reference；`F>688` 由 native 拒绝解码并回退。原先两块 streaming 的冻结首块增益路径已从生产 JNI 删除。
- 2 已完成：controller 在 `ensureEngine()` 和 native encoder 之前运行轻量帧数预估；预估超过740帧（相对已验证上限688留出余量）直接调用真实 sherpa `OfflineTts` 整句回退。预估不会放行长句；漏判仍由 native `F>688` 兜底。
- 3 已完成：热读数改为候选启用期间的4Hz原始采样+非对称EWMA；**最终阈值仍为 CPU WARM 50.5 / HOT 51.0 / CRITICAL 51.5°C、滞回0.3°C**，但真实证据把它的契约修正为**候选准入熔断**：WARM允许；HOT新请求交生产回退；CRITICAL中止正在运行的实验候选，若候选尚未交付任何PCM则同一句无缝交真实生产回退；**生产 OfflineTts 回退永不被热看门狗取消**。看门狗改为200ms持续观察（修复仅在空闲等待、漏采回退高温的竞态）。真实压力探针在最终构建上观察到完整 `NORMAL→WARM→HOT→CRITICAL`，1句活动候选被中止并无缝回退，32/32句 finished、全零 underrun；真实原始CPU最高60.704°C、EWMA最高60.270°C。电池阈值保持40/43/46°C，但T2电池读数在真实负载/压力下恒为20°C，不能作为CPU热证据。

完整数字、产物哈希、真机日志与残余风险见 [P3 REPORT.md](../verification/tts-eval-2026-12-21/p3-integration/REPORT.md) 和 [summary.json](../verification/tts-eval-2026-12-21/p3-integration/summary.json)。

## 1. 按 utterance 的安全路由

- `piper_streaming_jni.cpp` 在 encoder 返回实际 latent 长度后决定有效路由：仅 `F<=272` 且请求为 streaming 时走单块即时路径；任何多块请求都走 reference 累加、整句 `match_gain`、整句软限幅/淡入淡出后再按块交付。`effectiveMode` 加入 native metrics（1=单块即时，0=整句 reference，-1=未走PCM）。
- 单块 reference 与单块 streaming 都是“一次 decoder + 整句增益”，因此无需用不稳定的预估来选择两条不同解码路径；真正影响安全的是多块不再冻结首块增益。
- 原 P2 `PiperStreamingP2SeamInstrumentedTest` 保留为历史证据并 `@Ignore`，因为其断言依赖已删除的两块 streaming 行为和旧热契约。新契约由 `PiperStreamingP3RoutingInstrumentedTest` 覆盖；`routing-final/result.json` 为17/17通过（路由契约冻结后的候选构建；最终APK的JNI safe-auto/帧预算/解码交付路径未变，后续只改热策略与热测试计数器）。最终APK在热验证后两次复测路由时，`default_off`/`preload_ready` 通过，但第一条 weather 被真实热保护分别降级为 `thermal_critical`/`thermal_hot` 回退，路由候选断言未执行；证据保存在 `routing-final5-hot-attempts/`，不把它说成最终APK重新取得17/17。

## 2. encoder 前帧数预估

- 生产紧凑前端 token/ID 展开后，帧数不是字符数或 token 数的单变量函数。P3 在 host 用真实 FP32 encoder 对生产紧凑前端生成的338条 utterance × 8次随机采样共2,704次运行，拟合每 token ID 一个权重的 ridge 加性时长模型（154个权重+截距，alpha=10）。工具：[calibrate_frame_router.py](../tools/streaming/calibrate_frame_router.py)、[compact_frontend.py](../tools/streaming/compact_frontend.py)、[fit_frame_router.py](../tools/streaming/fit_frame_router.py)。
- 5折按 utterance 交叉验证：MAE 24.99帧、RMSE 35.00帧、R²=0.9921。以预估值 >740 为直接回退：68条“所有采样都 >688”的 utterance 中命中65（recall 95.59%），对“所有采样都 ≤688”的 utterance 0误回退；1条实际跨688边界的 utterance 被提前回退，属于保守代价。
- 模型只可能把工作提前交给现有生产整句路径；任何未命中的 `F>688` 仍由 native 在 decoder 前拒绝。候选真实 `en_digits` 预估1017.0帧，真机日志直接显示 `pre_encoder_frame_guard: predictedF=1017.0 guardF=740.0 validatedMaxF=688`，outcome无 native metrics，`fallbackMs≈18.3 s`、无 raw PCM。

## 3. T2 真实热标定

- 平台可读事实：`cpu-thmzone`/`gpu-thmzone` 内核声明 passive trip 70/85°C、critical 110°C，`thermal-cpufreq-0` 冷却状态0–3；但真实 TTS 和真实 CPU 压力下 `cooling_device0.cur_state` 始终0，频率仍可到1.3 GHz。旧70/78/85°C阶梯在该平台不可达；电池传感器恒20°C不可用于CPU热保护。
- 冷机观测 `p3-thermal-cal-r4`：52条真实回复全部 finished/零 underrun，4Hz采样2,013点；原始CPU 30.956–47.036°C，EWMA 31.435–46.649°C，GPU最高38.61°C。它只代表冷机短稳，不代表持续满载。
- **被否决的第一版**：47/48/49°C、滞回1°C。真实104条长稳中原始CPU到50.252°C、EWMA到49.848°C，104条中仅84条完成、20条 `error:thermal_critical`。证据 `p3-integration/normal-lowthreshold-r8-rejected/`。
- **被否决的第二版**：50.0/50.5/50.9°C、滞回0.3°C。104条中103条完成、1条 `error:thermal_critical`；原始CPU最高51.86°C、EWMA最高51.152°C。证据 `p3-integration/normal-final2-r8-one-critical/`。
- **被否决的第三版**：50.5/51.0/51.5°C首版仍把生产回退一起取消，且看门狗有等待竞态。热启动104条长稳 `normal-final3-r8-hotstart-critical/`：allFinished=false，66条COMPLETED、6条FALLBACK_COMPLETED、40个 `CANCELLED/thermal_critical` 结果；完整2,606点trace原始CPU最高 **54.272°C**、EWMA最高 **54.006°C**、GPU最高47.245°C。高温峰出现在每轮 `en_digits` 的**生产 OfflineTts 回退**期间，证明正常TTS本身可超过该阶梯；取消生产回退只会制造可听中断。该版被否决，仅保留证据。
- **最终契约**：保留50.5/51.0/51.5°C阶梯作为候选准入熔断。`PiperStreamingHost` 候选非OFF时每250ms采样，真实读数经 attack=0.25、decay=0.08 非对称EWMA；raw、filtered、GPU、电池、cooling、采样计数、有界trace与迁移写入debug diagnostics。`PiperStreamingController` 的200ms看门狗持续观察（空闲也更新状态）：CRITICAL中止活动候选；若候选尚未交付任何PCM，同一句无缝交真实生产回退；若已交付则保持取消/失败以避免重播截断。生产回退置 `fallbackActive=true`，看门狗不取消它，用户主动取消仍有效。HOT/CRITICAL新请求直接交生产回退，不报热错误。
- **最终真实压力证据** `stress-probe-final5-r1-result.json`（最终APK `814B…`，4个设备端真实 `yes` 忙循环 + 连续32次真实 AudioTrack 请求，无注温）：32/32 finished、全零 underrun、全部 `FALLBACK_COMPLETED/thermal_critical`；`abortedCandidateThermalCriticalCount=1`（第0句候选实际运行并产出 native metrics `frames=88,effectiveMode=1`，但rawSamples=0，由生产回退无缝完成），其余31句为CRITICAL准入直退。真实迁移：热启动先 `NORMAL→CRITICAL@52.664` 后回落至NORMAL；外部压力下再记录 **`NORMAL→WARM @50.7495°C → WARM→HOT @51.2281°C → HOT→CRITICAL @51.7778°C`**。原始CPU 47.036–60.704°C、EWMA最高60.270°C、GPU最高53.525°C。回复结束采样只记录CRITICAL，完整迁移以transitions为准；探针内无HOT完成项，`thermal_hot` 回退完成由正常长稳覆盖。
- 前一构建 `8DF…` 的压力探针 `archive-stress-probe-final4-r2-result.json` 记录6句正常候选后第6句在CRITICAL被中止返回 `CANCELLED/thermal_critical`，随后73句回退完成；它验证了看门狗对活动候选的中止能力，最终构建把该路径升级为无缝回退。该构建在热启动正常长稳前15条中仍出现3条候选 `CANCELLED`，故未交付。

## 4. 验证与边界

- Gradle `testDebugUnitTest`：113 tests / 0 failures。新增 `PiperFrameBudgetTest` 与 `ThermalGovernorTest`。
- T2 真机：路由契约冻结构建的路由接缝17/17；真实 `en_date` 多块 reference 后 AudioTrack `underrunCount=0`、RMS≈0.13499；真实 `en_digits` 直退无 encoder 白跑。最终构建因热启动复测被热降级拦在候选路由断言前，见第1节说明；热压力探针第0句仍实际运行候选并被CRITICAL中止后无缝回退，证明最终构建的候选路径与熔断均可用。
- 最终正常104条长稳 `p3-thermal-normal-r8-final5`（热启动最坏情况）：**104/104 finished、104/104 finalUnderruns=0**（`allFinished=true`、`allZeroUnderruns=true`）；4个候选 `COMPLETED/ok`，108个 `FALLBACK_COMPLETED`（94 `thermal_critical` 含 **24次候选被中止后无缝回退** + 70次CRITICAL准入回退，6 `thermal_hot`，8前置直退），无CANCELLED/FAILED。回复结束采样 CRITICAL62/NORMAL26/WARM10/HOT6；4,753点trace原始CPU 44.624–**60.704°C**、EWMA最高**60.025°C**、GPU最高53.525°C、239次真实迁移。该run主要走生产回退，验证的是热保护不破坏正常播报，不代表候选加速收益。
- 残余：帧数模型是统计预估而非保证；热阈值仅在一台T2、一个环境/供电状态下标定，T2传感器量化且读数远低于内核trip声明，不能直接套用到其他机型。最终热保护是**候选准入熔断**而非整机热关机：生产回退在外部4 `yes` + TTS 下实测原始CPU到60.7°C仍由内核管理；若产品要求生产路径也在某温度停机，需另行标定硬件安全阈值。热启动/压力下正常长稳会频繁回退，回退时延与候选加速收益需分开看。人工回听、设备端ASR与最终生产晋级仍不在P3范围，保持P2未签收结论；候选不晋级、不改默认OFF、不替换生产模型/ORT/APK。
