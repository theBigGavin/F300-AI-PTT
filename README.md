# 声谈 · F300 AI PTT

面向汉王 F300 的单一用途 AI 语音客户端。针对 Android 7.0、ARMv7、480×800 小屏设计，中文语音识别与语音合成全部在本机运行；只有用户明确确认后的文字才会发送给兼容 OpenAI Chat Completions 的接口。

## 当前正式界面：TE 原生壳（0.4.0 集成）

`MainActivity` 已改为直接启动原生 `TeMainScreen`，不再渲染旧 `VoiceUi`。暖灰 PUTTY / 石墨 GRAPHITE 两套 TE 角色色板覆盖主界面、全屏录音页、设置、按键说明、Agents 列表与扫码页；`TeRecordingOverlay` 使用真实计时、麦克风电平驱动的声纹与实时离线 ASR 预览，首启按键说明和设置入口都进入 TE 原生页面。详细架构、真机证据与限制见 [docs/te-native-dsh.md](docs/te-native-dsh.md)。

0.4.0 起构建分三层：`debug` 用于真机调试/仪器测试（debug 签名，包含 Piper split-decoder 候选与 FP32 基准资产）；`kiosk`/`standalone`/`release` 为生产变体（release 签名、不可调试，不包含候选模型/JNI、基准模型、候选词典或 `TePreviewActivity`）。生产变体仍保留旧 `VoiceUi`/`SettingsActivity` 死代码用于历史测试夹具，正式入口不可达。

- 录音页：全屏深色 TE 录音界面；按住 PTT 出现，虚拟 BACK 仍被消费，松开后进入本机识别态；文字只写入草稿，A 删除、B 确认发送；松开后可在草稿 Dock 点“撤销”回退本次或此前的草稿修改。
- 设置：外观 PUTTY/GRAPHITE、Agent 列表入口、离线播报试听、网络、Kiosk、更新、字体大小；主题切换后主界面重建并保留草稿。
- 按键说明：原生 Canvas 绘制的六键硬件示意和五组说明；Agents 列表来自真实 `TeAgentRuntime`，支持切换、重命名、解绑与进入绑定。
- 扫码：`TeScanActivity` 使用原生 Camera1（NV21 预览回调）+ ZXing core 离线解码，支持 90°/270° 旋转帧；识别只产生候选，核对指纹并点「确认绑定」才写入 registry 并热重载内置 frpc visitor。
- DSH：`tools/dsh-a2ui-bridge`（v1.1.0）是已安装到本机 `desktop` profile 的 Host + Client 插件，桥监听 `127.0.0.1:11435`，每次 OpenAI 兼容请求驱动一个真实 DSH Agent 会话并用真实最终回答生成 `a2ui/1` `VoiceReply`；桥默认 `conversationContext=last_user`，当前 F300 profile 设为 `bounded`，会把最近最多 6 条 user/assistant 文本（助手 A2UI 解码为朗读文本）作为有界上下文回灌，使 DSH 在 F300 的 12 条历史窗口内可追问（每次仍为新 DSH 会话，system 不转发）。**配对凭据自举（Host 端）**：`POST /shengtan/pairing/setup`（DSH WebServer，同源鉴权）可校验表单、连接 frps 读取 TLS 叶证书 SHA-256、生成 `secretKey`/`apiToken` 并原子写入 `pairingConfigPath`（默认 `~/.dsh/shengtan/pairing.json`）；配对文件中的 `apiToken` 是当前生效的 Bearer/二维码凭据（没有时回退 `authToken`）；首次 setup 会把 `authToken` 种入配对文件（旧手机不变）；重复保存默认保留 `apiToken` 并轮换 `secretKey`；勾选「轮换 API token（撤销已配对设备）」（`rotateApiToken:true`，已配置二维码视图可点「重新配置 / 轮换」进入）会生成新 64 hex token 并立即撤销旧 token（旧 token 401、新 token 200；恢复旧配置后旧 token 恢复 200，均 live 实测 `round25-rotation-live.json`）。DSH 客户端表单（v1.2.0）已接入：无配对文件时弹窗直接显示 Agent 名称/ID、frpc 代理名、frps 地址/端口/token（默认密码输入，带显示/隐藏切换）、本机端口表单，保存后自动刷新二维码；Round 21 已用临时配对文件 + 合成值在 DSH 中真实填写提交成功并生成 ROUND21-TEST 二维码（随后删除临时文件、恢复真实配置，真实配对文件哈希不变）；出错内联显示并保留输入；其他错误提供「重新配置」。**配对入口在 DSH 内**：对话输入区下方「声谈配对」按钮 → 应用根覆盖层 `shell.overlay` 的居中模态对话框显示实时二维码/指纹/有效期（Esc/遮罩关闭、焦点循环、滚动锁定）；Client 通过 Host 在 DSH WebServer 注册的同源鉴权路由 `/shengtan/pairing/invite` 获取邀请，不再依赖外部图片或命令行。桥支持每设备 Bearer `authToken`（chat 必须携带，`/health` 保持开放）、默认只接受回环 Host 并拒绝未授权浏览器 Origin。Android 扫码确认后用邀请中的 `apiToken` 作为 `Authorization: Bearer`；Agent 配置（frpsToken/secretKey/apiToken）由 `AgentVault` 以 AndroidKeyStore AES-256-GCM 加密存入 `agents.xml`；本地对话记录由 `ConversationVault` 以独立 Keystore 密钥加密存入 `conversation.xml` 的 `messages_enc`（两者旧明文均自动迁移删除；运行中的 `no_backup/frp/frpc.toml` 仍为 0600 明文，停止/重载时删除）。`tools/agent-pairing/issue_invite.py` 仍保留给非 DSH Agent 或离线签发（密钥只从私有 JSON 读取，不入库）。已通过 release 构建 staged-E2E 与**真实摄像头扫码→确认→正式 App 对话**验证；详见插件文档、`tools/agent-pairing/README.md` 与验证记录。
- 声谈 × DSH 工作区与会话（Round 57）：桥接现为每个语音会话绑定显式 DSH 工作区（`workspacePath`，默认 `~/Documents/声谈`，标题「声谈」；配对表单可改），通过 `workspaceRegistry.create` + `meta.cwd` + `attachSession` 让会话出现在 DSH 工作区而不是 desktop 配置目录/`_no-cwd`；`/health` 暴露 `workspace:{title,path}`。Round 60 已实现 Phase B 后端与 App 自动续聊：桥接 `X-F300-Session-Id` 恢复同一 DSH 会话（只发新用户文本、usage 仅计本轮、失败回退新会话 + reset 头）、`X-F300-Workspace-Id` 为新会话选择工作区，提供 `GET/POST /shengtan/workspaces` 与 `GET /shengtan/sessions`；F300 App 按 Agent 保存 session/workspace id，同一对话后续轮次恢复原 DSH 会话、“新建对话”清除 session。旧桥忽略新头时仍兼容（每轮新建）。**Round 63 已实现 Phase C**：主界面 Agent 胶囊 → Agents →「工作区与会话」进入 `TeWorkspaceActivity`：查看/切换/新建工作区（新建对话框预填名称与 `~/Documents/声谈-MMdd-HHmm`，可一键创建）；查看当前工作区会话列表；点按会话（本地有历史时先确认）→ 桥接 `GET /shengtan/sessions/{id}/messages`（Bearer，只读，仅最新 40 条 user/assistant 文本，无系统/工具/推理内容）→ 本地当前对话替换为最新 20 条历史并返回主界面显示，下一条语音继续该 DSH 会话；「新建会话」清除已存 session 与本地对话、保留所选工作区；旧桥（404）显示友好错误卡+重试。**Round 64 已通过 `plugin_manager set_plugin` 对桥接插件 disable→enable 把 live 桥切到新代码（未重启 DSH Desktop；`/shengtan/workspaces` 无认证 401、`/health` ok），并用真实 DSH 完成 E2E**：真实工作区 声谈/F300/default-workspace 与真实会话标题/时间显示；真实会话记录只显示用户实际话语与助手文本（新增 `sanitizeTranscriptUserText` 去除 bounded-context 前缀与 `<system-reminder>` 注入，忽略纯 reasoning/tool-call；bridge 22/22）；修复经 frp 隧道载入记录的 `unexpected end of stream`（`DshWorkspaceClient` 每次 UI API 请求 `Connection: close`，不再禁用重试）；图片/工具型会话无助手文本或零消息时提示「暂无可显示的文字记录」且不替换当前对话；真机载入真实会话「重复话语并翻译成英文」显示 2 条历史、载入新建真实会话显示 4 条历史（`已切换会话，已载入 N 条历史记录。`），「新建会话」清空并保留真实工作区；真实聊天带 `X-F300-Workspace-Id` 创建会话、带 `X-F300-Session-Id` 恢复同一会话（同 id、无 reset）并经记录 API 验证 4 条 UAUA 文本。**真实 PTT 语音轮次（ASR→粘性 session→resume→TTS）尚未重新录制**；验证会话保留在声谈历史；详见 `docs/workspace-session-design.md`。
- 真机执行身份：本轮 ADB 可用设备为 `HYST DOSMONO T2`（Android 7.0 / API 24 / ARMv7，`tl5086_1_demo`），并非 `ro.product.model=F300` 的独立整机。本文中“真机”均指这台实际连接设备。

## 交互原则

- 主界面采用 IM 聊天气泡；上方是对话，下方是始终可见的草稿输入框。草稿区支持多行换行（单行起 48dp，随内容增长到约 5 行 / 140dp 上限，超出可纵向拖动查看）；空闲时底部没有整行动作条，阅读空间留给对话。
- 按住 PTT 录音，松开后识别到光标位置，**绝不自动发送**；框选文字后重说会替换选区。
- 点按输入框可移动光标或框选文字，系统输入法保持关闭，修改仍使用语音。
- A 键删除选中的文字；无选区时删除光标前一个字符。误删、语音替换和 A2UI 草稿建议写入均可撤销：只要撤销栈非空，草稿 Dock 标题行右侧（“B SEND · A DEL”旁）就显示 48dp 高的橙色“撤销”胶囊（读屏名称“撤销上一步”），点按恢复上一步的草稿、光标与选区，并提示“已撤销上一步，草稿仍未发送”；撤销栈为空，或发送成功、新建对话后，入口自动隐藏。
- B 键明确发送当前草稿；识别、插入、A2UI 草稿建议和删除都不会触发请求。A2UI `insert_draft` 的 `replace` 仍可整段替换草稿：选区折叠时提示“已替换整段草稿（可撤销）”，且可像其他草稿修改一样从 Dock 撤销，不会自动发送。
- **乐观确认发送（Round 62）**：按 B 确认后用户气泡立即进入对话、草稿立即清空并写入加密会话记录，同时显示「已发送，<目标> 正在处理…」占位与「已发送给 …，Agent 正在处理…已等待 N 秒」提示；回复到达才追加 assistant 消息。取消/失败时清除 pending、保留已发送的用户消息并提示「消息已保留在对话中」，不再让草稿停留在输入框里假装没发过。≥120 s 仅提示「Agent 仍在处理…可继续等待或取消」，不强制失败。
- **不再强制 AI 超时失败（Round 62）**：`OpenAiClient.DEFAULT_READ_TIMEOUT_MS = 0`（OkHttp 读超时禁用；连接/写 15 s）；桥 `timeoutMs` 默认 `0`（不装 abort 定时器/不判失败；客户端断开经 onClose 取消 Agent），运营方可选设 `100..3600000` 硬上限。发送中可按 B 或点全宽「取消发送」显式取消；长回合不再被 120 s 定时失败。
- **主界面去冗余 + 时钟（Round 62）**：移除底部全局「重播」与「新建对话」整行。VoiceReply 卡片自带内联播放条（play/stop + 波形 + 时长 + `REPLAY`/`SPEAKING`，点按重播该回复）；纯文本回退回复整卡可点并标「▶ 点按重播」。新建对话改为 Agent 行 `CH.01` 旁的 48dp teal 图标（`contentDescription="新建对话"`，发送中禁用）。空闲时动作行隐藏，仅发送中显示全宽「取消发送」。状态栏 ASR/TTS 徽标后新增 24 小时 `HH:mm` 时钟（`contentDescription="当前时间"`），随 resume 启动、下一整分钟刷新、pause 停止。
- 短录音保护、操作去抖、空识别保护和新建对话二次确认避免误操作。
- 专用版通过 Device Owner 白名单进入系统级锁定任务；开机启动前台语音服务，异常进程退出后自动恢复。普通开发版仍按需使用 Android 原生屏幕固定。
- 无真实 AI 配置时可开启本机测试模式；测试回复始终以“本机测试回复，不是 AI 内容。”开头。

## 设备与依赖

- Android 7.0（API 24）或更高版本
- `armeabi-v7a`
- 建议至少 2 GB RAM；0.4.0 debug APK 约 426 MB，release/kiosk/standalone 约 283–285 MB（已剥离基准/候选资产）
- JDK 17、Android SDK 35、Build Tools 35.0.0
- Gradle 8.9（使用仓库内 wrapper）

离线引擎使用 sherpa-onnx 2.0.4 Kotlin 绑定和 ARMv7 原生库。ASR 使用 Paraformer 中文 int8 模型。自 0.3.0 起 ASR、TTS 分别是 `:asr`、`:tts` 独立进程的前台服务，由开机广播启动预热，App 仅通过 AIDL/Binder 调用；播放仍在 UI 进程的低延迟音频线程。0.3.2 起中文由 Matcha + Vocos 合成，英文片段由 Piper `en_US-lessac-low` 合成；Piper 模型与紧凑英文词典在 `:tts` 服务中常驻内存。来源及许可说明见 `THIRD_PARTY_NOTICES.txt`。

当前生产 TTS（0.4.0，以 `VoiceEngine.kt` 为准）：中文声学 `model-steps-2-int8.onnx` + Vocos `vocos-16khz-univ-int8.onnx`，`maxNumSentences=8`；英文 FP32 Piper `en_US-lessac-low`（4 线程）。混合语言由单个 `f300-tts-mixed-serial-worker` 按原文顺序串行合成（避免 Matcha/Piper 同时抢四核导致 RTF 翻倍）；纯中文长回复（>180 字）使用 `splitChinese` 多窗口并在部分场景插入缓存 filler 垫音（当前无用户开关，属已知体验债）。`SpeechPlayer` 预取队列 32 块，首次播放前自适应预缓冲（纯中 3.0 s / 纯英 4.5 s / 混合 5.5 s）。RTF 仍大于 1、首音等待与英文质量仍是未解体验债；历史数据见 [docs/tts-continuity-2026-12-18.md](docs/tts-continuity-2026-12-18.md)（该文档记录到 Round 6/steps-3 时期，当前实现已切到 steps-2 + pacing）。**Round 59 英文数字/OOV 修复**：生产紧凑词典 tokenizer 原先把多词数字（`numberToWords` 返回的整句如 `forty five`、`two thousand twenty six`）再次当未知单词逐字母拼读，导致 45/82/100/2026/2435 等被读成 F-O-R-T-Y-F-I-V-E…（字母 R=ˈɑːɹ 连成“errrrrrrrr…”）；`or` 也不在词典而被拼成 O-R。现数字按词拆分查词典、`or` 走覆盖发音、弯引号归一化；离线 FP32 Piper + Whisper 对照：`2026/45` 从 `TWOTHOUSA…FORTYFIVE%` 恢复为 2026/45%，`2435 3190 8:30 5:45` 恢复为完整数字，`tea or coffee` 恢复；JVM `PiperEnglishTokenizerTest` 5 项通过。真实设备重放数字英文的听感验收、词典外专名/所有格/URL 的逐字母回退仍是已知边界。

TTS 填充策略与开关：长交互回复（多句且总字符数 >180）在合成等待间隙插入同语言缓存填充语（`PcmFillerBank`，中文前缀 3 s / 英文 4.8 s）；决策抽为纯 `TtsFillerPolicy` 并有 JVM 测试（`PcmFillerBankTest` 5 项、`TtsFillerPolicyTest` 3 项）。可在私有 `config.json` 设置 `"fillerEnabled": false` 关闭填充（默认开启；TTS 流水线每次读取配置，真实合成/播放不受影响）；也可在 **TE 设置 → 离线播报 → 思考语气词填充** 点按切换（已开启/已关闭），设置写回私有 `config.json`（临时文件+rename、0600、保留其它字段），重启后保持，下一次播报生效。真机已验证页面开关/落盘/重启保持/恢复开启；未用真实 >180 字长回复做关闭态 `PACING` 日志/听感对比。


Piper split-decoder streaming 候选仅存在于 debug 变体（`BuildConfig.PIPER_STREAMING_CANDIDATE=true`），默认 `MODE_OFF`；`kiosk`/`standalone`/`release` 不打包候选模型、JNI，并通过 `requireCandidate()` 拒绝候选/基准 Binder 调用。P3 结论仍为“未晋级生产”；不要把候选压测数据当作默认生产路径的验收。

## 低性能设备调度

- F300 是四核 Cortex-A7 同构 CPU，不使用大小核假设。ASR 与 TTS 固定使用四个推理线程，避免系统空闲热插拔时 `availableProcessors()` 误报单核；普通 interactive 调度下已验证，无需长期锁定性能模式。
- App 启动不再等待模型：`:asr`、`:tts` 在后台预热，界面立即进入对话；预热期 ASR/TTS 徽标显示 `WARM`。ASR 一就绪（真机约 19 s）即可按住 PTT 录音，不必等 TTS（约 35 s）；TTS 未就绪时回复仍显示并等待其就绪后播报。ASR 未就绪时按 PTT 只显示非阻塞提示。标点模型在 ASR 服务中后台预热。
- 离线 Paraformer 的实时预览覆盖从录音开始到当前的完整音频并自动换行滚动；松开 PTT 后仍对完整录音做最终识别。实时文字只在预览阶段计算，长录音的耗时会随音频长度增加。
- 正式界面图标使用自绘 1-bit 像素图标（`TePixelIconView`/`TeIcons`）；旧 `VoiceUi`/`SettingsActivity` 旧界面栈已在 Round 56 移除（含旧 `UiKit`/`AppPage`/`KeyGuideView`/`AppShape`/`PulseView`/`WaveformView` 与旧 Material Icons 使用点），设置与按键说明使用 TE 原生页面框架（`TeUiKit`/`TeKeyGuideActivity`）。
- TE 圆角令牌：主卡片/气泡/输入区/录音文字卡 8dp，键帽/内部控件 6dp，极小标签 4dp；状态圆点保持圆形。旧 `AppShape` 已随旧界面栈移除；`AppTheme.kt` 仅保留当前 TE 仍使用的 `AppThemeMode`/`ThemePalette`/`ThemePalettes` 共享类型，不再代表正式界面配色。
- 主题为 PUTTY（暖灰）/ GRAPHITE（石墨），定义在 `TeTheme.kt`；主界面/设置/Agents/扫码页随主题切换，录音覆盖层固定深色 PUTTY 调色板（README 旧版“两套色板覆盖录音页”已过时）。对比度审计仍发现 PUTTY 多处状态文字与 GRAPHITE 音量键不达标，属待修项。
- TTS 输出经 `SpeechPlayer` 的 32 块有序预取与 16 kHz 单条 AudioTrack 播放；服务端用 4 个预取许可、每请求 `poll(50ms)` 的消费循环与 `synthesisLock` 串行化 native 调用，取消/打断后必须投递终态并允许下一条请求继续。该机制是句级/窗口级流水，不是帧级实时流式；长文是否欠载以真机报告为准。
- 录音和播放线程使用音频优先级，AI 网络与标点预加载使用后台优先级。最长 60 秒的 PCM 与模型保留在内存，冷对话记录仍使用现有文件存储，不把热点 PCM 或模型主动换出到闪存。

Matcha 真机分项与播放报告保存在 `verification/device-candidates/`。报告记录首音时间、逐句合成耗时和 AudioTrack 欠载，不把测试完成等同于零停顿，也不代表主观听感验收。

本机实测未采用 XNNPACK；动态 INT8 仅用于中文声学/Vocos（Vocos MatMul 主导因此收益大，声学 Conv 主导收益小），静态 int8 Piper 因运行时稳定性未采用。内置 ONNX Runtime 1.28.2 另加入 ARMv7 NEON `QuantizeLinear`（原 ARM32 为标量，独立内核约15×、集成算子约7.5×），见 [tools/native/patches/onnxruntime-1.28.2-armv7-neon.patch](tools/native/patches/onnxruntime-1.28.2-armv7-neon.patch)。C++ 词典预分配改善启动但未显著提升合成吞吐；正式版继续四线程 CPU。

0.2.2 采纳了 NEON/FFT 运行库候选：ONNX Runtime 1.28.2 换为本机裁剪源码构建（合入 MLAS `sgemm_3x16` NEON 内核补丁，仅提供 CPU 执行，Nnapi/WebGpu/Xnnpack 符号存在但无实际功能），kaldi-native-fbank 的 rfft 改为初始化时一次性创建 FFT plan。相同条件（4 线程 CPU、noiseScale=0、交替各 2 轮×3 重复）的真机基准中，Matcha 波形哈希逐位一致，分项合计中位数从 6301 ms 降至 5471 ms（−13.2%）：声学模型 3932→3544 ms（−9.9%）、Vocos 声码器 2244→1871 ms（−16.6%）、ISTFT 后处理 111→42 ms（−62%）。数据与产物指纹见 `verification/device-candidates/matcha-neon-1.28.2-final-comparison.json`。构建源码与复现脚本见 `tools/native/`。

## 构建

```bash
./gradlew testDebugUnitTest assembleDebug
```

Windows 可使用：

```bat
gradlew.bat testDebugUnitTest assembleDebug
```

调试 APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。为消除测试包与正式包的设备所有者/Kiosk 调度差异，0.3.16 起调试包、Kiosk 包和仪器测试目标统一使用正式应用 ID `com.f300.aiptt`；仪器测试包为 `com.f300.aiptt.test`。测试机只需保留这一套包，不再安装 `.candidate` 候选包。

普通版生产包使用 `./gradlew assembleStandalone` 生成（`app/build/outputs/apk/standalone/app-standalone.apk`，应用 ID `com.f300.aiptt`，非 Kiosk，release 签名、不可调试）；专用 Kiosk 包使用 `./gradlew assembleKiosk`（`app/build/outputs/apk/kiosk/app-kiosk.apk`，默认开启 Kiosk，release 签名、不可调试）；`assembleRelease` 生成通用 release 包。生产变体不包含候选/基准资产与 `TePreviewActivity`。

生产签名材料不进入 Git：根目录 `keystore.properties` 指向 `.keystore/f300-release.jks`（两者均被 `.gitignore` 忽略）。没有 `keystore.properties` 时生产变体不签名，不能作为发布包。当前项目 release 证书为 `CN=F300 ShengTan Release`（SHA-256 `238906f6…19c252ed`）；该密钥由本地生成并保管，正式量产前应转入离线密钥管理/备份，并重新评估是否继续使用同一证书。debug 变体仍使用 Android Debug 证书（`CN=Android Debug`，SHA-256 `0a33c978…6fcb2db`），不可作为发布包。

## 配置 AI 接口

0.4.0 起 `config.json` 以应用私有目录 `files/config.json` 为准（首次加载时权限收紧为仅应用可读写）。首次配置可临时把 `config.example.json` 复制为设备的以下位置并命名为 `config.json`：

```text
/sdcard/Android/data/com.f300.aiptt/files/config.json
```

填写 `baseUrl`、`apiKey` 和 `model`，并将 `testMode` 设为 `false`。`baseUrl` 通常为服务接口的 `/v1` 根地址，不要包含 `/chat/completions`。首次启动时应用会把外部 `config.json` 导入私有目录并删除外部副本；之后私有配置为唯一权威，外部残留会被清除，避免其他应用/ADB 篡改。请通过安全渠道保存密钥，不要将真实 `config.json` 提交到仓库。

Kiosk 退出保护（默认拒绝 + PIN 哈希）：必须在私有 `config.json` 提供 `kioskExitPin`（4–8 位数字）才能从设置页退出 Kiosk；未设置时点击「退出 Kiosk」只显示拒绝说明，不提供退出路径。应用首次加载会把明文 `kioskExitPin` 派生成加盐 PBKDF2-HMAC-SHA1（30,000 次迭代，格式 `pbkdf2-sha1$30000$<saltHex>$<hashHex>`）并原子改写为 `kioskExitPinHash`、删除明文；也可直接下发 `kioskExitPinHash`。之后「退出 Kiosk」必须输入正确 PIN；连续 5 次错误触发 30 秒冷却（按钮禁用并每秒倒计时，冷却后恢复），正确 PIN 退出后可再次点击「开启 Kiosk」。哈希保存在应用私有 `files/config.json`（0600），不写日志；4–8 位数字 PIN 熵有限，哈希属纵深防御而非强口令；连续错误次数、墙钟与单调时钟截止及 boot_count 保存在私有 `kiosk_guard` SharedPreferences，force-stop/重启不会清零，到期自动清除并恢复尝试；同一次开机内以单调时钟截止为准（改墙钟无法缩短/延长），跨真实重启后回退墙钟并封顶 30 秒（若重启前把墙钟调回过去，剩余冷却可能丢失；无受信网络时间；无递增惩罚/持久审计日志）。**轮换 PIN（Round 36）**：在私有 config 保留旧 `kioskExitPinHash` 的同时加入新的明文 `kioskExitPin`，下次启动会把新 PIN 派生为新 hash、覆盖旧值并删除明文（真机验证：旧 PIN 被拒、新 PIN 可退出 Kiosk，且可再次开启；无应用内改 PIN UI）。**真实重启（Round 36）**：两次 `adb reboot` 验证 guard 文件跨重启保留 5 次错误与旧截止，应用/Kiosk/三进程+frpc 自动恢复；约 40 s 真实启动期间 30 s 冷却到期，重新打开退出对话框时清空过期记录；仍无受信时间源。Round 43 实测同 boot 内用 root 改墙钟：单调截止不变、倒计时继续、到期恢复；审计墙钟时间戳非单调。Round 53 跨重启加固：重启后首次检查对持久锁定重新装填完整 30 s 单调冷却，不再信任墙钟截止——真机 `adb reboot` 后旧 wall 截止已在过去仍 `已锁定（24S）`、约 33 s 后正常到期（`lockout_expired source=tick`）；首版仅改策略曾导致重启后永远 30S 的回归，已发现并修复；re-arm 在重启后首次打开退出对话框时发生；审计仍为本地墙钟 UTC（本次含首版回归遗留的一条无 expired 的 `lockout_active`，audit 2,241 B）。**TalkBack**：退出对话框对错误 PIN、锁定开始、锁定到期各主动播报一次（倒计时不逐秒播报）；未人工听读验收。**运维手册**：设置/轮换/忘记 PIN 恢复/UTF-8 备份编码/真实重启行为见 `docs/kiosk-pin-recovery.md`。**本地审计日志（Round 37）**：`files/kiosk_audit.log`（0600，UTC 行 `<time>|<event>|<detail>`，最大 64 KiB 丢弃最旧完整行）记录 `pin_migrated`、`pin_wrong`、`lockout_start`、`lockout_active`、`lockout_expired`、`exit_granted`、`exit_denied`，不含 PIN/输入内容，仅本机、可被 root/重装清除，不是集中式或防篡改审计；`KioskAuditLogTest` 4 项单测、真机完整轨迹（默认拒绝→迁移→4 次错误→锁定→到期→正确退出→再默认拒绝）见 `round37-kiosk-audit.log`。

网络安全配置只允许 `127.0.0.1`/`localhost` 回环使用明文 HTTP（用于本机 frp visitor → Agent API）；远程模型接口与更新地址必须使用 HTTPS，明文 HTTP 会被系统拒绝。

实体键值：PTT = F9（139，扫描码 88）、A = F10（140）、B = F11（141）。原厂系统会在应用收到事件前把 F12 转为虚拟 BACK，因此 `system-config/Vendor_0001_Product_0001.kl` 将 PTT 的扫描码 88 改为 F9；应用默认配置同步使用 F9。可在配置文件的 `keys` 中调整。

Root 设备通过 Magisk 模块安装，不写原厂系统分区：将 `system-config/module.prop` 放到 `/data/adb/modules/f300_ptt_keylayout/module.prop`，将键位表放到该模块的 `system/usr/keylayout/Vendor_0001_Product_0001.kl`，重启后生效。删除 `/data/adb/modules/f300_ptt_keylayout` 并重启即可恢复。

## 测试与验证状态

桌面测试覆盖光标插入、选区替换、逐字删除、Unicode 字符、空输入、请求体、历史上限、HTTP 错误、PCM 转换、采样率归一、峰值与防爆音处理、识别滑窗，以及有界流水线的并行、预缓冲、背压、取消和异常传播。

设备测试使用真实 ARMv7 引擎、官方中文测试音频和真实 Activity，覆盖 ASR、TTS、AudioTrack 播放，以及输入框插入、选区替换、A 删除、从草稿 Dock 真实点击“撤销上一步”、B 发送和新建对话取消；另覆盖 A2UI `DraftProposal` 整段替换草稿后的提示与撤销恢复。运行方式：

```bash
./gradlew testDebugUnitTest assembleDebugAndroidTest
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r com.f300.aiptt.test/androidx.test.runner.AndroidJUnitRunner
```

Agent 侧 frpc：**Round 42 起 live 已从 harness 外部 PID 17800 切换为当前用户 Startup 自启**——稳定私有配置 `C:\Users\guowe\.f300\frp\frpc-agent-dsh.toml`（ACL 仅当前用户读 + SYSTEM/Administrators），真实 Startup `F300-Agent-Frpc.vbs`，隐藏 wscript supervisor PID 11896 + worker frpc PID 17828（2026-12-22 09:xx 中断恢复后由 Startup 新会话拉起；此前依次为 32440/19732、10900/32360→9920；旧 17800 已退役）；设备内置 visitor → frps → 新 frpc → 本机桥 `/health` 实测 ok/v1.2.0，杀 worker 后约 3 s 自动重启并恢复；凭证轮换时需手动同步稳定配置（见 `tools/frp/README.md`）。DSH 插件可选 `frpcBinaryPath`（默认空，live 未启用，不是 Windows 服务；需 DSH 运行，与自启/外部进程对同一代理名互斥，live 验证 `round27-managed-frpc-live.json`）仍保留。仍不是 Windows 服务、真实注销/重新登录自启未实测、无日志捕获/退避上限/健康 UI；frpc TLS 校验仍未闭环。**设备内置 frpc（Round 44）**：`EmbeddedFrp` 对子进程异常退出/启动失败自动重启（1/2/4/8/15 s 有界退避，run token 防旧尝试复活，登录成功复位退避；Agents 卡片显示“重连中 · …”）；真机杀内置 frpc 后约 2 s 重启、约 3.1 s visitor `/health` 恢复 ok/v1.2.0；连续 4 杀退避 1→2→4→8 s、约 18.7 s 恢复；整 app 进程被杀仍需系统重启 app，`stop()`/重载互斥未在真机独立验证。**Agents 在线判定（Round 45）**：改为经隧道 `GET http://127.0.0.1:<visitorPort>/health`（HTTP 200 + status ok + 非空 version），`TeAgentRuntime.awaitReady` 同源；真机停 host frpc 时 TCP 仍可连但 `/health` 失败，Agents 由“1 在线/在线 · 隧道与 DSH 桥健康”正确变为“0 在线/等待对端在线 · frpc 已登录”，host 重启后约 2 s 恢复。**扫码确认绑定（Round 46）**：`TeScanActivity.confirmBinding` 在 `bindQr` 后后台 `awaitReady(10_000)`（frpc 登录 + 隧道 `/health`），就绪才报成功/650 ms 后关闭；超时显示“● 已绑定 · 隧道尚未就绪”+检查说明并恢复确认/重扫；真实摄像头扫码确认流程本轮未重拍，超时分支无独立 JVM 状态机测试。

当前 `testDebugUnitTest` / `testKioskUnitTest` 为 **43 suites / 182 tests / 0 failures / 0 skipped**（含邀请生成器兼容、v16 密集 QR 解码、更新清单验签/HTTPS、TTS 长回复超时策略、AI 取消/无强制读超时、状态栏时钟、A2UI 跨轮更新/回滚/ChoicePicker 选择/朗读绑定、Kiosk 退出 PIN 策略/冷却/PBKDF2 哈希迁移、TE 主题 WCAG 对比度、Agent 状态迁移等 JVM 用例）。DSH 桥 `scripts/bridge-unit.mjs` 为 **22/22 passed**（含 Round 57 工作区绑定、Round 60 会话恢复/回退/工作区会话 API、Round 62 零超时慢轮次测试、Round 63 会话记录只读 API 测试）。release-signed 目标可通过用 release 密钥重签 `app-debug-androidTest.apk` 后执行 instrumentation；已通过 `TtsCancellationInstrumentedTest` 2/2、`AgentVaultInstrumentedTest` 1/1、`TeAgentE2EInstrumentedTest` 1/1（staged 邀请→frpc→DSH→A2UI→TTS→重播）、`SpeechReplacementInstrumentedTest` 1/1（播报中到达新回复时替换旧播报而非丢弃）、`OpenAiClientDshInstrumentedTest` 1/1（OkHttp 经内置 frpc + Bearer 访问真实 DSH，6.27 s）、`ConversationVaultInstrumentedTest` 1/1（对话记录 Keystore AES-GCM 加密/旧明文迁移/清除；真机 5525 B 明文 → 5692 B 密文，界面会话保留）、`A2uiRendererInstrumentedTest` 1/1（Column 内 Button 非零宽且 ≥48dp、ChoicePicker chip ≥48dp、多选增删实时数据模型；不启动 MainActivity/不触碰 prefs）、`SendCancelInstrumentedTest` 1/1（loopback 慢服务 10 s 延迟下：发送中先断言提示“已等待 \d+ 秒”并等待计时推进到 ≥1 秒，再真实点击「取消发送」CTA；取消生效、草稿保留、会话不追加、重播/新建恢复、config.json 还原；51.42 s）。录音覆盖层改用 graphite palette（两主题下与深色背景匹配）；主界面 Agent 胶囊/草稿 contentDescription 动态包含当前 Agent 与草稿内容/选区，提示条设置 polite live region。发送中底部动作行显示全宽「取消发送」，与 B 键取消并存；提示条每秒原地更新“已等待 N 秒”（TalkBack 不逐秒重复播报），仍无进度百分比/预计剩余时间。发送中按 B 可取消进行中的 AI 请求（OkHttp `Call.cancel()` 真正中断；草稿保留）；默认 AI 读超时 130 s，略大于 DSH 桥 120 s。**真实摄像头扫码路径**已由使用者用 DSH 弹窗二维码完成：F300 扫码确认后绑定 `DSH-LOCAL`，先后发送两条真实问题并收到 39 字/372 字 DSH 回复，A2UI 卡片渲染、自动 TTS（`chunks=62`，约 102 s）完整结束；证据见 `verification/audit-2026-12-21/round8-*`。设备回归仍包括官方中文音频识别、Matcha 离线合成、连续中文与中英混读、播放取消与草稿编辑；F9／F10／F11 通过系统按键注入回归，实体键和真实麦克风为初步手工验证。连续播报与英文音色仍建议由使用者做最终听感验收。

## 0.2.1 Kiosk 与常驻修正

专用版使用 Device Owner 管理的 `LOCKED` 任务，不再把普通 `PINNED` 屏幕固定当作 Kiosk 完成。设备已有系统账号时，保留账号，通过 `dpm set-active-admin` 和 root 写入可恢复的 Device Owner 标记。前台语音服务支持开机启动、`START_STICKY` 异常恢复和任务移除恢复；主动退出 Kiosk 会停止服务并解除锁定。

Android 7 即使在锁定任务中仍可能通过边缘手势显示瞬时系统栏。专用刷机包使用可恢复的 Magisk 启动模块将上下装饰区域移出屏幕，同时保留 SystemUI、ADB、Root、音量与 USB 功能。`KioskInstrumentedTest` 覆盖真实锁定状态、最近任务与状态栏手势、前台服务启停和恢复；另已在 F300 上完成重启及强制终止进程后的恢复验证。ADB `force-stop` 是显式开发停止操作，不属于普通崩溃恢复承诺。

专用版 `MainActivity` 声明 `directBootAware`，避免系统开机时先进入 `FallbackHome` 而短暂露出旧桌面壁纸。用户解锁前只显示不读取用户存储的声谈安全启动页；收到 `ACTION_USER_UNLOCKED` 后才加载配置、会话和语音模型。开发版保持原有启动行为。

无障碍补充（Round 40）：按键说明示意机的 GRAPHITE 音量键 `＋/－` 由深字 `inkOnSignal`（on `#2A2F29`，1.17:1）改为 `onCard`（`#F7F3E8` on `#2A2F29`，12.32:1；PUTTY 15.35:1），真机 GRAPHITE 截图验证字形可见并恢复 PUTTY；`TeContrastTest` 覆盖两主题。Round 41：扫码候选“● FRP-STCP · 待确认”状态文字由 `orangeLo`（GRAPHITE 深卡 2.51:1）改为 `orangeInk`（5.55:1；PUTTY 5.22:1），`TeContrastTest` 覆盖（单测/对比度计算，未实拍候选卡）。Round 47：`FontScale` 扩展至 Agents 与按键说明；真机特大（1.32）UI bounds/截图验证 Agents 标题/摘要/DEFAULT/卡片/按钮/说明全部在屏内、不重叠，按键说明标题/图例随字号缩放且 `VOL ＋ / －`/`POWER` 完整可见（示意机画布固定）；Round 48：`FontScale` 扩展至扫码页（标题/提示/按钮全量；步骤条封顶 1.08、候选卡封顶 1.16）；xlarge 真机验证三步条同排无溢出、标题 2 行/说明 3 行、取景器 3:4、上滑后两按钮与底部 3 行说明均在屏内；候选卡未显示未实拍。Round 49：`FontScale` 扩展至录音覆盖层（封顶 1.16）；xlarge 下用 root sendevent 注入真实 PTT 按住约 1.9 s，截图 480×800 像素带显示标题两行、转写区、松开按钮 CTA、脚注、底部品牌行均在屏内（录音刷新致 uiautomator 无法 dump 覆盖层 XML；仅静音按住）。Round 50：`TeDialogs.scale` 让 AlertDialog 跟随字号（Agents 长按菜单/重命名/解绑确认 xlarge 实拍：标题、61px 列表项/按钮、63px 输入框、3 行正文均在 480×800 屏内；BACK 取消解绑后仍 1 在线；设置页 PIN 对话框接入同一 helper，未在 xlarge 单独截图）。Round 51：剩余 AlertDialog 全部接入 `TeDialogs.scale`——新建对话确认框 xlarge 实拍标题/3 行正文/两按钮在屏内（点保留后对话未清空）；无 PIN 默认拒绝框标题/4 行正文/知道了在屏内（点后 Kiosk 仍 LOCKED，审计追加 exit_denied，audit 1,167 B）。Round 52 补齐“名称无效”提示框与退出 Kiosk PIN 输入框的 xlarge 实拍（标题/说明/输入框/按钮全部在 480×800 屏内；PIN 输入框软键盘弹出后的布局未截图；取消改名/取消 PIN 不改变名称与 Kiosk 状态；临时 PIN 仅追加 pin_migrated，audit 1,234 B）——源码全部 AlertDialog.Builder 使用点均已 xlarge 实拍。旧 VoiceUi/SettingsActivity 旧界面栈已在 Round 56 移除，不再存在该覆盖缺口；Android 系统权限对话框等系统界面仍不在应用控制范围；紧凑/大字未单独截图，验证后恢复标准。

## 发布说明

发布物门禁：`python tools/release/verify_release_artifacts.py --json-out <report.json>` 对 `dist/F300-ShengTan-0.4.0/` 做 **43 项检查**（SHA256SUMS、版本、发布/调试签名、非 debuggable、无 TePreviewActivity、生产无候选/基准资产且 debug 含全部、主 APK 无嵌入 git revision 元数据且无 AGP dependency-info 签名块），当前 **PASS 43/43**；负向替换 kiosk 为 debug APK 时 **FAIL 37/43** exit 1。脚本不改产物，详见 `tools/release/README.md`。

一键本地发布：`powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\build_release.ps1 -GateReport <report.json>` 自动完成单测/构建/桥单测/重签测试 APK/刷新 dist/SHA256SUMS/门禁；Round 34 实测 JVM 36 suites / 152 tests、桥单测 16/16、gate PASS 43/43，产物已安装到测试机并核对哈希。**字节级可复现构建已在本机同工具链验证**：关闭 `vcsInfo` 后仍发现 AGP `dependenciesInfo` 签名块（SDKP，0x504b4453）每次打包变化；关闭 buildTypes `vcsInfo` 与 `android.dependenciesInfo` 后，`packageKiosk/packageRelease/packageStandalone/packageDebug --rerun-tasks` 全量重打包的哈希与 dist 完全一致。仍以脚本产出的 SHA256SUMS/release notes 为准。**干净克隆验证（Round 35）**：`powershell -File tools\release\verify_clean_clone.ps1` 将已提交 `HEAD` 导出到全新目录（仅跟踪文件，无主树 build/dist），挂载本地工具链前提后运行标准发布流程并逐项比较：最终 `compared=6 mismatches=0`（218 tasks executed、3m48s、gate 43/43，exit 0）；测试 APK 也已刷新为确定性干净顺序（`bc499717…`/`19e5ebc1…`）。Round 36 提交后再次干净克隆（HEAD `6ee12d8`）：首次仅 debug 旧增量包 `a939b2c6…` 与克隆 `ca1e387f…` 不匹配（kiosk/release/standalone/测试 APK 即匹配），主树强制 `:app:packageDebug --rerun-tasks` 后得到相同 `ca1e387f…`，刷新 dist 后最终 `CLEAN-CLONE PASS`（218 tasks executed、3m53s、gate 43/43、compared=6 mismatches=0、elapsed 271.7s、exit 0）。Round 37 提交后干净克隆（HEAD `bd75b46`，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m19s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 354.3s、exit 0（此前已在主树主动强制重打包 debug 归一）。Round 38 提交后干净克隆（HEAD `d2ca60b`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m10s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 345.9s、exit 0（debug/debugTest 已主动强制重打包归一）。Round 39 提交后干净克隆（HEAD `24c251e`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m19s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 356.9s、exit 0（debug 已主动归一，测试 APK 未变）。Round 40 提交后干净克隆（HEAD `c944047`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m1s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 337.3s、exit 0（debug 已主动归一，测试 APK 未变）。Round 41 提交后干净克隆（HEAD `e19f76e`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m15s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 350.5s、exit 0（debug 已主动归一，测试 APK 未变）。Round 44 提交后干净克隆（HEAD `60eff65`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m20s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 356.2s、exit 0（debug 已主动归一，测试 APK 未变）。Round 45 提交后干净克隆（HEAD `4aee932`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m18s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 353.2s、exit 0（debug 已主动归一，测试 APK 未变）。Round 46 提交后干净克隆（HEAD `81d8c32`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m22s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 358.3s、exit 0（debug 已主动归一，测试 APK 未变）。Round 47 提交后干净克隆（HEAD `1cd404b`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m26s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 362.6s、exit 0（debug 已主动归一，测试 APK 未变）。Round 48 提交后干净克隆（HEAD `85aaefd`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m21s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 357.7s、exit 0（debug 已主动归一，测试 APK 未变）。Round 49 提交后干净克隆（HEAD `9f88bb1`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m23s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 358.8s、exit 0（debug 已主动归一，测试 APK 未变）。Round 50 提交后干净克隆（HEAD `23d41d0`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m28s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 364s、exit 0（debug 已主动归一，测试 APK 未变）。Round 51 提交后干净克隆（HEAD `d1994e3`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m23s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 361.4s、exit 0（debug 已主动归一，测试 APK 未变）。Round 53 提交后干净克隆（HEAD `579edec`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m39s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 386s、exit 0（debug 已主动归一，测试 APK 未变）。 Round 56 提交后干净克隆（HEAD `8fdfa4c`，build 34，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 13m56s、bridge 16/16、gate 43/43、compared=6 mismatches=0、elapsed 1429s、exit 0（与主树重打包并行且清理等待 Gradle daemon，耗时偏长；六项哈希一致）。 Round 58 重建官方 build 37（Device Owner 静默 OTA）后提交干净克隆（HEAD `fd5c9a8`，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 5m6s、bridge 17/17、gate 43/43、compared=6 mismatches=0、elapsed 337.6s、exit 0（探针测试已移除并重建测试 APK，六项哈希一致）。 Round 59 重建 build 37（Piper 英文数字/or 修复 + 标题动态版本）后提交干净克隆（HEAD `0c9945d`，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 4m37s、bridge 17/17、gate 43/43、compared=6 mismatches=0、elapsed 304.9s、exit 0。 Round 60 重建 build 37（DSH 粘性会话/工作区 API）后提交干净克隆（HEAD `188130c`，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 4m23s、bridge 20/20、gate 43/43、compared=6 mismatches=0、elapsed 292.6s、exit 0。 Round 62 重建 build 37（草稿/乐观发送/超时策略 + 主界面去冗余与时钟）后提交干净克隆（HEAD `8f0e6e7`，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 2m58s、bridge 21/21、gate 43/43、compared=6 mismatches=0、elapsed 202.1s、exit 0。 Round 63 重建 build 37（Phase C 工作区/会话页面 + 只读记录 API）后提交干净克隆（HEAD `7f34ba1`，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 3m55s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 260.1s、exit 0。 Round 64 重建 build 37（live 桥激活 + 真实记录清洗/隧道 EOF/零文字会话修复）后提交干净克隆（HEAD `f063834`，mainDirty=False）首次即 **CLEAN-CLONE PASS**：218 tasks executed、BUILD SUCCESSFUL 3m31s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 239.4s、exit 0。注意旧增量 debug/测试 APK 可能 zip 条目顺序不同导致哈希不同，发布前应全量重打包或使用脚本刷新；跨机器/托管 CI 仍未验证，详见 `tools/release/README.md`。
**OTA 部署注意（Round 58 更新）**：回环 OTA 的验签/下载/校验已通过；Round 58 新增 **Device Owner 静默会话安装**（`DeviceOwnerInstaller` + `UpdateInstallReceiver` + 结果轮询/回退），真机在 DOSMONO T2 上从 `0.4.1-ota-base/35` 在线升级到 `0.4.2-ota-target/36` 成功：不启动被厂商白名单拦截的 `PackageInstallerActivity`，约 85 s 完成，自动重启 HOME/Kiosk LOCKED，数据/vault/DO 保留，无 `hyst app not in white list` 日志。**静默路径要求应用为 Device Owner（Kiosk 构建）**；非 DO 的 standalone/release 仍受 DOSMONO PackageInstaller 白名单（`hyst_allow_install_apps` 仅 `com.dosmono.moui`/`com.dosmono.upgrade`/`com.ucloudlink.uservice`）限制，需要 OEM 放行或 adb/设备管理兜底。官方版本 **0.4.0 / build 37**（测试包 35/36 不交付；清单 versionCode 必须 >37；非调试包不可降级）；真实 HTTPS/CDN/灰度/回滚/签名轮换、失败与待确认分支真机演练仍未完成。部署、签名、版本号与发布前检查清单见 `docs/ota-deployment.md`。

0.4.0 的 `release`/`kiosk`/`standalone` 已使用项目 release 证书签名且不可调试；debug 构建仅用于真机调试/仪器测试，不是发布包。生产签名密钥、`keystore.properties`、JDK、Android SDK、Gradle 缓存与构建输出不在源码仓库中。模型再分发权限未由本项目独立担保；公开或商业分发前，请自行审查上游模型与数据集条款。**生产就绪度仍未闭环**：DSH 单轮/超时错配、Agent 侧 frpc/二维码签发、二维码长期凭据与 TLS 证书校验、DSH 桥认证、长文 180 s 超时、filler/pacing、UI 对比度/触控/无障碍、全应用长稳/能效与目标 F300 整机验证等仍待完成；详见 `verification/audit-2026-12-21/PRODUCTION-READINESS.md`（审计目录被 gitignore，仅本地保留）。
