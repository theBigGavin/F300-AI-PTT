# 声谈 0.4.0（versionCode 32）发布候选说明

日期：2026-12-21（Asia/Shanghai）
状态：**内部发布候选 / 受控验证包，不是生产就绪（NO-GO）**。生产阻断项见 `verification/audit-2026-12-21/PRODUCTION-READINESS.md` 与 `REMEDIATION-STATUS.md`（审计目录本地保留、被 gitignore）。

## 1. 本版内容

### 修复
- **P0-1 TTS 取消/打断死锁与 token 污染**：`TtsEngineService` 改为每请求状态机；消费端 50 ms 轮询检查取消/失败；worker 异常必投递、取消时有界 join；`synthesisLock` 串行 native OfflineTts；新请求取代旧请求时唤醒旧客户端；`TtsClient` 使用进程级唯一 token；日志不再输出助手回复正文。
- **P0-5 撤销不可达 / A2UI replace 不可恢复**：草稿 Dock 标题行新增 48dp 橙色“撤销”胶囊（`contentDescription="撤销上一步"`），仅撤销栈非空时显示；`MainActivity.onUndo()` 通过 `TeMainScreen.Listener` 可达；A2UI `replace` 整段替换提示“已替换整段草稿（可撤销）”，不自动发送，可从 Dock 撤销恢复文本/光标/选区。
- **frp 凭据残留**：停止/重载/启动失败时删除 `frpc.toml`；无绑定 Agent 时启动即清理旧配置。真机验证：旧 E2E `frpc.toml` 被删除，仅保留 `frpc` 二进制。
- **配置文件私有化**：`AppConfig` 首次加载时把旧外部 `config.json` 导入 `files/config.json`（0600），并删除外部副本；之后私有配置为唯一权威，外部残留会被清除。真机验证：安装后外部 `config.json` 已消失，私有配置存在且为 `-rw-------`、内容 `{"testMode":true}`。
- **限制明文 HTTP**：新增 `network_security_config.xml`；仅 `127.0.0.1`/`localhost` 回环允许 cleartext（本机 frp visitor → Agent API），远程模型接口与更新地址必须 HTTPS；`usesCleartextTraffic=false`。
- **历史集成入库**：TE 原生 UI、A2UI 渲染器、Camera1+ZXing、内嵌 ARMv7 frpc、DSH a2ui/1 Host 桥、Piper streaming 候选（默认 OFF）及证据已提交到 `origin/main`。

### 构建/发布
- 版本 `0.4.0 / 32`，与旧 `0.3.20 / 31` 区分。
- `debug`：debug 签名、可调试；含 Piper split-decoder 候选模型/JNI、FP32 基准模型、候选词典与 `TePreviewActivity`，仅用于真机调试/仪器测试。
- `release` / `kiosk` / `standalone`：**release 签名（项目证书 `CN=F300 ShengTan Release`，SHA-256 `238906f6273af1e90763fdc1e87a3be6811b5289d4e6c08b1f8b136319c252ed`）、不可调试**；不包含候选模型/JNI、FP32 基准模型、`lexicon-en-us.matcha.txt`、`TePreviewActivity`。
- 生产变体通过 `BuildConfig.PIPER_STREAMING_CANDIDATE=false` 拒绝候选/基准 Binder 入口与测试注入；`kiosk`/`standalone`/`release` 均为 `initWith release`。
- APK 瘦身：`kiosk`/`standalone` 从 494.92 MiB 降到约 283 MiB（约 −42.5%）；`debug` 从 522.72 MiB 降到约 426 MiB。移出生产包的主要资产：FP32 `model-steps-3.onnx`（72.21 MiB）、FP32 `vocos-16khz-univ.onnx`（51.39 MiB）、候选 encoder/decoder（16.08 MiB）+ JNI（0.48 MiB）、`lexicon-en-us.matcha.txt`（5.97 MiB）；另删除了零引用 `model-steps-3-int8.onnx`（68.52 MiB）。
- `lintVital` 仅禁用 `ExpiredTargetSdkVersion`：本机为专用侧载 Android 7 设备，`targetSdk 28` 是有意选择；其余 lintVital 保持启用。
- 新增 `keystore.properties` / `.keystore/f300-release.jks` 作为项目 release 签名材料，均被 `.gitignore` 忽略，不进入仓库。**该密钥为本地生成；量产前应转入离线密钥管理/备份。**

## 2. 产物与校验

| 产物 | 大小 | SHA-256 | 签名/调试 |
|---|---:|---|---|
| `F300-ShengTan-0.4.0-kiosk.apk` | 283.05 MB | `2f21f47be027d67704952f5b796940473bcdf02cd1f07cbb094f83a7801e4ebb` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-standalone.apk` | 283.05 MB | `f7ce0cfafac58151b270500ff2dd5cfaa2c4ec587477bdc0a98d27f4c3a1bbdc` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-release.apk` | 283.05 MB | `35896a46aed02202286100a37dca280d3a5bf1e30b71b6ece9214cdc865449f2` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-debug.apk` | 426.72 MB | `ff4e0b06ccd52ff2f58b31c910b45a8c6dd59a8d82d1081c5f9fc5a38f8efded` | Android Debug / 可调试 |
| `F300-ShengTan-0.4.0-debug-androidTest.apk` | 0.78 MB | `47990246a4a50741a3e78baf87d4375cc38c0a53b58e65b25288adc862c9d546` | Android Debug |

产物位于 `dist/F300-ShengTan-0.4.0/`（被 gitignore，本地分发目录），含 `SHA256SUMS.txt`。旧 `dist/` 0.2.x 包保留仅作历史，不是 0.4.0 交付物。

## 3. 已执行验证

- `gradlew testDebugUnitTest`：28 suites / 113 tests / 0 failures / 0 skipped。
- `gradlew testKioskUnitTest`：28 suites / 113 tests / 0 failures / 0 skipped。
- `gradlew assembleDebug assembleRelease assembleKiosk assembleStandalone assembleDebugAndroidTest`：成功（release 变体 lintVital 通过）。
- 签名：`apksigner verify --print-certs` 确认 `kiosk`/`standalone`/`release` 均由 `CN=F300 ShengTan Release` 签名；`aapt dump badging` 确认三者无 `application-debuggable`；`debug` 仍为 `CN=Android Debug` 且可调试。
- 包内容（ZIP 检查）：`kiosk`/`standalone` 不含 `model-steps-3.onnx`、`vocos-16khz-univ.onnx`、`lexicon-en-us.matcha.txt`、`tts-piper-streaming-a12`、`libpiper_streaming_jni.so`；包含 `model-steps-2-int8.onnx`、`vocos-16khz-univ-int8.onnx`。`debug` 包含基准/候选资产。
- 真机（DOSMONO T2，Android 7.0 / API 24 / ARMv7）：
  - 0.4.0 debug-signed kiosk 安装（284.71 MiB，16:18:30）上：`versionName=0.4.0`、`versionCode=32`、Kiosk `LOCKED`、Device Owner、三进程正常、`frpc.toml` 不存在；`TtsCancellationInstrumentedTest` **OK (2 tests)**。
  - `TeUiInstrumentedTest` 主流程撤销、A2UI `DraftProposal` 整段替换后撤销恢复：在 0.4.0 debug 构建上通过（2/2；A2UI 撤销最终测试代码单跑也通过）。
  - **release 签名 kiosk 已实际部署到真机**：先备份应用数据/Device Owner XML（`.cache/device-backup-0.4.0-debug/`），卸载 debug 签名包，安装 `app-kiosk.apk`（296,800,409 B），恢复 Device Owner 策略并重启。设备 `lastUpdateTime=2026-12-21 16:46:50`，`/data/app/com.f300.aiptt-1/base.apk` 拉回后的 SHA-256 为 `2f21f47b…a1e4ebb`，与 host release-signed kiosk 完全一致。
  - 重启后自动进入 `MainActivity`，Kiosk `LOCKED`、Device Owner 为 `com.f300.aiptt/.KioskDeviceAdminReceiver`、三进程正常；首次启动展示按键说明页（新装 onboarding），返回后主界面显示 `● 本机测试 LOCAL-01`、电量 98%。启动日志：ASR ready 22,649 ms、TTS ready 39,742 ms。
  - release-signed kiosk 上打开设置页，点击“试听中英混读”：日志 `WORKER start ... chars=8/38`、`Remote TTS reply finished, chunks=6`，确认远程 TTS 在 release 构建可用且日志不再含回复正文。
  - 配置迁移真机验证：`/data/data/com.f300.aiptt/files/config.json` 存在（`-rw-------`，`{"testMode":true}`），外部 `/sdcard/Android/data/com.f300.aiptt/files/config.json` 已删除；`no_backup/frp` 不存在（新装无残留）。
  - 注意：release 构建不可 `run-as`、不能与 debug 签名 androidTest APK 直接 instrumentation；以上 release 验证通过 UI 自动化、logcat、root 文件检查与 APK 哈希完成。TTS 取消回归 2/2 是在 debug-signed 0.4.0 kiosk 上跑的（代码相同；release 构建的 TTS 默认路径另经试听验证）。

## 4. 仍未解决（不能称生产就绪）

- **安全**：二维码仍携带长期共享 `frpsToken`+`secretKey`（无一次性/nonce/签名/撤销）；frpc 仍仅 `transport.tls.enable=true`、无受信 CA/证书钉扎（实测公网 frps 使用自签且无 SAN 的随机证书，无法直接通过标准校验，需要 frps 侧换稳定证书/私有 CA）；`agents.xml`/对话/DSH 会话仍明文；DSH 桥仍无认证/Host/Origin 校验；`config.json` 首次外部导入窗口仍在（导入后私有化）；Kiosk 退出无鉴权；生产签名密钥保管仍为本地文件。
- **Agent 链路**：无 Agent 侧 frpc/邀请二维码生成器；主机 frpc 无 DSH stcp proxy；真实摄像头扫码→确认→健康→正式 App 内 A2UI/TTS/重播 E2E 未做；DSH 单轮、丢 systemPrompt、仅 `VoiceReply`；客户端 60s vs 桥 120s 超时错配；A2UI 跨轮 update/delete、ChoicePicker/Button 等仍待修。
- **体验/可靠性**：180s 整请求超时截断长文；filler/pacing 仅纯中文且无开关/无测试；冷启动 37.7s 且预热期徽标 IDLE；触控目标/对比度/TalkBack/大字体/长草稿；发送中无反馈、播报中发送丢新回复语音；生产路径无热保护；能效/全应用长稳/目标 F300 品牌整机验证缺失。
- **工程**：`kiosk`/`standalone`/`release` 尚未在真机做完整回归（本轮只对 debug-signed 0.4.0 kiosk 跑了 TTS 取消测试）；`testDebugUnitTest`/`testKioskUnitTest` 通过不代表 release 变体仪器回归；旧 `MainActivityInstrumentedTest`/`KioskInstrumentedTest` 仍针对旧 UI；CI/干净克隆可复现构建仍缺；第三方许可/README 仍有历史残留待清理。

## 5. 升级/部署注意

- debug 签名设备不能直接覆盖安装 release 签名包；需卸载旧包（会清除 config、agents、conversation、Kiosk 偏好与 Device Owner），重新安装并重新 provision Device Owner/Kiosk。本次迁移已按此路径在测试机完成，应用数据/DO XML 备份位于本地 `.cache/device-backup-0.4.0-debug/`。
- 设备当前已是 **release 签名 kiosk 0.4.0**；若要回到 debug 包跑仪器测试，需再次卸载重装并重建 Device Owner。发布签名包上的完整 ASR/麦克风/扫码/Agent 链路仍待后续轮次验收；`dist/F300-ShengTan-0.4.0/` 目前仍是内部候选产物，不应发放给真实用户。
