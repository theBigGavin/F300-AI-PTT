# 声谈 0.4.0（versionCode 32）发布候选说明

日期：2026-12-21（Asia/Shanghai）
状态：**内部发布候选 / 受控验证包，不是生产就绪（NO-GO）**。生产阻断项见 `verification/audit-2026-12-21/PRODUCTION-READINESS.md` 与 `REMEDIATION-STATUS.md`（审计目录本地保留、被 gitignore）。

## 1. 本版内容

### 修复
- **P0-1 TTS 取消/打断死锁与 token 污染**：`TtsEngineService` 改为每请求状态机；消费端 50 ms 轮询检查取消/失败；worker 异常必投递、取消时有界 join；`synthesisLock` 串行 native OfflineTts；新请求取代旧请求时唤醒旧客户端；`TtsClient` 使用进程级唯一 token；日志不再输出助手回复正文。
- **P0-5 撤销不可达 / A2UI replace 不可恢复**：草稿 Dock 标题行新增 48dp 橙色“撤销”胶囊（`contentDescription="撤销上一步"`），仅撤销栈非空时显示；`MainActivity.onUndo()` 通过 `TeMainScreen.Listener` 可达；A2UI `replace` 整段替换提示“已替换整段草稿（可撤销）”，不自动发送，可从 Dock 撤销恢复文本/光标/选区。
- **frp 凭据残留**：停止/重载/启动失败时删除 `frpc.toml`；无绑定 Agent 时启动即清理旧配置。真机验证：旧 E2E `frpc.toml` 被删除，仅保留 `frpc` 二进制。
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
| `F300-ShengTan-0.4.0-kiosk.apk` | 283.05 MB | `e33ff12f1037728dffca7c3a2c826d22ad2dd4df6bebb98cb46db15dc45d8afb` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-standalone.apk` | 283.05 MB | `c18e94a61dcfb32707ae2b15bd1dfbf2b54eb6ddf44984a4ea7d070db2c0a1de` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-release.apk` | 283.05 MB | `37213b515cabce639ee7a7346135c21f65b4713f11ed00c06e128409147612fc` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-debug.apk` | 426.4 MB | `43e4b0d55973211a6c2b8170e9471373096f5abf84627c0f022657a79a8c953c` | Android Debug / 可调试 |
| `F300-ShengTan-0.4.0-debug-androidTest.apk` | 0.78 MB | `47990246a4a50741a3e78baf87d4375cc38c0a53b58e65b25288adc862c9d546` | Android Debug |

产物位于 `dist/F300-ShengTan-0.4.0/`（被 gitignore，本地分发目录），含 `SHA256SUMS.txt`。旧 `dist/` 0.2.x 包保留仅作历史，不是 0.4.0 交付物。

## 3. 已执行验证

- `gradlew testDebugUnitTest`：28 suites / 113 tests / 0 failures / 0 skipped。
- `gradlew testKioskUnitTest`：28 suites / 113 tests / 0 failures / 0 skipped。
- `gradlew assembleDebug assembleRelease assembleKiosk assembleStandalone assembleDebugAndroidTest`：成功（release 变体 lintVital 通过）。
- 签名：`apksigner verify --print-certs` 确认 `kiosk`/`standalone`/`release` 均由 `CN=F300 ShengTan Release` 签名；`aapt dump badging` 确认三者无 `application-debuggable`；`debug` 仍为 `CN=Android Debug` 且可调试。
- 包内容（ZIP 检查）：`kiosk`/`standalone` 不含 `model-steps-3.onnx`、`vocos-16khz-univ.onnx`、`lexicon-en-us.matcha.txt`、`tts-piper-streaming-a12`、`libpiper_streaming_jni.so`；包含 `model-steps-2-int8.onnx`、`vocos-16khz-univ-int8.onnx`。`debug` 包含基准/候选资产。
- 真机（DOSMONO T2，Android 7.0 / API 24 / ARMv7）：
  - 0.4.0 kiosk 变体（本次为 debug 签名的 0.4.0 构建）安装后 `versionName=0.4.0`、`versionCode=32`、Kiosk `LOCKED`、Device Owner、三进程正常、`frpc.toml` 不存在。
  - `TtsCancellationInstrumentedTest` 在该 0.4.0 kiosk 安装上 **OK (2 tests)**：长回复合成中取消后下一条仍完成；取消后全新客户端不被同号 token 毒化。
  - `TeUiInstrumentedTest` 主流程撤销、A2UI `DraftProposal` 整段替换后撤销恢复：在 0.4.0 debug 构建上通过（2/2；A2UI 撤销最终测试代码单跑也通过）。
  - 设备当前仍安装 **debug 签名**的 0.4.0 kiosk 构建（`lastUpdateTime=2026-12-21 16:18:30` 附近；包内容为 284.71MB 的 16:16 构建）。**release 签名的 283.05MB 生产包尚未安装到真机**：它与设备上 debug 签名包证书不同，`adb install -r` 不能覆盖，只能卸载重装，会丢失应用数据并需要重新 provision Device Owner/Kiosk。该升级/首次部署路径需在下一轮安排测试机窗口验证。

## 4. 仍未解决（不能称生产就绪）

- **安全**：二维码仍携带长期共享 `frpsToken`+`secretKey`（无一次性/nonce/签名/撤销）；frpc 仍仅 `transport.tls.enable=true`、无受信 CA/证书钉扎；`agents.xml`/对话/DSH 会话仍明文；DSH 桥仍无认证/Host/Origin 校验；`config.json` API key 仍位于外部存储；Kiosk 退出无鉴权；生产签名密钥保管仍为本地文件。
- **Agent 链路**：无 Agent 侧 frpc/邀请二维码生成器；主机 frpc 无 DSH stcp proxy；真实摄像头扫码→确认→健康→正式 App 内 A2UI/TTS/重播 E2E 未做；DSH 单轮、丢 systemPrompt、仅 `VoiceReply`；客户端 60s vs 桥 120s 超时错配；A2UI 跨轮 update/delete、ChoicePicker/Button 等仍待修。
- **体验/可靠性**：180s 整请求超时截断长文；filler/pacing 仅纯中文且无开关/无测试；冷启动 37.7s 且预热期徽标 IDLE；触控目标/对比度/TalkBack/大字体/长草稿；发送中无反馈、播报中发送丢新回复语音；生产路径无热保护；能效/全应用长稳/目标 F300 品牌整机验证缺失。
- **工程**：`kiosk`/`standalone`/`release` 尚未在真机做完整回归（本轮只对 debug-signed 0.4.0 kiosk 跑了 TTS 取消测试）；`testDebugUnitTest`/`testKioskUnitTest` 通过不代表 release 变体仪器回归；旧 `MainActivityInstrumentedTest`/`KioskInstrumentedTest` 仍针对旧 UI；CI/干净克隆可复现构建仍缺；第三方许可/README 仍有历史残留待清理。

## 5. 升级/部署注意

- debug 签名设备不能直接覆盖安装 release 签名包；需卸载旧包（会清除 config、agents、conversation、Kiosk 偏好与 Device Owner），重新安装并重新 provision Device Owner/Kiosk。
- 在完成 release 签名包的真机部署、Device Owner/Kiosk 重建、TTS/ASR/Agent/扫码全链路回归之前，`dist/F300-ShengTan-0.4.0/` 仅作为内部候选产物，不应发放给真实用户。
