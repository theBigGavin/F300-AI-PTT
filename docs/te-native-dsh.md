# 声谈 TE 原生界面、离线扫码与 DSH a2ui/1 桥接

2026-12-18 的集成说明。协议仍为 OpenAI Chat Completions 外观、`a2ui/1` 回复包络；语音识别与播报始终在 F300 本机离线完成。

## 正式启动链

- `MainActivity` 是唯一 Launcher，直接构建 `TeMainScreen`（PUTTY 暖灰 / GRAPHITE 石墨两套 `TePalette`，默认 PUTTY）。旧 `VoiceUi` 与 `SettingsActivity` 仅作为历史回归夹具保留，不再由正式入口或 TE 设置页启动。
- 主界面：真实 ASR/TTS 状态徽标（ASR `LISTEN/DECODE` 橙色、TTS `SPEAK` 青色）、电池/网络读数、Agent 通道条、普通用户气泡、原生 A2UI 回复卡、重播/新建对话、语音草稿 Dock。长对话在 `ScrollView` 中自动跟随最新消息，A2UI 卡片按真实轮次追加，不再每轮重排导致顺序丢失。
- 草稿：沿用 `ComposerText` 逐码点编辑语义。点按定位光标、拖动框选；PTT 识别结果插入光标或替换选区；A 删除选区或前一个字符；B 只发送当前已确认草稿；语音/识别/A2UI 动作都不会自动发送。草稿在配置变更/主题重建时通过 `onSaveInstanceState` 保留。
- `TeRecordingOverlay`：全屏 TE 录音页，真实计时、RMS 驱动声纹、实时 ASR 预览、松手后的本机识别态；虚拟 BACK 在 PTT 捕获窗口内仍被消费。
- `TeSettingsActivity`：外观 PUTTY/GRAPHITE 全界面同步、Agent 连接入口、Matcha/Piper 中英试听、网络、Kiosk 开关、软件更新、字体大小。更新仍使用原有 `AppUpdater`、SHA-256 与安装包版本校验。
- `TeKeyGuideActivity`：原生 Canvas 重绘的 F300 六键示意 + 五组说明，首启在离线服务就绪后打开一次；也可从主界面顶部米白键重开。
- `TeAgentsActivity`：读取 `TeAgentRuntime.shared()` 的真实绑定记录，点按切换、长按重命名/解绑、右上角或橙色按钮进入扫码；后台探测各 visitor 本地端口并显示在线/等待/离线状态。
- `TeScanActivity`、`TeQrDecoder`：见下。

## 原生 Camera1 + ZXing 扫码

- 使用 `android.hardware.Camera`（Camera1），不依赖 Play Services、WebView 或联网解码。`CAMERA` 权限缺失时显示可恢复错误；清单声明摄像头/自动对焦特性非必需。
- 打开后置摄像头（无后置则回退首个可用摄像头），选择接近 640×480 的 NV21 预览，`setDisplayOrientation` 按前后摄计算，优先连续对焦。每帧回调在 `f300-zxing` 单线程离线解码，`AtomicBoolean` 保证同时在途至多一帧。
- `TeQrDecoder` 直接使用 NV21 亮度平面 + `HybridBinarizer`；原始帧失败时尝试 90°/270° 顺时针旋转，兼容竖屏传感器回调。JVM 单测覆盖正立、旋转和非方形帧。
- 仅接受 `f300://pair?` 邀请；成功后在页面显示 Agent 名称、ID、本地映射端口、安全指纹与能力标签。此时只是候选，用户核对指纹并点「确认绑定」后才调用 `TeAgentRuntime.bindQr`。二维码过期/无效/非配对码不会写入状态；密钥、frps token 不进入 UI 或日志。
- `bindQr` 校验过期时间，写入 `AgentRegistry`，切换新绑定项为当前 Agent，私有 SharedPreferences 同步落盘，重写 `frpc.toml` 并热重载内置 visitor。重新扫描、解绑、切换和进程重启恢复均走同一个 `TeAgentRuntime`。

## 内置 frpc 解包与执行

- APK 资产 `app/src/main/assets/frp/frpc-arm` 大小 `15,794,338` 字节，SHA-256 `2520ECAA6B6A476AFE37BF82837C4249651F35A6A4C22B9D9949897B4C1B1876`。
- `EmbeddedFrp` 首次启动把资产复制到 `no_backup/frp/frpc`，校验 SHA-256 后设为私有可执行，生成私有 `frpc.toml`（`transport.tls.enable=true`，只包含 stcp visitor，不开放入站 proxy），托管进程并合并/脱敏日志。
- Android 7 真机修正：`Process.isAlive()`、`waitFor(timeout)`、`Process.pid()` 等 Java 8/较新 API 在 API 24 的 `core-oj` 上不可用或不存在，现改用 `exitValue()` 探活/轮询、反射读取 pid，并仅在可用时反射 `destroyForcibly`。这是本次真机首跑发现的真实问题。
- `TeAgentRuntime.shared` 每进程一个 supervisor，Any 页面不重复启动 frpc；有已持久化 Agent 时自动恢复隧道。

## DSH 插件：真实会话 → a2ui/1

插件目录：`tools/dsh-a2ui-bridge/`，包名 `dsh-shengtan-a2ui-bridge@1.0.0`。已通过 `plugin_manager install_bundle` 安装到当前 `desktop` profile（row `include:shengtan-a2ui-bridge`，enabled，fiber active），监听 `127.0.0.1:11435`；无需重复安装或授权。详见该目录 `docs/DETAIL.zh.md` 与 `README.md`。

- Host 入口导出 `inject = ['agents','agentDefaultModel','tools']` 的 `apply(ctx, config)`，用 `node:http` 提供 `/health`、`/v1/models`、`POST /v1/chat/completions`。
- 每个请求：读取默认模型路由 → `ctx.agents.create({sessionId, agentOptions, signal, setup})` → 发送带唯一 id 的 `agent.followup(UserMessage)` → `whenIdle()` → 从该真实 `Session` 的已提交 `assistant/message` 事件取最终文本，校验终态 `turn/end` → 清理 handle。保留 DSH 持久化会话，不存在 canned/伪造回复。
- 默认通过该 Agent 专属作用域 `tools.restrict({ allow: [] })` 关闭 Host 工具，避免语音问答意外触发桌面工具；需要工具时可在插件配置设 `allowHostTools: true`。默认 120 秒超时，会取消真实 Agent 并返回 OpenAI 风格错误；最大请求体 256 KiB，并发上限 8，所有 socket/会话随插件 dispose 清理。
- 回复：`choices[0].message.content` 是紧凑 JSON 字符串 `{"f300":"a2ui/1","speak":"…","messages":[{"version":"1.0","createSurface":{"surfaceId":"dsh-…","catalogId":"https://f300.aiptt.local/catalogs/voice/v1/catalog.json","components":[{"id":"root","component":"VoiceReply",…,"text":"真实最终回答",…}]}}]}`。`speak`、`text` 与真实最终回答一致；附 `X-DSH-Session-Id`、`X-DSH-Protocol: a2ui/1`。
- 限制：默认 `conversationContext=last_user` 只转发最后一个用户文本；2026-12-21 Round 17 起支持可选 `bounded`（当前 F300 profile 已启用）：每次仍新建 DSH 会话，但在最后用户消息前附带最近最多 6 条 user/assistant 文本作为上下文（助手 `a2ui/1` 信封解码为朗读文本，不重放原始 JSON；system/developer/tool 始终忽略；单条 ≤1500、总长 ≤6000 字符）。因此可进行有限追问，但更早历史会截断、DSH 自身 system prompt 来自 Host（F300 的 systemPrompt 不转发）、提示 token 随历史增长；不支持图片/流式。本地桥仍无 TLS，只应保持绑定回环，由 frpc stcp 提供跨主机可达。Android 端仍只用固定草稿区与 B 键发送；A2UI `insert_draft` 只写草稿，未知动作/发送动作被忽略。
- 2026-12-21 安全加固：桥支持可选 `authToken`（>=24 字符）；配置后 `POST /v1/chat/completions` 必须带 `Authorization: Bearer <apiToken>`，`/health` 保持开放用于探测。默认只接受回环 Host（`127.0.0.1`/`localhost`/`[::1]`，允许任意端口以适配 visitor 的 18102 等本地端口）；非回环绑定必须显式配置 `allowedHosts`；任何未列入 `allowedOrigins` 的 `Origin` 返回 403。当前本机 `desktop` profile 已配置 `authToken`（仅存于用户 profile patch 与本地忽略文件，不入库），并验证了公网 frps stcp 路径：无 token/错误 token 401、有效 token 200（真实模型 `VoiceReply`，2.19 s）、伪造 Host 403、浏览器 Origin 403。
- Agent 配对邀请：`f300://pair?...` 必填 `apiToken`（>=24 字符），扫码后写入 `AgentRegistry`，发送草稿时作为 Bearer 传给 `http://127.0.0.1:<bindPort>/v1`。`agents.xml` 已改由 `AgentVault`（AndroidKeyStore AES-256-GCM）加密为 `state_enc`，旧明文自动迁移删除；运行中的 `no_backup/frp/frpc.toml` 仍为 0600 明文。`tools/agent-pairing/issue_invite.py` 保留给非 DSH Agent/离线签发，从私有 JSON 读取 frpsToken/secretKey/apiToken，生成邀请 URI、QR PNG/SVG、Agent 侧 frpc stcp proxy 配置与无密钥摘要。
- **DSH 内配对（2026-12-21 晚，v1.1.0）**：用户不必再运行命令行或打开外部 QR 图片。插件 Client 在 DSH 对话输入区下方提供「声谈配对」入口，点击后在 `shell.overlay` 根覆盖层显示居中模态对话框（实时二维码、Agent/端口、有效期、指纹、刷新；Esc/遮罩关闭、焦点循环、滚动锁定）。Host 端在 DSH WebServer 注册同源鉴权路由 `GET /shengtan/pairing/invite`（`auth: required`），Client 用 DSH 会话读取；不再跨域访问 `127.0.0.1:11435`，也不需要放宽 CORS/CSP。桥自带的 `GET /pairing/invite` 仍保留给本机工具/测试。首版曾错误渲染在 composer dock 内，受宿主 transform/clip 影响跑到右下角且「完成」按钮用品牌 token 变白底白字；已改为 `shell.overlay` 居中模态并改固定橙色主按钮，实测模态 bounds `[669,342,645,1067]` 居中于 1982×1752 窗口。
- **真实摄像头扫码已通过（2026-12-21 18:17–18:19）**：用户用 F300 对准 DSH 弹窗二维码，完成候选→指纹核对→确认绑定（`agents.xml`/`frpc.toml` mtime 18:17；DSH 新会话 18:17:58、18:18:24）。随后在正式 release-signed 聊天中用语音提出两条真实问题（“你好”与“你会什么技能”），DSH 分别返回 39 字与 372 字真实回复；F300 原生 A2UI 卡片渲染，自动 TTS 第一条约 10 s（`chunks=6`）、第二条约 77 s（`chunks=62`，`Remote TTS reply finished` 18:19:41，全程约 102 s），TTS 回到 IDLE。证据：`verification/audit-2026-12-21/round8-*`。扫码预览此前被压扁（448×248dp 横向 SurfaceView 塞入竖屏预览），现改为 4:3 `960×720` 预览 + 居中 `300×400dp` 竖屏 3:4 视口与 240dp 方形取景框，实测日志 `preview=960x720 orientation=90`。
- **DSH 内首次设置（v1.2.0，20:15 实测）**：临时把 profile 的 `pairingConfigPath` 指向不存在的文件并热重载后，点「声谈配对」弹窗直接显示设置表单（Agent 名称默认 DSH 桌面 Agent、frps 端口默认 7000、token 为密码输入等）；空提交真实 POST 到 `/shengtan/pairing/setup`，UI 显示“无法保存配对设置 / 配对设置无效：frpsAddr”，未写文件；恢复真实配对路径后 `/health` 报 v1.2.0、`/pairing/invite` ok、弹窗恢复显示 DSH-LOCAL 二维码。证据 `round20-setup-form-live.json`。未用真实 frpsToken 在浏览器里完整提交（密码字段未输入），成功路径由桥单测 + 真实 frps 指纹探测覆盖；Agent 侧 frpc 仍需自行运行。
- **有界多轮上下文实测（2026-12-21 19:50）**：本机 bridge profile 设 `conversationContext: bounded`；真实 DSH 模型两轮：① 用户“请记住这个测试暗号：青松七号。现在只回复：已记住。”→ `已记住。`（1.66 s）；② 请求 messages 带 turn1 user + 原始 `a2ui/1` assistant 信封 + “我刚才让你记住的测试暗号是什么？只回复那四个字。”→ `青松七号`（1.47 s），证明助手 A2UI 信封被正确解码并以文本历史回灌。桥单测 13/13（新增 bounded 用例：历史 user/assistant 文本与 A2UI 解码、system 不转发、原始信封不重放）。证据：`verification/audit-2026-12-21/round17-multiturn-dsh.json`。
- `tools/agent-bridge/agent_server.py` 保留为本地协议参考/测试替身，不再代表正式 DSH 路径。

## 验证记录（2026-12-18）

设备身份必须如实说明：ADB 唯一连接的真机为 `HYST DOSMONO T2`（`ro.product.device=tl5086_1_demo`，Android 7.0 / API 24，`armeabi-v7a`）。它用于本轮真机执行；当前没有 `ro.product.model=F300` 的独立设备可接，因此“F300 成品机专属验证”仍受设备身份限制，但 Android 7 ARMv7、Camera1、内置 frpc 与真实 frps/stcp→DSH 路径均为真机结果。

- JVM 单测：`testDebugUnitTest` 共 25 个测试套件、93 项、0 失败；含二维码正立/90°/270°/非方形、Agent 注册重命名/冲突校验、A2UI/FRP 等原有回归。
- DSH 插件单测：`tools/dsh-a2ui-bridge/test-evidence/bridge-unit-results.json` 7/7；实模 smoke 见同目录 `bridge-smoke.json`，另有 `session-storage-evidence.json` 证明确为已持久化的 DSH v4 zstd 会话日志。
- 真机端到端：`app/src/androidTest/java/com/f300/aiptt/TeRuntimeInstrumentedTest.kt`。在设备内调用真实 `TeAgentRuntime.bindQr`；隔离的临时本机 frps + Agent 侧 frpc 只用于这一轮（临时 token/secret 随机生成，已删除且未写入仓库/证据）。`adb reverse` 仅把设备回环 frps 端口接到测试机。
  - 解包：`no_backup/frp/frpc` 真实存在、可执行、15,794,338 字节，SHA-256 与资产钉值一致；子进程 pid 存活，`/proc/<pid>/cmdline` 指向解包后的 frpc，日志登录成功，phase `RUNNING`。
  - 隧道：设备 visitor `127.0.0.1:18102` 打开并 `GET /health` 经真实 stcp 隧道返回 200、`protocol=a2ui/1`、`plugin=dsh-shengtan-a2ui-bridge`。
  - 真实模型：经隧道 `POST /v1/chat/completions` 返回 200，`model=DeepSeek-V4.1-Flash-1214`、session header `session-3b24749e-f426-4f03-a4c6-9b60618cf553`，真实回答为「我无法确认测试结果，所以不能回复“声谈 F300 真机 frpc 与 DSH 桥接测试通过”。」；Android `A2uiReplyParser` 接受该原始字节并写入 `A2uiStore`，`VoiceReply` 的 `speak==text`。证据：[e2e-frp-dsh-a2ui.json](../verification/te-device/e2e-frp-dsh-a2ui.json)、[e2e-instrumentation.txt](../verification/te-device/e2e-instrumentation.txt)。
- 真机 UI/相机测试（`TeUiInstrumentedTest`）最终单独运行均 `OK (1 test)`：
  - 主界面：真实插入→选区替换→F10 删除→撤销→F11 本机测试发送，回复气泡出现且草稿清空。
  - 录音：等待离线引擎就绪，真实按住 F9，全屏录音页出现并截图，真实 BACK 不打断按住状态，松开后识别/整理，不自动发送。
  - Camera1：真实 `Camera(0)` 启动 `640x480 orientation=90`，回调收到 `460800` 字节 NV21 帧且诊断 `frames>0`、`open=true`；日志见 [ui-camera-instrumentation.txt](../verification/te-device/ui-camera-instrumentation.txt) 与 [camera1-frames.log](../verification/te-device/camera1-frames.log) 的运行时 `F300Scan` 记录。实际取景画面为黑是截图未包含 SurfaceView/镜头环境，不代表无帧。
  - 设置/按键/Agent 页：PUTTY↔GRAPHITE 写入偏好并重建；按键说明真实控件与文案存在；Agents 页真实空态与绑定按钮存在。
  - 测试环境注意：该厂商 Android 7 的 `InstrumentationWatcher` 在 instrumentation 结束时会自行崩溃，并让 `ActivityScenario.close()` 偶尔停在 PAUSED；`TeUiInstrumentedTest` 因此在已断言完业务行为后容错关闭场景，最终单测运行结果为 OK。应用本身不依赖该测试夹具。

真机产物截图：`verification/te-device/main-putty.png`、`recording-final.png`、`keys.png`、`settings-putty.png`、`settings-graphite.png`、`agents-empty-graphite.png`、`scan-graphite.png`。最终 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`（调试签名，版本 0.3.20 / 31）。
