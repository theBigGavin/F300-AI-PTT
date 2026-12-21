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
- **DSH 桥安全加固**：`tools/dsh-a2ui-bridge` 新增可选每设备 `authToken`（>=24 字符，Bearer 校验 `POST /v1/chat/completions`；`/health` 保持开放用于探测）、Host 白名单（默认只接受 `127.0.0.1`/`localhost`/`[::1]`，允许任意端口以适配 visitor；非回环绑定必须显式 `allowedHosts`）与 Origin 防护（默认拒绝任何浏览器 `Origin`）。本机 `desktop` profile 已配置 `authToken`（仅存于用户 profile 与本地忽略文件，不入库）；桥单测 10/10 通过。
- **Agent 邀请与 Bearer 贯通**：`f300://pair?...` 新增必填 `apiToken`（>=24 字符）；`AgentRegistry` 持久化并传给 `OpenAiClient` 作为 `Authorization: Bearer`。新增 `tools/agent-pairing/issue_invite.py`（从私有 JSON 读取密钥；生成邀请 URI、QR PNG/SVG、Agent 侧 frpc stcp proxy 配置与无密钥摘要）和 `deploy/frp/agent-invite.example.json`。本机已生成 DSH 邀请并启动 Agent 侧 frpc proxy `f300-dsh-local`；已通过公网 frps 的 stcp visitor 验证：无 token/错 token 401、有效 token 200（真实模型 `VoiceReply`，2.19 s）、伪造 Host 403、浏览器 Origin 403。
- **Agent 配置 Keystore 加密**：新增 `AgentVault`（AndroidKeyStore AES-256-GCM，随机 IV）；`TeAgentRuntime` 的 `agents.xml` 改为只写 `state_enc` 密文，不再写 `state_json` 明文。首次加载旧版 `state_json` 自动迁移为密文并删除明文；解密失败（如跨设备恢复备份）安全回退为空 registry，需重新配对。真机验证：旧 867 B `state_json` 迁移为 809 B `state_enc`，`agents.xml` 不含 frpsToken/secretKey/apiToken/bridge token 明文，绑定与隧道继续正常；`AgentVaultInstrumentedTest` 在 release 目标 OK。
- **密集 QR 解码验证**：当前 438 字符邀请为 QR v16（81 模块）；JVM 测试在 640×480 NV21 帧中仅放 300px QR、旋转 90°/270°、生产参数 `tryHarder=false` 下仍可解码（合成清晰图；真实摄像头对焦/反光/距离仍需真机实测）。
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
| `F300-ShengTan-0.4.0-kiosk.apk` | 283.05 MB | `16fca7e512c73cf05dd269c6dfdac1420b47c657d814a43aec969a593e46a1f2` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-standalone.apk` | 283.05 MB | `3cb9765ce581116f650168599459f897018e59abb523d0a2c58abb7696bd5598` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-release.apk` | 283.05 MB | `5e3ce1e131741ec79f3a70fb21d3425421990cc917d43b0a19f57992b730dc48` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-debug.apk` | 426.72 MB | `32ebd68e7373e30fda50271aed1fa24b7a65f904ecc962ff8584ab596e4523e5` | Android Debug / 可调试 |
| `F300-ShengTan-0.4.0-debug-androidTest.apk` | 0.97 MB | `40c18666eb7638256895e88e8b73782ffb50fa70692e0975f7f5625e08fdd748` | Android Debug |
| `F300-ShengTan-0.4.0-release-androidTest.apk` | 0.98 MB | `1abd9ecaeefe0e5b9f54456b2619a6a25aa811febaf6352ea27c56cfde5941dc` | Release（用于 release 目标 instrumentation） |

产物位于 `dist/F300-ShengTan-0.4.0/`（被 gitignore，本地分发目录），含 `SHA256SUMS.txt`。旧 `dist/` 0.2.x 包保留仅作历史，不是 0.4.0 交付物。

## 3. 已执行验证

- `gradlew testDebugUnitTest` / `testKioskUnitTest`：**29 suites / 115 tests / 0 failures / 0 skipped**（新增 Python 邀请生成器兼容性与密集 QR v16 解码测试）。
- `tools/dsh-a2ui-bridge/scripts/bridge-unit.mjs`：**10/10 passed**（新增 Host/Origin/Bearer/弱 token/非回环配置测试；证据 `test-evidence/bridge-unit-results.json`）。
- `gradlew assembleDebug assembleRelease assembleKiosk assembleStandalone assembleDebugAndroidTest`：成功（release 变体 lintVital 通过）。
- 签名：`apksigner verify --print-certs` 确认 `kiosk`/`standalone`/`release` 均由 `CN=F300 ShengTan Release` 签名；`aapt dump badging` 确认三者无 `application-debuggable`；`debug` 仍为 `CN=Android Debug` 且可调试。
- 包内容（ZIP 检查）：`kiosk`/`standalone` 不含 `model-steps-3.onnx`、`vocos-16khz-univ.onnx`、`lexicon-en-us.matcha.txt`、`tts-piper-streaming-a12`、`libpiper_streaming_jni.so`；包含 `model-steps-2-int8.onnx`、`vocos-16khz-univ-int8.onnx`。`debug` 包含基准/候选资产。
- 真机（DOSMONO T2，Android 7.0 / API 24 / ARMv7）：
  - 0.4.0 debug-signed kiosk 安装（284.71 MiB，16:18:30）上：`versionName=0.4.0`、`versionCode=32`、Kiosk `LOCKED`、Device Owner、三进程正常、`frpc.toml` 不存在；`TtsCancellationInstrumentedTest` **OK (2 tests)**。
  - `TeUiInstrumentedTest` 主流程撤销、A2UI `DraftProposal` 整段替换后撤销恢复：在 0.4.0 debug 构建上通过（2/2；A2UI 撤销最终测试代码单跑也通过）。
  - **release 签名 kiosk 已实际部署到真机**：先备份应用数据/Device Owner XML（`.cache/device-backup-0.4.0-debug/`），卸载 debug 签名包，安装 `app-kiosk.apk`（296,800,409 B），恢复 Device Owner 策略并重启。首次 release 部署（16:46:50）的 APK SHA-256 为 `2f21f47b…a1e4ebb`，与当时 host kiosk 一致。随后加入桥 Bearer/Host 加固与 `apiToken` 后，用同一 release 密钥 `adb install -r` 原地升级（`lastUpdateTime=2026-12-21 17:17:08`）；从 `/data/app/com.f300.aiptt-2/base.apk` 拉回的 SHA-256 为 `aec92d6d…b1c2c1fa`，与当前 `dist/F300-ShengTan-0.4.0/F300-ShengTan-0.4.0-kiosk.apk` 完全一致；升级后 Device Owner/Kiosk/应用数据保留。
  - 重启后自动进入 `MainActivity`，Kiosk `LOCKED`、Device Owner 为 `com.f300.aiptt/.KioskDeviceAdminReceiver`、三进程正常；首次启动展示按键说明页（新装 onboarding），返回后主界面显示 `● 本机测试 LOCAL-01`、电量 98%。启动日志：ASR ready 22,649 ms、TTS ready 39,742 ms。
  - release-signed kiosk 上打开设置页，点击“试听中英混读”：日志 `WORKER start ... chars=8/38`、`Remote TTS reply finished, chunks=6`，确认远程 TTS 在 release 构建可用且日志不再含回复正文。
  - 配置迁移真机验证：`/data/data/com.f300.aiptt/files/config.json` 存在（`-rw-------`，`{"testMode":true}`），外部 `/sdcard/Android/data/com.f300.aiptt/files/config.json` 已删除；`no_backup/frp` 不存在（新装无残留）。
  - **release-signed 仪器测试已跑通**：把 `app-debug-androidTest.apk` 用项目 release 密钥重新签名后安装为 `com.f300.aiptt.test`，即可对 release-signed 目标做 instrumentation（内部测试钩子已改为公开 JVM 名称以跨 debug/release 编译解析）。
    - `TtsCancellationInstrumentedTest`：在 **release-signed kiosk** 上 **OK (2 tests)**，Time 50.93 s。
    - `TeAgentE2EInstrumentedTest#releaseBuildBindsDshInviteAndRendersVoiceReplyThroughProductionTunnel`：在 **release-signed kiosk** 上 **OK (1 test)**，Time 92.41 s。流程：staged `f300://pair` 邀请 → `TeAgentRuntime.bindQr`（含 apiToken）→ 内置 frpc visitor `RUNNING` → `127.0.0.1:18102/health` 200 → 正式 `MainActivity` 接受确认草稿 → F11 发送 → 公网 frps/stcp → Agent 侧 frpc `f300-dsh-local` → DSH 桥 Bearer 校验 → 真实模型回复 → `TeA2uiRenderer` 渲染 `声谈 · DSH` / `DSH · tokvault/DeepSeek-V4.1-Flash-1214` → 自动 TTS `Remote TTS reply finished, chunks=5` → 真实点击底部“重播”再次进入播报并取消。
    - E2E 后设备保留绑定 `DSH-LOCAL`、恢复 `kiosk_enabled=true`、Kiosk `LOCKED`、Device Owner 保留；主界面当前显示用户消息、A2UI `VoiceReply` 卡（“F300真机Agent链路测试通过。”）、`● DSH 桌面 Agent DSH-LOCAL ▾`；内置 frpc 进程 `no_backup/frp/frpc` 运行，`127.0.0.1:18102` 在设备上 LISTEN；临时外部 `e2e-invite.txt` 已删除。截图：`verification/audit-2026-12-21/round4-main-dsh.png`。
  - 注意：release 构建不可 `run-as`；以上 release 验证通过 release-signed instrumentation、UI 自动化、logcat、root 文件检查与 APK 哈希完成。Round 4 结束时设备安装的 release kiosk 哈希已核对为 `aec92d6d…b1c2c1fa`，与当时 dist kiosk 一致；Round 5 升级后的哈希见下条。
  - Round 5 更新（Keystore vault）：同一 release 密钥 `adb install -r` 原地升级（`lastUpdateTime=2026-12-21 17:31:34`），base.apk 拉回 SHA-256 `16fca7e5…e46a1f2` 与当前 dist kiosk 一致；Kiosk `LOCKED`、Device Owner、DSH-LOCAL 绑定、frpc visitor、三进程均保留；主界面仍显示真实 A2UI 回复卡。`agents.xml` 从 867 B `state_json` 迁移为 809 B `state_enc`，raw 文件中 frpsToken/secretKey/apiToken/bridge token 明文均为 `False`。`AgentVaultInstrumentedTest` 在 release-signed 目标 **OK (1 test)**，4.22 s（测试使用独立 `agents_vault_test` prefs 与测试别名，不触碰真实绑定；AES-GCM 往返、迁移、密文不含明文、密文 >80 字符均通过）。升级后 `TtsCancellationInstrumentedTest` / `TeAgentE2EInstrumentedTest` 未重复运行（改动仅在 Agent 持久化层；绑定恢复、frpc 连接、UI 卡与隧道运行已实测）。

## 4. 仍未解决（不能称生产就绪）

- **安全**：二维码仍携带长期共享 `frpsToken`+`secretKey` 与 `apiToken`（短 TTL 仅限制扫码，扫码后长期有效；无一次性兑换/nonce/签名/撤销）；frpc 仍仅 `transport.tls.enable=true`、无受信 CA/证书钉扎（实测公网 frps 使用自签且无 SAN 的随机证书，无法直接通过标准校验，需要 frps 侧换稳定证书/私有 CA）；`agents.xml` 已由 Keystore AES-GCM 加密，但运行中的 `no_backup/frp/frpc.toml` 仍为明文（0600，停止/重载时删除）、`conversation.xml` 与 DSH 会话日志仍明文；DSH 桥已支持可选 Bearer + Host/Origin 防护，但桥本身仍无 TLS；`config.json` 首次外部导入窗口仍在（导入后私有化）；Kiosk 退出无鉴权；生产签名密钥保管仍为本地文件。
- **Agent 链路**：Agent 侧邀请生成器与 frpc proxy 配置已提供，公网 stcp→DSH→A2UI→TTS→重播已在 release 构建通过（但邀请通过 staged 文件绑定，**真实摄像头扫码→确认仍未验证**；已补合成 VGA 帧下 v16 密集 QR 解码测试）；DSH 单轮、丢 systemPrompt、仅 `VoiceReply`；客户端 60s vs 桥 120s 超时错配；A2UI 跨轮 update/delete、ChoicePicker/Button 等仍待修；`apiToken` 当前是静态长期 token（需一次性/可撤销）。
- **体验/可靠性**：180s 整请求超时截断长文；filler/pacing 仅纯中文且无开关/无测试；冷启动 37.7s 且预热期徽标 IDLE；触控目标/对比度/TalkBack/大字体/长草稿；发送中无反馈、播报中发送丢新回复语音；生产路径无热保护；能效/全应用长稳/目标 F300 品牌整机验证缺失。
- **工程**：release-signed kiosk 已通过 TTS 取消回归 2/2 与 Agent E2E 1/1，但 `standalone`/`release` 尚未单独真机回归；ASR/麦克风/扫码/重启/长稳未在 release 构建完整验收；旧 `MainActivityInstrumentedTest`/`KioskInstrumentedTest` 仍针对旧 UI；CI/干净克隆可复现构建仍缺；第三方许可/README 仍有历史残留待清理。

## 5. 升级/部署注意

- debug 签名设备不能直接覆盖安装 release 签名包；需卸载旧包（会清除 config、agents、conversation、Kiosk 偏好与 Device Owner），重新安装并重新 provision Device Owner/Kiosk。本次迁移已按此路径在测试机完成，应用数据/DO XML 备份位于本地 `.cache/device-backup-0.4.0-debug/`。
- 设备当前已是 **release 签名 kiosk 0.4.0**，并已绑定 `DSH-LOCAL`；若要对 release 目标做仪器测试，用 release 密钥重签 `app-debug-androidTest.apk` 后安装（本次已用 `.cache/app-release-androidTest.apk` 验证）。若要回到 debug 包，需卸载重装并重建 Device Owner。发布签名包上的 ASR/麦克风/扫码仍待后续轮次验收；`dist/F300-ShengTan-0.4.0/` 目前仍是内部候选产物，不应发放给真实用户。
