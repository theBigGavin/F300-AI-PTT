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
- **DSH 内「声谈配对」UI（v1.1.0）**：插件从 Host-only 升级为 Host + Web Client bundle。对话输入区下方新增「声谈配对」入口，点击后在 DSH 应用根覆盖层 `shell.overlay` 显示**居中模态对话框**：实时 QR（qrcode-generator 2.0.4，MIT，vendored）、Agent 名/ID/端口、有效期倒计时、安全指纹、刷新、关闭/完成；支持 Esc/遮罩关闭、Tab 焦点循环、打开时焦点移入、关闭后焦点返回、背景滚动锁定。Host 端在 DSH WebServer 注册同源鉴权路由 `GET /shengtan/pairing/invite`（`auth: required`，沿用 DSH 浏览器会话），Client 不再跨域访问桥端口，无需放宽 CORS/CSP。桥自带 `GET /pairing/invite` 仍供本机工具/测试；新增 `pairingConfigPath` 配置。修复了首版两个 UI 问题：① 弹窗误渲染在 composer dock 内，受宿主 transform/clip 影响跑到右下角且超出窗口；② 「完成」主按钮误用 `--dsw-alias-brand-primary` token 导致白底白字。现主按钮固定品牌橙，实测模态 bounds `[669,342,645,1067]` 居中于 1982×1752 DSH 窗口。
- **扫码预览比例修复**：原 SurfaceView 为约 448×248dp 横向条，竖屏预览被压扁；现改用 4:3 `960×720` 预览 + 居中 `300×400dp` 竖屏 3:4 视口、240dp 方形取景框；快路径单次解码原始亮度面（ZXing 自行处理 90° 旋转），每 3 次尝试做一次 `tryHarder=true + 旋转` 回退，并记录 `F300Scan` 预览尺寸/attempts/hits/ms。真机日志 `preview=960x720 orientation=90`。
- **真实摄像头扫码 + 正式对话已通过**：用户用 F300 对准 DSH 弹窗二维码完成候选→指纹确认→绑定；`agents.xml`/`frpc.toml` mtime 18:17，DSH 新会话 18:17:58、18:18:24。随后在 release-signed 正式 App 中用语音提出两条真实问题（“你好”“你会什么技能”），DSH 返回 39 字/372 字真实回复；原生 A2UI 卡片渲染并自动播放，`Remote TTS reply finished`：短回复 chunks=6（约 10 s）、长回复 chunks=62（约 77 s，全程 18:17:59–18:19:41 约 102 s），TTS 回 IDLE。
- **更新清单签名 + HTTPS（P1-2 安全）**：`UpdateSigning` 内置发布公钥（CN=F300 ShengTan Release，RSA-2048）；更新清单新增必需 `signature`（base64 RSA PKCS#1 v1.5 SHA-256），签名覆盖规范载荷 `f300-update-v1\nversionCode\nversionName\napkUrl\nsha256\nsize\nnotes`；未签名、错误密钥、任何字段篡改均拒绝。清单 URL 与解析后的 APK URL 必须 HTTPS，仅 `127.0.0.1`/`localhost`/`[::1]` 允许 HTTP。新增 `tools/release/sign_update_manifest.py`、README 与用真实发布密钥签名的示例 `deploy/update/update-manifest-0.4.0.example.json`；JVM 用内置生产公钥验证该示例。下载后的 size/sha256/包名/versionCode 校验保留。**未部署真实 HTTPS 更新源，OTA 端到端未测。**
- **TTS 长回复超时策略**：`TtsTimeout.forText` 短回复保持 180 s 下限，按 `90 s + 350 ms/字符` 增长，上限 900 s（2038 字样本为 803 s，替代固定 180 s 截断）；`SpeechPlayer` 与 `TtsClient` 默认使用该策略。真实 372 字长回复约 102 s 完整播放结束。
- **发送中反馈**：确认发送后立即在提示条显示“正在发送给 <Agent/本机测试>，等待回复…”，不再让用户面对最长 60 s 的无反馈等待；发送期间按 B/A 不再静默，而是提示“正在等待上一条回复，请稍候…”/“正在等待回复，暂时不能修改草稿…”。回复到达或失败后提示由正常渲染/错误提示替换。尚无“取消本次发送”按钮。
- **播报中到达新回复不再丢语音**：`MainActivity.speak()` 原先在 `speaking==true` 时直接 return，导致上一条仍在朗读时新回复只显示不朗读。现检测到播报中则递增 `speechTicket` 并 `player.stop()` 取消旧播放，再以新 ticket 播报新回复；旧完成/错误回调因 ticket 不符被忽略。新增 release-signed 真机回归 `SpeechReplacementInstrumentedTest`（先播第一段，2.5 s 时注入第二段，断言 `lastRequestedSpeech` 被替换且新播报自然结束）**OK (1 test)**，89.49 s。
- **可取消的发送 + 超时对齐**：`OpenAiClient` 改用 OkHttp 4.12（`implementation`，APK 增加约 0.4 MB），`cancel()` 通过 `Call.cancel()` 真正中断阻塞中的响应读取并关闭连接（原 `HttpURLConnection.disconnect()` 在阻塞读取时不可靠，已由 JVM 慢响应测试复现）。读超时由 60 s 调整为 **130 s**，略大于 DSH 桥默认 120 s，使桥侧 504/结构化错误能先返回而不是 App 先断线。发送中再按 **B** 取消本次 AI 请求：递增 `requestTicket`、取消 OkHttp call、`sending=false`、提示“已取消发送，草稿已保留；可修改后再按 B 发送。”；草稿不丢。发送中按 A 提示可按 B 取消。JVM 新增 `cancelUnblocksSlowInFlightRequestAndPropagatesFailure`（3 s 延迟响应在 2 s 内取消并抛出失败）与 `defaultReadTimeoutOutlastsBridgeBudget`；release-signed 真机 `OpenAiClientDshInstrumentedTest` 用 OkHttp 经内置 frpc + Bearer 访问真实 DSH，**OK (1 test)**，6.27 s。
- **冷启动 WARM 状态 + ASR 提前可用**：启动预热期间 ASR/TTS 徽标不再是误导性的 `IDLE`，而是 `WARM`；ASR 一就绪（真机约 18.7–19.1 s）即可按住 PTT 录音，不必再等 TTS（约 35 s）。PTT 门控从 `engineReady`（两者都就绪）改为 `asrReady`；TTS 未就绪时回复仍会显示，`speak()` 等待 TTS 服务就绪后播放，TTS 失败只影响播报、不阻塞 ASR。`setIdleStatus`/`stopSpeaking` 统一按 `asrReady/ttsReady/speaking` 渲染 `WARM/IDLE/LISTEN/DECODE/SPEAK`。真机冷启动实测：t=11 s 时 `ASR ● WARM / TTS ● WARM`；t=22.2 s 时 `ASR ● IDLE / TTS ● WARM`，此时注入 F9 得到“录音太短，原草稿已保留…”（证明 PTT 已被接受而非“预热中”拒绝）；约 35 s 后 `ASR ● IDLE / TTS ● IDLE`。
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
| `F300-ShengTan-0.4.0-kiosk.apk` | 283.45 MB | `568b31ae76cc1733944ffc697dad674892d9a3d0c47732b88b8a036d01e0f36f` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-standalone.apk` | 283.45 MB | `67db96932cca20e8adff56b6d3d98c5dd9e12098ab39a26ede58478c32d5d73b` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-release.apk` | 283.45 MB | `b5bba282eba5f8c32df600a70e128940728291d86fae9f63f8471d6f6d2ef1c0` | Release / 不可调试 |
| `F300-ShengTan-0.4.0-debug.apk` | 427.9 MB | `28f8644b339b3f1a1ede00b0d804ee408fb5b5a659d86549f5bb6f78ad09cea3` | Android Debug / 可调试 |
| `F300-ShengTan-0.4.0-debug-androidTest.apk` | 0.97 MB | `cc06271c8946f4c00dc4ea01ab616afbc52234102937a6d4d2913820f5c1ca29` | Android Debug |
| `F300-ShengTan-0.4.0-release-androidTest.apk` | 1.0 MB | `fcee44f735519871008f69c11548ee32a6662837e38ffb4888e6759608d5592c` | Release（用于 release 目标 instrumentation） |

产物位于 `dist/F300-ShengTan-0.4.0/`（被 gitignore，本地分发目录），含 `SHA256SUMS.txt`。旧 `dist/` 0.2.x 包保留仅作历史，不是 0.4.0 交付物。

## 3. 已执行验证

- `gradlew testDebugUnitTest` / `testKioskUnitTest`：**30 suites / 122 tests / 0 failures / 0 skipped**（新增更新清单验签/篡改/HTTPS/生产公钥示例、TTS 超时策略、ZXing 旋转快路径、邀请生成器兼容、密集 QR、AI 取消与 130 s 读超时用例）。
- `tools/dsh-a2ui-bridge/scripts/bridge-unit.mjs`：**12/12 passed**（Host/Origin/Bearer/弱 token/非回环配置 + 配对邀请端点允许/拒绝 Origin、Host、QR SVG、字段、未配置 503；证据 `test-evidence/bridge-unit-results.json`）。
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
  - Round 6–8 更新（updater 验签 / TTS 超时 / DSH 配对 UI / 扫码比例 / 真实扫码对话）：同一 release 密钥 `adb install -r` 升级至 `lastUpdateTime=2026-12-21 18:15:52`；设备 base.apk 拉回 SHA-256 `e354a8a9…4cf1efc` 与当前 dist kiosk 一致；Kiosk `LOCKED`、Device Owner、DSH-LOCAL 绑定（`agents.xml` 仍仅 `state_enc`）、三进程与 frpc visitor 保留。DSH 侧 `dsh-shengtan-a2ui-bridge` v1.1.0：bridge **12/12**、JVM **30/120**；DSH 模态实测居中、QR 图片加载成功、指纹 `3A19 AB44 D987 3BFD`、有效期约 6 天 23 小时。真实用户测试见上文本版内容；证据 `round8-main-dsh-reply.{xml,png}`、`.cache/conversation-r8.xml`（本地）。
  - Round 9 更新（发送反馈 / 播报中替换）：同一 release 密钥 `adb install -r` 升级至 `lastUpdateTime=2026-12-21 18:31:38`；设备 base.apk 拉回 SHA-256 `41f877d5…a39190e` 与当前 dist kiosk 一致；Kiosk `LOCKED`、Device Owner、DSH-LOCAL 绑定、三进程与 frpc 恢复。`SpeechReplacementInstrumentedTest` 在 release-signed 目标 **OK (1 test)**，89.49 s；测试后恢复 `kiosk_enabled=true` 并确认 Kiosk LOCKED。发送中提示条逻辑随该构建上线；未单独做长延迟仪器断言（真实 DSH 回复期间会显示“正在发送给 DSH 桌面 Agent，等待回复…”）。
  - Round 10 更新（可取消发送 / OkHttp / 130 s 超时）：同一 release 密钥 `adb install -r` 升级至 `lastUpdateTime=2026-12-21 18:43:36`；设备 base.apk 拉回 SHA-256 `f64aa51e…5ed43`（297,219,104 B）与当前 dist kiosk 一致；Kiosk `LOCKED`、Device Owner、DSH-LOCAL 绑定、三进程与 frpc 保留。`OpenAiClientDshInstrumentedTest` 在 release-signed 目标 **OK (1 test)**，6.27 s：OkHttp 经设备内置 frpc visitor → 公网 frps → Agent 侧 frpc → DSH 桥 Bearer → 真实模型 `a2ui/1` 回复，未改动会话记录。发送中按 B 取消及提示条属正式 `MainActivity` 路径，本轮未单独做延迟请求的仪器断言（取消能力由 `OpenAiClientTest` JVM 用例与 OkHttp 实测覆盖）。
  - Round 11 更新（冷启动 WARM / ASR 提前可用）：同一 release 密钥 `adb install -r` 升级至 `lastUpdateTime=2026-12-21 18:50:04`；设备 base.apk 拉回 SHA-256 `568b31ae…e0f36f`（297,219,104 B）与当前 dist kiosk 一致；Kiosk `LOCKED`、Device Owner、DSH-LOCAL 绑定、三进程与 frpc 保留；对话保留。冷启动实测日志：ASR ready 19,050 ms、TTS ready 35,036 ms；`round11-ptt-during-tts-warm.xml` 捕获 `ASR ● IDLE / TTS ● WARM` 下按 F9 被接受（“录音太短…”）。本轮未改 JVM/仪器测试代码，JVM 仍 30/122；未用真实语音验证 TTS 预热窗口内的完整识别→发送→播报（仅验证 PTT 门控被接受与 WARM 徽标）。

## 4. 仍未解决（不能称生产就绪）

- **安全**：二维码仍携带长期共享 `frpsToken`+`secretKey` 与 `apiToken`（短 TTL 仅限制二维码，扫码后长期有效；无一次性兑换/nonce/签名/撤销）；frpc 仍仅 `transport.tls.enable=true`、无受信 CA/证书钉扎（实测公网 frps 使用自签且无 SAN 的随机证书，无法直接通过标准校验，需要 frps 侧换稳定证书/私有 CA）；`agents.xml` 已由 Keystore AES-GCM 加密，但运行中的 `no_backup/frp/frpc.toml` 仍为明文（0600，停止/重载时删除）、`conversation.xml` 与 DSH 会话日志仍明文；DSH 桥已支持可选 Bearer + Host/Origin 防护，但桥本身仍无 TLS；DSH 配对 UI 的 `pairingConfigPath` 仍需运维在 profile 中配置，尚无 DSH 内置的凭据输入/轮换向导；`config.json` 首次外部导入窗口仍在（导入后私有化）；Kiosk 退出无鉴权；生产签名密钥保管仍为本地文件；更新清单签名/HTTPS 已实现但无真实 HTTPS 更新源/OTA 端到端验证，旧版 App 不验签。
- **Agent 链路**：真实摄像头扫码→确认→正式 App 对话→A2UI→自动 TTS 已通过（用户用 DSH 弹窗二维码实测；`chunks=62` 长回复完整播完）；staged 邀请→frpc→DSH→TTS→重播 E2E 仍保留为自动化回归。DSH 单轮、丢 systemPrompt、仅 `VoiceReply`；客户端 60s vs 桥 120s 超时错配仍存（本轮只把 TTS 自身超时改为按长度扩展）；A2UI 跨轮 update/delete、ChoicePicker/Button、`playing/duration` 写回仍待修；`apiToken` 当前是静态长期 token（需一次性/可撤销/轮换）。
- **体验/可靠性**：TTS 180 s 截断已改为长度自适应（上限 900 s；真实 372 字 102 s 完成），但 >900 s 超长文本/卡死仍会超时；filler/pacing 仅纯中文且无开关/无测试；冷启动满血仍约 35–38 s（本轮已让预热徽标显示 WARM，并在 ASR 就绪约 19 s 后即可 PTT，TTS 约 35 s 就绪；TTS 预热窗口内完整语音链路未实测）；触控目标/对比度/TalkBack/大字体/长草稿；发送中已有提示条并可按 B 取消（OkHttp call 真正中断；草稿保留），但**无进度/预计等待/已等待秒数**；播报中到达新回复已改为替换旧播报（仍无独立中断新回复播报的物理键，仅重播/操作会停止）；生产路径无热保护；能效/全应用长稳/目标 F300 品牌整机验证缺失；长回复（372 字）TTS 全程约 102 s，实时感仍需评估。
- **工程**：release-signed kiosk 已通过 TTS 取消回归 2/2、AgentVault 1/1、Agent E2E 1/1 与真实扫码对话；`standalone`/`release` 尚未单独真机回归；ASR/实体麦克风、重启/长稳、Kiosk 退出/设置全路径未完整验收；旧 `MainActivityInstrumentedTest`/`KioskInstrumentedTest` 仍针对旧 UI；CI/干净克隆可复现构建仍缺；第三方许可/README 仍有历史残留待清理（qrcode-generator MIT 已 vendored 到插件并保留版权头）。

## 5. 升级/部署注意

- debug 签名设备不能直接覆盖安装 release 签名包；需卸载旧包（会清除 config、agents、conversation、Kiosk 偏好与 Device Owner），重新安装并重新 provision Device Owner/Kiosk。本次迁移已按此路径在测试机完成，应用数据/DO XML 备份位于本地 `.cache/device-backup-0.4.0-debug/`。
- 设备当前已是 **release 签名 kiosk 0.4.0**（`lastUpdateTime=2026-12-21 18:15:52`，kiosk SHA-256 `e354a8a9…4cf1efc`），并已绑定 `DSH-LOCAL`；若要对 release 目标做仪器测试，用 release 密钥重签 `app-debug-androidTest.apk` 后安装（本次已用 `.cache/app-release-androidTest.apk` 验证）。若要回到 debug 包，需卸载重装并重建 Device Owner。真实扫码对话已验收；ASR/实体麦克风/重启/长稳等仍待后续轮次验收；`dist/F300-ShengTan-0.4.0/` 目前仍是内部候选产物，不应发放给真实用户。
