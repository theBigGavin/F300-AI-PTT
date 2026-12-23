# 事件记录：DOSMONO T2 上 app instrumentation 触发 system_server 崩溃并导致设备失联（2026-12-23，Round 100）

## 摘要

- **时间**：2026-12-23 04:30–04:36（第二次 instrumentation 于 04:36:27 结束）；设备随后从 ADB/USB 消失，至 04:48 及之后多次检查仍未恢复。
- **触发动作**：在 DOSMONO T2（Android 7.1 / API 24，Kiosk/Device Owner，0.4.1/38 kiosk `2fae64a5…`）上安装 release 测试 APK `com.f300.aiptt.test`，运行现有 instrumentation：
  1. `com.f300.aiptt.PronunciationProbeInstrumentedTest`：`OK (1 test)`，73.6s；结束后设备正常（`boot_count=221`，应用自动重启 main 28678 / asr 28696 / tts 28701 / frpc 28738，MainActivity t224，Kiosk LOCKED）。
  2. `com.f300.aiptt.TtsQualityInstrumentedTest`：`OK (1 test)`，56.3s；结束后约 04:36:27 设备失联。
- **现象**：`adb devices` 为空；`adb kill-server/start-server` 无效；Windows PnP 无 DOSMONO USB 设备（仅主机蓝牙/HID）；`fastboot devices` 为空；`pnputil /scan-devices` 被拒绝；轮询 >12 分钟无恢复。
- **影响**：设备当前不可达；**最终 app/审计/配置/健康状态未核验**。测试包 `com.f300.aiptt.test` 与测试 WAV/报告目录仍在设备上。无产品代码/APK 改动；git/干净克隆不受影响。
- **恢复条件**：需要**物理操作**（长按电源/断电重启，或重新插拔 USB/供电）；ADB/网络侧无法恢复。

## 时间线（2026-12-23）

| 时间 | 事件 |
|---|---|
| 03:56:44–04:25:23 | Round 99 单次连续 75 轮声学长稳完成；之后清理草稿，设备正常（main 15600/asr 15619/tts 15631/frpc 15663，boot 221，审计/配置正常）。 |
| 04:30–04:32 | 安装 `dist/F300-ShengTan-0.4.1/F300-ShengTan-0.4.1-release-androidTest.apk`（`com.f300.aiptt.test`）。运行 `PronunciationProbeInstrumentedTest`，OK（73.6s）；生成 `tts-probes/*.wav` 13 个；设备仍正常，boot 221，应用重启（main 28678…，t224）。 |
| 04:33 | 拉回 `tts-probes/*.wav` 到 `.cache/r100-tts-wavs/`。 |
| 04:33–04:36 | 运行 `TtsQualityInstrumentedTest`，OK（56.3s）；生成 `benchmark/quality-*.wav` 4 个 + `tts-quality.json`；拉回。 |
| 04:36:27 | 测试结束；随后 `adb shell` 报 `no devices/emulators found`；`settings` 命令报 `IActivityManager null`（system_server 正在崩溃/重启）。 |
| 04:36–04:48+ | `adb devices` 持续为空；重启 adb server、USB PnP 检查、fastboot、pnputil 扫描均无设备；设备未自动恢复。 |
| 04:48–05:10 | 主机侧整理 TTS 证据、写本事件记录与恢复脚本；设备仍不可达。 |

## 根因

- 与 **Round 58** 已记录的现象一致：该 DOSMONO Android 7 ROM 上运行 app instrumentation 结束时会触发 `InstrumentationWatcher` 空指针（`InstrumentationInfo.targetPackage on a null object reference`），导致 `system_server` 软重启/崩溃。Round 58 当时两次探针均出现 dropbox `system_server_crash`（boot_count 216→218），但设备随后自动恢复。
- 本轮第二次 instrumentation 后崩溃更严重：设备没有自动恢复，USB 也不再枚举，可能已断电/卡死，只能物理恢复。
- 流程问题：虽然 REMEDIATION 的 Round 58 记录里写了「后续避免在该设备上运行 instrumentation」，但该警告未出现在 `tools/release/README.md`/README 的显著位置；本轮为获得客观 TTS WAV 重新运行了已有 androidTest，低估了 ROM 崩溃风险。

## 已保留的 TTS 证据（失联前拉回）

- `verification/audit-2026-12-21/round100-tts-whisper-quality.json`、`round100-whisper-probe-results.json`、`round100-whisper-production-en-quality.json`、`round100-tts-quality.json`、`round100-pronunciation-instrument.log`、`round100-ttsquality-instrument.log`、`round100-tts-wavs/`（17 WAV）。
- 结论摘要：生产路由中文 TTS→生产 ASR 3/3 准确；生产英文句 `offline` 被 Whisper base.en/tiny 误听为 Flying/AirFline（需人工/更大模型确认）；原始 Matcha 英文 OOV 探针转写差（非生产 Piper 路由）。详见 `docs/release-notes-0.4.1.md` R100 条与 `round100-tts-whisper-quality.json`。

## 恢复步骤（设备重新可见后）

1. 物理断电重启/重新插拔 USB；等待启动完成与 Kiosk 自动拉起（ASR/TTS 预热约 40s）。
2. 运行清理与核验脚本：
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\recover_after_instrumentation.ps1 -Apply
   ```
   （不带 `-Apply` 仅检查设备是否可见/列出计划；当前无设备时返回 `DEVICE_NOT_CONNECTED` 退出码 2。）
3. 脚本会：卸载 `com.f300.aiptt.test`；删除 `/sdcard/Android/data/com.f300.aiptt/files/{tts-probes,benchmark,benchmark-models}`；核对生产包 `versionCode=38/0.4.1` 与安装 APK SHA-256 是否等于 dist kiosk `2fae64a5…`；检查 Kiosk/Activity/进程、审计文件与 config、boot/时钟、visitor `/health`。
4. 手工核验（若脚本部分失败）：
   - `adb shell dumpsys package com.f300.aiptt | grep -E 'versionCode|versionName|lastUpdateTime'`
   - `adb shell 'dumpsys activity activities | grep -E "mResumedActivity|mLockTaskModeState"'`
   - `adb shell "su -c 'ls -l /data/data/com.f300.aiptt/files/kiosk_audit.log /data/data/com.f300.aiptt/files/kiosk_audit.chain; cat /data/data/com.f300.aiptt/files/config.json'"`
   - `adb forward tcp:19102 tcp:18102` + `http://127.0.0.1:19102/health` → ok/v1.2.0；`sh /data/local/tmp/ledbootverify.sh` → 绿色 idle。
5. 预期最终态：0.4.1/38 kiosk `2fae64a5…`、Kiosk LOCKED、审计 43 行/3056B + 189B 链（head `f28c1d7d…`）、config 47B、`/health` ok、LED 绿色待机；测试包与测试 WAV 已清除。若审计/配置被系统重启影响，按备份/证据核对并记录。

## 预防措施

- **禁止在该 DOSMONO T2 设备上运行 app instrumentation**（包括 `am instrument`、androidTest APK），除非接受设备失联并具备物理恢复条件；后续如需 TTS 音频，改用：人工听测、外部设备采集、或仅在可恢复的备用设备/模拟器上运行合成测试。
- 已在 `tools/release/README.md` 与 `README.md` 加入显著警告；`recover_after_instrumentation.ps1` 作为恢复/清理入口。
- 将「instrumentation 后设备失联」纳入设备运维风险；恢复后补做断电/重启恢复演练。

## 当前状态

- **RESOLVED（2026-12-23 10:27）**：用户于 10:20 前物理重启设备，ADB 恢复（serial 2435319090000740，boot_count 223）。已运行修复后的 `recover_after_instrumentation.ps1 -Apply`：卸载 `com.f300.aiptt.test`、删除 `tts-probes/benchmark/benchmark-models`、移除遗留 `otaprobe.apk`；核验 0.4.1/38 kiosk `2fae64a5…`、Kiosk LOCKED、审计 3056B+189B 链（mtime 21:20）、config 原样 47B、`/health` ok/v1.2.0、LED 绿色待机、主界面空草稿。

## 方案 C：ROM 层修复准备（2026-12-23 09:30–10:00）

- 用户选择方案 C（ROM 层修复）。环境核查：项目 `dist\F300-ShengTan-flash-kit`/`F300-ShengTan-kiosk-kit` 含 T2 clean system（`system_clean.img`，SHA-256 `f2a6919a…`）+ Magisk 修补 boot（`8d0e08d2…`）+ fastboot 28.0.2 + Magisk 28.1 APK；研究目录 `..\F300-research` 含镜像/研究记录；设备为 Magisk 28.1 root、SELinux Permissive。
- 根因确认到具体方法：`services.odex` 内嵌 dex（文件偏移 `0x18ac`，7,245,300 B）中 `InstrumentationWatcher$InstrumentationWorkaround.onInstrumentationFinished` 在 `mPackageName` 非空后直接读 `iInfo.targetPackage`，`iInfo==null` 时 NPE（与 Round58 dropbox 一致）。
- 已构建补丁：在 `onInstrumentationFinished`（dex 文件偏移 `0x1389fc`）与 `onInstrumentationStarted`（`0x138ad4`）原位把冗余 `iget-object v0,v3,mPackageName`（`5430d20d`）替换为 `if-eqz v4, +0x5e`（`38045e00`，跳至 `0x0062 return-void`），等长无重定位；重算 DEX 签名/校验和；`dexdump -d` 退出 0 并确认反汇编。产物 `services-patched.dex`（sha `93170241…`）、`services-patched.jar`（3,210,880 B，sha `e9cd5b2e…`）、Magisk 模块 `f300_services_instrumentation_fix`（覆盖 `system/framework/services.jar` + `post-fs-data.sh` 清理旧 dalvik-cache；OAT 记录旧 dex 校验和 `0x28f9f50a`，修补 dex 为 `0x1a24574b`，ART 应判旧 odex 过期；jar 固定时间戳可复现，sha `e9cd5b2e…def442`）。
- 脚本/文档：`tools/release/rom_instrumentation_fix/build_patch.py`（可复现构建，已运行）、`deploy_magisk_module.ps1 -Action Check|Apply|Rollback`（无设备 Check 返回 exit 2 已验证）、`docs/rom-instrumentation-fix-plan.md`（含风险/回退/验证步骤）。**尚未部署/未真机验证**：设备 09:42 仍 `adb devices` 为空、fastboot 无设备；需物理恢复后按文档顺序执行。

## 第 3 轮复核（Round 93，04:54:31）

- `adb devices -l` 为空；`adb shell` 返回 `no devices/emulators found`；USB PnP 仅主机蓝牙/HID；设备仍不可达。
- 同一阻塞条件已持续 R91、R92、R93 三个连续 goal round；goal 按策略标记为 **blocked**（具体条件：DOSMONO T2 物理离线，ADB/USB/fastboot 均不可见，需人工物理断电/重新插拔）。
- 阻塞期间主机侧已完成：事故记录、恢复脚本 `tools/release/recover_after_instrumentation.ps1`、TTS Whisper small.en 复核（`tools/release/whisper_tts_screen.py`）、模型许可复核（`docs/model-license-review-0.4.1.md`）、R95–R99 长稳证据。
- 恢复后第一件事：运行 `tools/release/recover_after_instrumentation.ps1 -Apply`，把最终状态回填本文件并将状态改为 RESOLVED；随后继续设备侧遗留验证。证据 `verification/audit-2026-12-21/round103-device-blocked.json`。

## 恢复与修复验证记录（2026-12-23 10:20–10:27）

- **10:20:06** 用户物理重启后 `adb devices` 可见：`2435319090000740 device product:tl5086_dosmono model:DOSMONO_T2`；`boot_count=223`；app main 1131/asr 1391/tts 1402/frpc 1442；MainActivity t0；Kiosk LOCKED。
- **清理**：`recover_after_instrumentation.ps1 -Apply`（修复 Android 7 无 `sha256sum` 的兼容问题，改用 Magisk busybox）→ 卸载 `com.f300.aiptt.test`、删除 `tts-probes/`、`benchmark/`、`benchmark-models/`、`otaprobe.apk`；安装 APK SHA-256 `2fae64a5…` 与 dist 一致；审计 43 行/3056B + 189B 链 mtime 21:20；config 47B；`/health` ok/v1.2.0（frpc visitor 约 30s 后恢复）；LED pid358 绿色待机。
- **部署修复（方案 C）**：10:22 安装 Magisk 模块 `f300_services_instrumentation_fix`（`system/framework/services.jar` sha `e9cd5b2e…def442`）；`adb reboot` 10:22:48；10:23:47 `boot_completed=1`，`boot_count` 223→224（仅 +1）；overlay 生效：`/system/framework/services.jar` = 修补 jar；只读 `services.odex` 仍 `b1091de9…` 未改；app 自动重启 main 1201/asr 1587/tts 1594/frpc 1646，Kiosk LOCKED。
- **崩溃基线**：`dumpsys dropbox --print system_server_crash` 共 **48** 条；最后一条 `2026-12-23 04:36:27`（725 B）正是 `InstrumentationInfo.targetPackage on a null object reference at InstrumentationWatcher$InstrumentationWorkaround.onInstrumentationFinished(InstrumentationWatcher.java:229)` ← `DispatchHandler.handleMessage(InstrumentationWatcher.java:120)`。
- **验证 1**：安装 release 测试 APK，运行最小 `WavListeningInstrumentedTest -e play 0` → `OK (1 test)`，4.093s；8s 后设备在线、`boot_count=224`、dropbox 崩溃仍 48 条。
- **验证 2**：运行 **当初 04:36:27 崩溃的同一测试 `TtsQualityInstrumentedTest`** → **`OK (1 test)`，57.774s，exit 0**；10s 后设备在线、`boot_count=224` 未变、dropbox 崩溃仍 **48** 条（无新增）；app 正常重启 main 3722/asr 3741/tts 3754/frpc 3783，MainActivity t53，Kiosk LOCKED；logcat 仅正常 `InstrumentationWorkaround: starting, instr not matched ...`，无 FATAL/InstrumentationWatcher 错误。
- **清理**：10:27 再次 `recover_after_instrumentation.ps1 -Apply` 卸载测试包/删 WAV；审计/配置未动；`/health` ok/v1.2.0；模块保留安装。证据 `round105-rom-fix-verified.json`、`round105-*`。
- **结论**：空值补丁对已复现的 `InstrumentationWorkaround` NPE 路径有效；设备未再失联。残留：仅验证两次 instrumentation；其他 ROM 稳定性/其他路径未穷尽；重刷 system 后需重装模块；如异常按 §6 回退。
