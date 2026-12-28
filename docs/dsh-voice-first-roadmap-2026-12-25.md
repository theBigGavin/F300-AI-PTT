# 声谈 × DSH：语音优先的完整体验路线（2026-12-25，R144–R146 起）

> 原则（2026-12-26 用户校正）：**对话内容用语音，指令/命令操作用点按菜单**——不再做语音指令拦截，不用 TTS 播报控制确认。F300 上主对话不要求输入法；所有命令类操作从紧凑图标/按钮打开声谈自绘 **toast 指令菜单**（`TeMenu`）完成，反馈为声谈轻提示（`TeToast`）+ 图标状态。WiFi 密码与目标内容填写保留输入框。每个能力都要显示「正在发生什么」，不用用户干等。

## 已落地（R144–R146）

| 能力 | 交互（无输入法） | 实现/验证 |
|---|---|---|
| Goal 启动 | **R147 改为菜单驱动**：点 agent 行里的目标图标 → toast 指令菜单 →「以当前草稿启动目标」或「新建目标…」填写目标 → 启动；不再语音拦截 | bridge `POST /shengtan/goal` action=start；`TeMenu` + `runGoalControl` |
| Goal 暂停/继续/完成/清除 | 点目标图标 → toast 菜单点按 暂停/继续/完成/清除；反馈 TeToast + 图标颜色（进行中青绿 / 已暂停橙）；**不语音播报、不拦截语音** | bridge `goals` pause/resume/complete/clear；R147 真机验证：暂停态图标 → 菜单点「继续目标」→ 图标变进行中，bridge active/armed rev34；`bridge-unit` 24/24 |
| Goal 状态可见 | **R147：收起后只是 agent 行里的一个 48dp 图标按钮**（无整行、无文字 chip、不占阅读高度）；颜色表达状态，点按弹 toast 菜单显示目标/阶段/轮次/操作；2.5 s 刷新 | 真机 R147：目标图标 [146,123][207,184] 与新建/Agent 同行；主界面无「◎ 目标」节点；菜单为声谈纸卡「声谈 // 指令菜单」；操作后菜单关闭，图标即时更新 |
| 声谈自绘 UI | 切换/新建/解绑/退出 Kiosk 等确认与选项、轻提示、输入框全部改为声谈纸卡风格（`声谈 // DSH` 眉题、48dp 大按钮、内联错误）；仅 WiFi 密码保留系统对话框 | `TeDialog`/`TeDialogs`/`TeToast`/`TeUiKit.input`；真机验证切换会话弹窗所有节点 `package=aiptt`；`Toast.makeText` 清零，`AlertDialog` 仅剩 WiFi 密码处 |
| 更新检查 | 设置 → 软件更新 → 检查更新 | 设备 `config.json` 增加 `updateUrl`；本机签名更新源（回环 HTTP + `adb reverse tcp:18080 tcp:18080` + host `r146-update-www`）；真机显示「已是最新版本 v0.4.1（当前构建 38 已是更新源最新 v0.4.1/38）」；生产需 HTTPS 源 |

## R157 已落地：模型选择（2026-12-26）

- **桥接**：`GET /shengtan/models`（Bearer）读取 DSH 默认选择与 `modelController.catalog()`；`POST /shengtan/model`（Bearer）校验目录成员与推理强度后调用 `agentDefaultModel.saveSelection()` 并读回确认。固定 config 路由拒绝切换；保存失败/未确认绝不报成功。`bridge-unit` 29/29。
- **F300**：设置 → **DSH 助手 → 模型选择**（48dp 点按行，实时显示当前模型）→ 声谈自绘 `TeMenu`（列出提供方/模型，当前项橙色；有推理强度时进入自绘强度子菜单）→ `TeToast` 结果。无输入法、无系统对话框、无新增主界面占用行。`TeMenu` 选项区有滚动上限，短菜单样式不变。
- **真实验证**：主机实时目录 3 个模型；桥接切到 tokvault 后真实新回合返回 tokvault 元数据 `OK` 并恢复 eyuai；F300 真机从设置菜单点 tokvault.stream 与 eyuai 往返，行文案、toast 与桥接读回一致。最终 kiosk `8294894f…`（297,366,763 B，设备已装），JVM 65 suites/320 tests，gate 43/43。
- **边界**：只改 DSH 全局默认模型，对之后新建 Agent 生效；已有会话保持捕获的路由。按会话模型切换、推理强度上屏以外的模型管理（如自定义模型）不在本轮。

## R158 已落地：智能团队协作开关（2026-12-26，goal round 1）

- **桥接**：`GET /shengtan/team?sessionId=…` / `POST /shengtan/team {sessionId,enabled}`（Bearer）读取并切换实时根会话的 DSH Agent Teams 模式（`agentTeams.isEnabled/setEnabled`，实际以 Session log `team/mode` 持久化）。关闭只影响后续步骤的工具/提示，不删除任务/子代理；离线、缺失服务、非根、无效参数、已生效但未确认持久化均如实反馈。`bridge-unit` 31/31。
- **F300**：设置 → **DSH 助手 → 智能团队协作**，48dp 原生点按状态按钮（青绿已开启/中性已关闭/重试/离线不可用），结果只用 `TeToast`，不拦截语音、不做 TTS 控制播报、不用输入法。`DshTeamControlTest` 3 项；全量 JVM 66 suites/323 tests；gate 43/43。
- **真实验证**：F300 绑定的实时根会话初始开启；R158 安装后真机点按关闭 → 行/按钮「已关闭」+ toast + 桥接读回 false/persisted=true；再点按恢复「已开启」+ 桥接读回 true/persisted=true。模型菜单/接口回归正常，DSH 稳定无新崩溃。最终 kiosk `ad4377fb…`（297,366,763 B，设备已装）。
- **边界**：只验证开关读写与恢复，不含实际运行多代理团队任务；未确认持久化仅 mock 故障注入。只有实时根会话可切换，F300 自建纯语音会话仍非 live 目标。

## R159 已实现：上下文占用与手动压缩（2026-12-26，goal round 2）

- **桥接**：`GET /shengtan/context` 读 DSH tokenMeter 压力/窗口/当前 surface/节点数；`POST /shengtan/compact` 通过 `agentPresets.serviceFor(agent,'compaction').compactNow(agent, signal)` 调 preset 作用域内的官方引擎（host 根与 agent.ctx 直接取不到，已用真实主机确认）。返回前后快照、`shadowedTokenCount/shadowedMessages/elapsedMs`，不回传摘要正文；no-op、10 分钟超时/断开取消、busy/cancelled/changed/summary/persistence 等错误如实映射。`bridge-unit` 34/34。
- **F300**：设置 → **DSH 助手 → 上下文压缩**显示实时占用（实测 47.8 万 / 100 万 tokens、47.8%、707 节点）；「压缩」按钮只打开声谈自绘 toast 菜单「上下文 · 已用 47.8%」→「立即压缩上下文（橙色确认）/刷新状态/关闭」。真正压缩时显示等待秒数与「压缩中…」，完成 TeToast 展示官方统计与耗时；no-op/失败/离线分别提示。`DshContextControlTest` 4 项；全量 JVM 67 suites/327 tests；gate 43/43。
- **可靠性加固**：真机 refresh 曾遇到陈旧控制连接 `unexpected end of stream`；短幂等 controlClient 开启连接失败重试，长压缩 POST 独立客户端不自动重试，网络文案去除内部 URL。最终构建连续两次刷新成功。
- **验证边界**：真实只读占用、F300 菜单、两次刷新、恢复主界面已验证；**没有在用户活跃的 47.8 万 tokens 会话上实际执行模型压缩**。真实成功/前后缩减/错误恢复由 mock 覆盖，真实压缩待用户点按确认。最终 kiosk `51a1ca16…`（297,383,147 B，设备已装）。

## R160 已落地：DSH 权限预设设置（2026-12-26，goal round 3）

- **桥接**：`GET /shengtan/permissions?sessionId=…` 读 `permissionPresets.catalog/current` 并附每项 sandbox/approval；`POST /shengtan/permission {sessionId,preset}` 仅对实时会话调官方 `setPreset`，每次重读 `current()`：成功才报成功，同预设不重复写入，写入前失败与「异常但读回已生效」分别带实际状态报告。不改全局默认。`bridge-unit` 36/36。
- **F300**：设置 → **DSH 助手 → 权限设置**显示当前预设与策略（`danger-full-access` 高风险用危险色）。「调整」→ 声谈自绘 toast 菜单（只读模式 / 工作区可写 / 完全访问高风险，带中文策略小字）→ 选择后声谈自绘 `TeDialog` 二次确认（旧→新、风险、仅当前实时会话生效；切到完全访问为危险色样式）→ TeToast + 行/宿主实际状态。取消不写入，无输入法/系统控件/语音指令。`DshPermissionControlTest` 3 项；全量 JVM 68 suites/330 tests；gate 43/43。
- **真机真实往返**：原始绑定实时会话为 high-risk `danger-full-access / never`。F300 打开菜单选中只读 → 确认框取消 → 宿主仍原值；再确认 → 行「只读模式 · 敏感操作需审批」、toast、桥接读回 `read-only / read-only / ask` → 菜单当前标记移动 → 点回完全访问 → 危险确认框 → 行与桥接恢复原始 `danger-full-access / never`。其他 DSH 控件回归正常，DSH 稳定无新崩溃。最终 kiosk `cf4242e1…`（297,383,147 B，设备已装）。
- **边界**：本轮完成权限预设选择；交互式工具审批卡片/允许-拒绝按钮仍未实现，F300 普通语音回合 `allowHostTools=false` 不触发主机工具调用。`auto/custom` 仅 JVM 展示测试，真实目录只有 3 项常规预设。

## R161 已落地：主机图片附件浏览 → 校验保存 → 本机清理闭环（2026-12-26，goal round 4）

- **桥接**：`GET /shengtan/attachments` 只读列 `~/.dsh/attachments/v1/objects/<2hex>/<64hex>` 原始内容寻址对象（类型、可解析尺寸、字节数、修改时间；不返回主机路径；排序/分页/上限）。`GET /shengtan/attachments/{id}` Bearer 精确 64hex 下载原始字节（≤32 MiB，安全 Content-Type/attachment/nosniff）。真实主机 97 对象/14,365,963 B（95 PNG、1 JPEG、1 WebP）；下载探针 SHA-256 等于内容 ID。主机附件永不从 F300 删除或改写。`bridge-unit` 38/38。
- **F300**：`DshAttachment.kt` + 4 项 JVM 测试；`OpenAiClient.fetchHostAttachments/downloadHostAttachment`（下载摘要必须等于内容 ID，否则不保存）；`StorageManager.saveAttachmentBytes`（再校验摘要、私有目录确定性文件名、.part+fsync+原子发布、幂等）。存储管理显示最近 8 个真实主机图片对象（如「图片 1 · PNG 图片 / 480×800 · 137.7 KB · 12-18 19:25 / SHA-256 fe90…」）与 48dp「保存」。仅点按下载；成功后 TeToast，行变不可点击/不可聚焦「已保存」，本地分类即时更新；「会话附件 → 清理」二次确认只清本机副本，行恢复可保存。全量 JVM 69 suites/334 tests；gate 43/43。
- **真机闭环**：保存第 1 个对象 141,033 B → 本机会话附件 137.7 KB/1 文件；升级安装副本仍保留。最终构建保存第 2 个对象 → 本机会话附件 **241.0 KB · 2 个文件**、总占用 **288.0 KB**、可清理 **241.0 KB**；TeToast 报出 `dsh-78a6b6dd4c4b.png（103.3 KB）`。清理确认后回 **47.0 KB / 0 B 可清理 / 会话附件 0 B · 0 文件**，受保护分类不变；主机仍 **97 对象 / 14,365,963 B**，DSH 稳定。发现并修复首版「已保存」仍 accessibility-clickable 的缺陷，最终 kiosk `491e76c5…`（297,399,531 B，设备已装）。
- **边界**：本轮覆盖主机原始图片对象的列表/按需保存/本机清理；**未做**聊天消息内附件卡片、原始文件名、通用文件引用（`file-objects/files`）、图片预览/分享及语音播报附件。未知类型仅按 `.bin` 原样保存，不执行。

## R162 已落地：DSH 附件声谈内预览（2026-12-26，goal round 5）

- **F300**：新增 `TeImagePreview.kt`：`AttachmentImageDecoder` 先读尺寸再按 2 的幂降采样（最大边 ≤1600px，损坏/不支持返回 null）；`TeImagePreview` 为声谈自绘深色 dock 预览框（`声谈 // 附件预览`、标题、尺寸/大小/时间/来源、ImageView、等比适配说明、48dp 橙色关闭），BACK/点外/关闭退出，无外部查看器/chooser。存储管理主机附件行的图片信息区成为预览入口（`SHA-256 … · 点按预览`、48dp+ 目标）；未保存对象仅以已验证下载到内存预览、不自动落盘；已保存对象直接读 F300 私有副本。`previewBusyId` 与保存/清理/刷新互斥，onDestroy 关闭预览框，错误只 TeToast。
- **真机验证**：未保存的图片 2 预览节点显示「主机对象 · 仅预览，未保存到本机」，ImageView `[32,183][448,679]`；截图预览区 RGB 标准差约109/105/103、986种采样颜色，确认真实解码图片显示。关闭后仍显示「保存」可点、本机未落盘。保存图片 2 后预览显示副标题结尾「本机副本」，ImageView `[32,174][448,670]`，截图采样约1027色、标准差约109/105/103；BACK 关闭预览后停留存储管理页。清理该本机副本释放103.3KB/1文件，本机回47.0KB/0文件；主机保持97对象/14,365,963B，DSH稳定。
- **验证/产物**：桥接未改38/38；全量 JVM fresh 69 suites/334 tests；gate 43/43；Gradle 3m42s；最终 kiosk `d5933961…`（297,399,531B，设备已装）。
- **边界**：只做屏内等比预览；无缩放/平移/旋转/分享/外部打开/保存相册/文本或PDF预览；GIF 按静态首帧解码，真机仅实测 PNG。仍无会话气泡附件卡/通用文件引用。

## R163 已落地：DSH 按实时会话选择模型（2026-12-26，goal round 6）

- **与全局解耦**：R157 全局默认继续服务之后新建的回合；R163 新增 `GET/POST /shengtan/session-model`，使用 DSH 官方 `agent.model.current()/select()` 仅作用于一个精确实时 Agent/Session。POST 校验实时目录与推理档位；完整选择相同直接 `changed:false` 无写入；否则 `select` 后独立读回，只有精确等于目标才成功；`select` 抛错→500 `session_model_switch_failed`，读回不符→503 `session_model_unconfirmed`，两者带实际状态且日志仅安全码。不调用全局 `saveSelection`、不改配置、不直接改日志。`bridge-unit` 新增1项→**39/39**。
- **F300**：`DshSessionModelControl.kt` + 3项测试，`OpenAiClient.fetchSessionModel/switchSessionModel`；全量 JVM **70 suites / 337 tests**。设置→DSH助手在全局「模型选择」下新增「当前会话模型」行；点按打开声谈自绘 TeMenu，标题显示会话当前模型、副标题显示全局默认，选项分别标「当前会话」「全局默认」；多档推理模型进入仅会话的强度子菜单；读中/切中/离线/重试/错误实际状态/onDestroy票据完整，无输入法/系统控件/TTS。
- **真实 F300 往返**：初始会话与全局均 eyuai。点选 tokvault.stream 后会话行=「当前会话：tokvault.stream / DeepSeek-V4.1-Flash-1214 · 仅影响该会话后续步骤」，全局行仍 eyuai；桥接 session=tokvault，global=eyuai；重开菜单 tokvault 仅标「当前会话」、eyuai 仅标「全局默认」。选回 eyuai 后会话行/桥接 session 恢复 eyuai，TeToast 明确「全局默认模型未改变」，桥接 global 仍 eyuai。权限仍完全访问高风险（未动）、团队开启、健康200、pid稳定无新崩溃；最终 MainActivity t175/LOCKED/100%。
- **边界/产物**：仅绑定实时桌面会话；离线持久化会话不可用，F300 自建纯语音会话仍按全局默认创建回合（非长期 live 句柄）。真实模型无推理档位，强度子菜单及错误状态只由 JVM/mock 单测覆盖；没有强制旧桌面会话发起新的推理请求，下一步生效依据官方语义+读回。两次官方 `select` 在旧 live 会话追加 `model/selection` 记录，原始有效选择已恢复。桥接39/39、JVM70/337、gate43/43、Gradle 2m14s；最终 kiosk `fd62fd46…`（297,415,915 B，设备已装 base SHA 一致）。

## R164 已落地：附件预览缩放、拖动、旋转、还原（2026-12-26，goal round 7）

- **实现**：`TeImageTransform.kt` 纯有界状态（1–6倍，×1.25/÷1.25步进，非正/非有限因子忽略，旋转顺时针90°并清偏移，单指拖动仅在溢出时可，双击2.5倍/1倍切换，还原清零）+ `TeImageTransformTest` 4项。`TeZoomImageView`（`ScaleType.MATRIX`）显式位图中心旋转→当前适配比例×缩放→居中+偏移，偏移钳制在溢出范围一半；`ScaleGestureDetector` 双指、`GestureDetector` 双击/单指拖动。`TeImagePreview` 图高调整440px，实时状态「缩放 N% · 旋转 D°」与小字手势提示，四枚48dp声谈按钮「缩小 / 放大 / 旋转 / 还原」，边界时禁用变暗；仍应用私有，无外部分享/查看器/相册导出，关于文案更新。
- **F300 真机像素验证（未保存主机 PNG 图片1，480×800）**：初始100%/0°缩小还原disabled→放大125%缩小还原enabled，截图预览区相对初始平均绝对RGB差约25/25/25、40.3%像素变化>8→125%下单指拖动，平均差约30/30/30、36.2%像素变化→旋转，状态125%/90°，平均差约45/44/44、61.9%像素变化→还原，状态100%/0°、缩小还原复禁，整帧截图与初始完全一致（0像素变化）。关闭后预览节点清零；本机会话附件仍0B/0文件、总47.0KB，主机仍97对象/14,365,963B；DSH稳定无新崩溃，最终MainActivity t178/LOCKED/100%，更新检查最新38。
- **验证/产物**：桥接未改39/39，全量JVM fresh 71 suites/341 tests，gate43/43，Gradle2m9s；最终kiosk `2434e605…`（297,415,915B，设备已装base SHA一致）。
- **边界**：真机确认的是按钮和单指拖动；双指缩放/双击手势探测器路径未在真机独立注入，仅纯状态单测与代码覆盖。真机仍PNG；无GIF动画/EXIF方向处理/裁剪/滤镜/文本PDF预览；仍无分享/外部打开/保存相册/聊天气泡附件卡/通用文件引用。本轮是附件体验打磨，**不是审批或消息编辑删除**。

## R165 已落地：主机会话记录只读查看（2026-12-26，goal round 8）

- **定位**：只读历史查看，为未来消息操作打基础；**没有实现编辑、删除、撤回、重试或分支**。不做审批拦截。
- **桥接**：既有 `GET /shengtan/sessions/{id}/messages` 仅补 `total` / `returned` 元数据（仍Bearer、仅附着工作区、最近40条净化 user/assistant 文本、每条≤4000字、不含系统/思考/工具/attempt）。真实绑定会话 c97…：total448、returned40、truncated=true、user21/assistant19、最长4000字、合计42,804字符。unit39/39（大夹具returned40/total45；完整4/4）；热重载 `# reload-r45`。
- **F300**：`DshTranscript.kt`实际导出 `HostTranscript/HostTranscriptMessage/HostTranscriptJson/HostTranscriptFormat`（避开既有工作区转录类），`HostTranscriptTest`4项；`OpenAiClient.fetchHostTranscript` Bearer GET返回类型化结果，正文不记录、不写盘。设置→DSH助手第六行「主机会话记录」→查看打开 `TeTranscriptActivity`（AndroidManifest exported=false）。声谈自绘顶栏返回/刷新、加载/成功/错误重试、只读标题/摘要、角色与时间纯文本卡片（用户橙、DSH青）、自动到最新、底部截断说明。仅返回设置/刷新可点击；消息无编辑/删除/复制/导出按钮，无输入法/TTS，正文只在内存。
- **真机与缺陷修复**：首个 R165构建忘记声明新 Activity，点击查看抛 ActivityNotFoundException；补上非导出 Manifest 声明后重建并重装，旧产物作废。最终修正版TeTranscriptActivity t183：真实读取约6秒后自动底部显示一个长度3454字符的纯文本正文节点和页脚「仅显示最近40条；更早的408条未加载。」；上滑见可见「你 · 主机消息」角色标签1、时间节点1、正文节点长度2306/580；点击项始终只有返回设置/刷新，编辑/删除/重试消息控件0。点刷新立即出现读取中说明，6秒后完成回到底部与页脚。BACK→设置→MainActivity t183，LOCKED/100%，health200，DSH稳定，附件库97对象不变，更新检查最新38。
- **验证/产物**：全量JVM fresh 72 suites/345 tests/0 failed；bridge39/39；gate43/43；修正后增量Gradle45s（之前2m17s为旧错误产物）。最终 kiosk `aabcb3c3a04f2a229c606b398a381cc750d46ab4afe3c79879996afa4734bfdb`（297,432,339B，installed05:48:37，实拉base SHA一致）；release `52b67068…`、standalone `3bae30c9…`（297,432,323B）；debug主树增量 `96cbae1e…`（448,540,541B，待归一）。
- **隐私/边界**：原始终端记录属用户私有；证据索引只记角色/长度/计数，不写正文或主机标题内容；私密截图仅留本机ignored目录。仅最近40条纯文本窗口，旧408条未加载；无搜索/分页/导出/Markdown/转录内附件、无编辑删除/撤回重发。审批、长期 live 句柄、R149真PTT、真实模型压缩、正式发布Go/No-Go仍待。

## R166 已落地：主机会话记录按需分页加载更早消息（2026-12-26，goal round 9）

- **范围**：继续只读历史基础，没有编辑/删除/审批。R165初始仍最新40；R166允许用户点按逐页向前加载，最终可走到最早。
- **桥接**：现有Bearer GET转录增可选`before`（净化列表排他结束索引，缺省total、钳制0..total）与`limit`（1..40，默认40）；返回`start,end,hasOlder,hasNewer`，默认无参数仍最近40。unit39/39：45条夹具before45/25/5三次各≤20无重叠拼装45条有序，before999/limit999钳制最大40，before0空最旧页，默认不变；真实主机元数据默认408..448，before408→368..408，before368→328..368，total448连续；热重载`# reload-r46`。
- **F300模型/UI**：HostTranscript扩页边界（兼容回退）、摘要按start计未加载、页脚渐进/全部。HostTranscriptTest5项（旧页摘要、合并、全加载、带鉴权`?before=408&limit=40`客户端）；全量JVM fresh **72 suites/346 tests**。TeTranscriptActivity顶部与底部各有48dp声谈动作「加载更早消息（还有N条）」；正在加载时文字/禁用/刷新互斥；成功前置旧页并补偿scrollY保持底部阅读位置，失败TeToast保留原列表。首版仅顶部动作在真机自动到底后不好触达，补底部动作后重建。
- **真机**：最终版kiosk `289ba37a…`，installed06:18:11/base SHA一致。真实主机t189：初始页脚「已加载最近40条消息；更早的408条未加载。」按钮还有408 bounds[22,704][458,765]，尾部可见正文节点len3454。点按即时显示「正在加载更早消息…」disabled、刷新禁用、尾部节点仍3454；约7秒后页脚「已加载最近80条消息；更早的368条未加载。」按钮还有368可点、同位置尾部正文仍3454→前置成功且底部锚定。私密内容不入报告；仅真机第一旧页，全部加载/空最旧页由模型/桥接夹具覆盖。
- **产物**：最终Gradle2m41s、bridge39/39、gate43/43；kiosk `289ba37a…`297,432,339B；release `a1a285b4…`、standalone `46fcc0b8…`297,432,323B；debug `24d13c44…`448,561,621B待归一。示例canonical`bbfeea64…`、演示`b50b4476…`，源HTTP200/APK SHA一致，临时私钥删除，F300最新38。
- **边界**：只读最近消息可按需分页，仍无搜索/筛选/跳顶/导出/复制/Markdown/转录附件；无编辑删除撤回重试、无审批拦截。全部448条需多次点按/等待，未做后台预取或落盘缓存。

## R167 已落地：主机会话记录按角色只读筛选（2026-12-26，goal round 10）

- **定位**：只读历史的点按范围筛选，和 R166 加载更早组合；没有关键词搜索、编辑、删除或审批。
- **桥接**：现有Bearer GET转录增可选`role=user|assistant`（省略=全部，其他→400 invalid_role），在净化后的user/assistant文字全集上先过滤角色，再算total/start/end/older并分页，响应`filter`。unit39/39：第一夹具assistant只返旧回答/第二答total2、user只返两个用户问题；45条全user夹具role=user&before=45&limit=20仍total45窗口25..45，assistant total0空结果hasOlder/newer false，非法role400。真实主机更新后只读元数据：all total448/start408..448；user total276/start236..276仅role user；assistant total172/start132..172仅role assistant，276+172=448。热重载`# reload-r47`。
- **F300**：HostTranscript增filter白名单解析、filterLabel中文范围；OpenAiClient role可选参数；HostTranscriptTest5项补标签/响应/fourth MockWebServer `?role=assistant`；全量JVM fresh **72 suites/346 tests**。TeTranscriptActivity在滚区外顶栏下固定三枚46dp声谈按钮「全部消息 / 只看我 / 只看 DSH」，选中橙底、未选描边；加载/加载旧页时三按钮和刷新全部禁用；切换不同范围重新请求最新页，摘要前缀/空态/页脚/旧页都按范围；加载更早沿用role并保留filter与底部锚定。无输入法/自由文本/系统控件/TTS，正文仅内存。
- **真机**：最终kiosk`adb8db64…` installed06:42:41/base SHA一致，TeTranscriptActivity t192。初始全部footer最近40/更早408、按钮408、尾部正文长度3454。点只看DSH：即时三filter与刷新disabled+读取中文案；约7秒后footer最近40/更早132、按钮132、尾部正文3454→匹配assistant total172。点只看我：约7秒后footer最近40/更早236、按钮236、正文变892→匹配user total276。保持只看我再点加载更早：7秒后最近80/更早196、按钮196、同位置正文仍892→筛选与分页组合/锚定成立。回全部消息：7秒后最近40/更早408、尾部3454。BACK→设置→MainActivity t192，LOCKED/100%，health200，附件库97对象不变，DSH稳定，更新最新38。
- **验证/产物**：Gradle `BUILD SUCCESSFUL in 1m 56s`、bridge39/39、gate43/43。kiosk `adb8db64fb2dc32cce8982f0c3f07c9c3e32226c3cf64ad6be0cd9b9f0ae8482`（297,432,339B）；release `b341e684…`、standalone `b62ff4ea…`（297,432,323B）；debug主树增量 `d33b28a3…`（448,563,920B待归一）。示例canonical`89a99376…`、演示`b13348a2…`，源HTTP200/APK SHA一致，临时私钥已删除。
- **隐私/边界**：证据索引只记按钮/页脚/长度，不含转录或标题正文；原始XML临时计数后删除，私密截图ignored。只读角色筛选不能搜索关键词/日期；仍无导出/复制/Markdown/转录附件/消息编辑删除撤回重试/审批应答。全部加载及assistant旧页未在真机走到，由桥接/模型测试覆盖。

## R168 已落地：主机会话记录一键连续加载全部更早消息（2026-12-26，goal round 11）

- **定位**：仍是只读历史的内存分页增强，真机已从最近40成功加载到全部448条。没有编辑、删除、撤回、重试或审批；也不持久缓存。
- **合并校验**：`HostTranscriptFormat.prependOlder(current,older)` 仅接受 OK、非空、older.start<current.start、older.end==current.start严格相邻、returned==size==end-start、相同total/sessionId/filter的旧页；间隙/重叠/空/不一致返回null保留原列表。`HostTranscriptTest` 增第6项（共72 suites/347 tests）：448合成消息从最新40循环前置11页（10×40+末8）达到start0/returned448、m0..m447唯一有序、hasOlder/truncated=false、summary/footer已全部；拒绝间隙/同索引/不同filter/total/空/非OK。
- **F300 UI**：保留顶部/底部单页「加载更早消息（还有N条）」；底部新增独立48dp青色描边动作「连续加载全部（还有N条）」。显式点按后后台按同role顺序取 before=当前start&limit40，成功一页即用「正在连续加载… loaded/total（更早remaining条）」进度更新现有禁用按钮；只有全部结束/失败才一次性提交已校验的连续列表并渲染，补偿高度差保持底部位置。全部完成隐藏加载按钮/footer「已加载全部N条消息。」/TeToast；中途错误保留连续前缀并提示。BACK/onDestroy在每页前检查票据停止且内存丢弃；32页保护。无落盘/编辑删除导出/TTS。
- **真机完整全量**：最终kiosk `8dfbf5f4…` installed07:04:00/base SHA一致，t195。初始footer最近40/更早408，单页按钮[22,636][458,697]与连续按钮[22,704][458,765]均可点，尾正文3454。只点一次连续按钮：t4s「正在连续加载更早消息…」→80/448→120→160→200→240→280→320→360→400→440→t97s footer「已加载全部448条消息。」约100秒经USB回环完成11旧页，无中断错误崩溃。最终只有footer[22,733][458,765]，加载按钮消失，可点击仅返回/刷新/三筛选，尾正文仍3454。BACK→设置→MainActivity t195/LOCKED/100%，health200，附件97对象，DSH稳定，更新最新38。
- **验证/产物**：全量JVM fresh72 suites/347 tests/0 failed；桥接未改39/39，gate43/43；Gradle1m55s。kiosk `8dfbf5f4eb819ddf22a31b61e8a77b55fb23ca098187ebe915bfa5535f7b8ce4`（297,432,339B）；release `00dda527…`、standalone `1b7bcfef…`（297,432,323B）；debug主树增量 `fd3b90c4…`（448,566,231B待归一）。示例canonical`7683fd7b…`、演示`980348af…`；源200/APK SHA一致，临时私钥删除。
- **隐私/边界**：证据仅进度/页脚/控件/长度，无正文标题；原XML删除，私密截图ignored。真机全量只测默认全部范围；角色范围内连续加载/中途失败取消共用同一校验和代码路径、由模型与代码覆盖，未分别真机跑到。仍只读纯文本，无消息编辑/删除/撤回/重试、审批应答、关键词/日期搜索、导出复制、Markdown/附件。

## R169 已落地：主机会话记录固定底部导航（2026-12-26，goal round 12）

- **定位**：补齐R168加载后阅读路径的UX收尾，**不是审批或消息编辑/删除**。加载越多旧页越需一触到最早或回最新，不能只靠手势反复上滑。
- **实现**：`TeTranscriptActivity`根布局ScrollView外底部新增固定声谈自绘两枚等宽46dp按钮「跳到最早已加载」「回到最新消息」，分别fullScroll UP/DOWN，无网络请求/数据修改/持久缓存。`syncBottomNav(busy)`在loading或loadingOlder时与筛选/刷新一起禁用两键，空闲恢复。无输入法/TTS/外部控件；正文纯文本只读仅内存。
- **真机F300**：最终kiosk`8c0df323…` installed09:03:52/base SHA一致，t198。初次读取中导航两键disabled。加载40条底部footer最近40/更早408、单页[22,559][458,620]/连续[22,627][458,688]/两导航[22,730][236,788]与[243,730][458,788]全部enabled，尾正文3454。点左「跳到最早已加载」→header可见、顶部加载还有408 enabled、可见角色用户2助手1/时间节点3、正文长度22/75/4000。顶部点单页加载一页：7s仍加载中两导航disabled；再3s完成，因顶部锚定旧顶内容下移、新前置580正文在其上，视口可见正文580/22/75/4000。再点左→header可见、顶部单页还有368 enabled、可见仅用户角色1/时间1/正文580（新最早）。点右「回到最新消息」→footer最近80/更早368、单页/连续均还有368 enabled、尾正文3454。BACK→设置→MainActivity t198/LOCKED/100%、health200、主机附件97对象不变、DSH稳定，更新最新38。
- **验证/产物**：全量JVM fresh72 suites/347 tests/0 failed（导航是Android ScrollView fullScroll，真机层级验证，无新增纯JVM用例）；桥接未改39/39（流水线刷新时间戳）；gate43/43；Gradle1m55s。kiosk `8c0df323078d1c0aed0bee3994d5a86e16102da1beab24bed6d693f0cc240bad`（297,432,339B）；release `98c85c03…`、standalone `bde7e2ae…`（297,432,323B）；debug主树增量 `3a06f46c…`（448,567,690B待归一）。示例canonical`15195218…`、演示`aa25533b…`；源200/APK SHA一致，私钥删除。
- **隐私/边界**：证据只记按钮/页脚/header可见性/角色标签数量/时间样节点数/正文长度，无正文或标题；原XML删除，私密截图ignored。导航只到已加载范围最早，不自动取旧页；真机导航验证40与80条，R168已验证全量448连续加载，本轮未在全量后重复导航组合。仍只读纯文本，无消息编辑删除撤回重试/审批/搜索导出/Markdown/转录附件。

## R170 已落地：连续加载可中途停止并保留已校验进度（2026-12-26，goal round 13）

- **定位**：只读历史加载的生产级中断控制，不是停止主机DSH查询，也不是消息写操作/审批。R168连续加载期间原先全禁用，现在可点停止而不离开页面。
- **实现**：TeTranscriptActivity每轮 `@Volatile cancelContinuousOlder=false`。自动加载时底部连续按钮橙色填充可点「停止连续加载（已加载X/总）」；点按requestStopContinuousOlder置取消标志、按钮变「正在停止连续加载…」禁用、更新无障碍描述并TeToast「正在停止连续加载；已完成校验的页会保留。」。worker循环条件加!cancel；已在途的一页返回后经R168严格校验仍纳入前缀（pages++），停止后不再发下一页；进度帖在取消后不再覆盖停止态。最终handler重置cancel/loading/auto，提交mergedState一次，恢复普通操作和底部锚定；通知优先级失败→全部加载→用户停止保留N条更早M→页数保护。只读内存无落盘。
- **真机F300**：最终kiosk`3411ae79…` installed09:26:55/base SHA一致，t201。初始40条footer最近40/更早408、单页[22,559][458,620]/连续[22,627][458,688]/导航enabled，尾正文3454。点连续开始(240,657)一次：t4s观察停止按钮已加载40/448；t8s观察进度80/448（更早368）+停止按钮80/448。t8点停止(240,657)（下一页已在途）立即dump：旧footer40/408仍显示；主进度80禁用；橙色按钮变「正在停止连续加载…」禁用；导航两键disabled；捕获TeToast [124,638][404,656]「正在停止连续加载；已完成校验的页会保留。」；尾正文3454仍可见。在途页返回后最终：footer「已加载最近120条消息；更早的328条未加载。」；单页「还有328条」/连续「还有328条」恢复enabled；筛选/刷新/两导航恢复enabled；可点击项完整恢复；尾正文3454。说明显示80时停止仍保留在途有效页至120，之后不再请求；不回滚已提交页。最终完成Toast未在稍后dump捕获（停止中Toast已捕获）。BACK→设置→MainActivity t201/LOCKED/100%，health200，host附件97对象不变，DSH稳定，更新最新38。
- **验证/产物**：全量JVM fresh72 suites/347 tests/0 failed（Validator6项通过；停止线程/Toast为真机验证，无新增纯JVM用例）；桥接未改39/39（流水线刷新时间戳）；gate43/43；Gradle1m50s。kiosk `3411ae79b7c57faf60a8dbebd52dd83ba8ba6034013732c49f3a3218c0967af1`（297,432,339B）；release `3e7e0eb8…`、standalone `973f0aa4…`（297,432,323B）；debug主树增量 `13e8c03d…`（448,568,238B待归一）。示例canonical`1048d477…`、演示`261dbfc3…`；源200/APK SHA一致，临时私钥删除。
- **隐私/边界**：证据只记控件/toast/footer/长度，无正文标题；XML临时后删除，私密截图ignored。停止是协作式：不立即中止已发HTTP，可能多保留一页（实测80→120）；真机只验证一次40→80显示→停止→120；未反复启停/最后页/零页。仍只读纯文本，无消息编辑删除撤回重试/审批/搜索导出/Markdown/附件/持久缓存。

## R171 已落地：主机会话记录单条正文显式点按复制（2026-12-26，goal round 14）

- **定位/隐私**：只读历史中用户明确选择一条消息后，把它原始正文送到F300系统剪贴板，便于用户自行粘贴使用。剪贴板属应用外共享，其他应用/系统粘贴可能可见、可能保留到覆盖或清空，由用户负责。不是自动外传/记录，不是编辑/删除/审批，也不是批量导出。
- **实现**：`HostTranscriptFormat.copyConfirmation(message)` 仅输出角色+字符数反馈不含正文，HostTranscriptTest现有测试新增断言确认正文不出现（仍72 suites/347 tests）。`TeTranscriptActivity`消息卡可点击；空闲点按弹声谈自绘`TeMenu`：眉题声谈//指令菜单，标题「消息操作 · DSH 回复」或「消息操作 · 用户消息」，副标题「只读正文 N 字符 · 仅点按后复制，不含角色、时间或其他消息」，选项「复制这条DSH 回复正文」+隐私小字「写入系统剪贴板；其他应用粘贴时可能可见，请留意隐私」，以及「关闭 / 不写入剪贴板」。加载/分页期间不弹并TeToast提示。只有选择复制才`ClipboardManager.setPrimaryClip(ClipData.newPlainText("声谈主机会话消息", message.text))`，正常返回才TeToast角色与字符数，异常友好失败。不读/粘贴/清空剪贴板，不记录/落盘正文，无IME/系统对话框/TTS。
- **真机F300**：最终kiosk`4cc41333…` installed09:47:51/base SHA一致，t204。加载后可见消息卡父[22,148][458,517] clickable、正文长度3454。点卡(240,350)出现自绘菜单（标题消息操作·DSH回复；副标题只读正文3454字符；复制选项父[100,334][448,395]含标签与隐私警告；关闭[100,402][448,463]不写）。点复制(260,360)→菜单关闭；立即UI dump捕获自绘TeToast[126,638][401,656]「已复制DSH 回复正文（3454 字符）到剪贴板」，无失败反馈。慢轮询曾错过瞬时toast，第二次250ms内捕获。BACK→设置→MainActivity t204/LOCKED/100%，health200，host附件97对象不变，DSH稳定，更新最新38。
- **验证边界**：app成功反馈证明`setPrimaryClip`正常返回；adb shell `cmd clipboard get`在此F300返回“No shell command implementation.”，`service call clipboard`以uid2000仅得包属主诊断，**未从shell独立读回并比对剪贴板字节**，不夸称外部内容校验。真机只点助手消息卡；用户消息文案纯单测覆盖、同复制路径，未单独真机点按。无剪贴板清理按钮；无批量复制/导出/搜索、编辑删除撤回重试/审批、Markdown/附件。
- **验证/产物**：全量JVM fresh72 suites/347 tests/0 failed；桥接未改39/39（刷新时间戳）；gate43/43；Gradle1m59s。kiosk`4cc4133365113e91b53060783b0dfcf181b84e7c38fa8989f44cbe36fe7da315`（297,432,339B）；release`8e0199c2…`、standalone`27a65809…`（297,432,323B）；debug主树增量`5592e73a…`（448,585,880B待归一）。示例canonical`fb61a8a1…`、演示`d9e84729…`；源200/APK SHA一致，临时私钥删除。证据只记标签/长度，私密截图ignored。

## R172 已落地：F300 真机交互式工具审批（2026-12-26，用户授权使用当前绑定会话）

R172 让 F300 真正处理 DSH 交互式工具审批；桥接不抢瀑布 answerer，而以 owner peer 接入官方 typertGateway `$events` 共享通道。桌面与 F300 都是客户端，官方网关首个 `$events/result` 结算并广播 cancel，其他端撤卡；事件以唯一 eventId 标识，提交只一次、非 pending 或不确定不自动重试。F300 设置新增「工具审批」：仅读取当前绑定会话待办，展示工具名/理由；「允许一次」必须二次确认，「拒绝」也确认。真实 F300 t207：账号当前会话出现真实 pwsh 越界写审批，F300 显示「待处理1项」→自绘菜单→确认「允许一次工具调用？」→点允许→TeToast「已提交『允许一次』，由 DSH 网关结算；其他客户端将自动收卡。」，待办归零，主机实际生成探针文件并完成回合；随后恢复 danger-full-access、删除探针文件/临时测试入口。桥接单测 **40/40**（新增真实 fanout 模型：session隔离、一次提交同peer、迟到409、桌面已答不冒领），全量 JVM fresh **73 suites/350 tests**（新增审批模型/文案/MockWebServer3项），gate仍43/43，最终kiosk `97a65dbd…`（297,448,723B）已安装base SHA一致。边界：真实设备只点允许一次；拒绝/并发桌面点击/超时/不确定结果由 mock/代码路径覆盖；审批帧只有工具名/callId/reason无完整参数，不能当完整风险审阅；消息编辑删除/搜索等仍未实现。


## 下一批：DSH 完整体验设计（语音优先）

### 1. 消息排队 / 编辑 / 删除 / 立即插话
- **队列**：App 侧 `pendingQueue`（每会话）显示为 dock 上方可横滑的声谈小卡；PTT 说话时若正在生成，默认进入队列并提示「已排队，第 N 条；说『插话』可立即打断」；当前回合完成自动发送下一条（bridge 串行）。
- **立即插话**：语音指令「插话：…」/按住 PTT 时点「立即插话」→ App 调 bridge `cancel` 当前 turn（已有 `aiClient.cancel`）→ 把插话作为新 user message 发送；界面标注「已打断上一轮」。
- **编辑/删除**：DSH session log append-only；对最后一条用户消息提供「修改上一条」「删除上一条」语音/tap 操作。实现优先用 DSH 的会话命令/重写 API（需查 `commands`/session service；不可直接改 zstd 文件）。安全做法：编辑=撤回最后一条用户消息并以其新文本重新发送（bridge 验证 target turn）；删除=本地隐藏并从上下文剔除需 DSH 支持；若 DSH 不提供删除，则至少提供「撤销上一条并重发」并明确说明。历史消息长按给「复制/朗读/删除本地显示」。
- 验收：排队、插话、编辑、删除各一条 bridge 单测 + F300 真机按钮/语音路径。

### 2. 模型选择（已落地 R157，以下为原始设计，保留追溯）
- bridge `GET /shengtan/models`（列出 `ctx.agentDefaultModel`/可用路由及当前选择）与 `POST /shengtan/model`（切换当前会话或默认模型，调用 `ctx.agentDefaultModel.saveSelection` 或 agent 选项）。
- F300：主界面/设置内「模型」面板，显示当前 `provider/model`；语音「换模型，DeepSeek…」或大按钮列表；切换后语音确认并显示在目标条/状态区；不可用时明示原因。

### 3. 权限设置与审批（权限预设选择已落地 R160；交互式审批卡片仍待实现，以下为原始设计保留追溯）
- 桥接暴露 DSH permission/approval 预设（读取 `ctx.permission` 等服务的当前模式与可选项）；F300 用「权限」声音面板/设置页切换（如 只读/标准/自动），敏感操作仍需语音二次确认（「确认允许」）。
- 工具审批请求若出现在 F300 回合，进度气泡显示「等待确认：…」+ 大按钮「允许 / 拒绝」；语音「允许」「拒绝」映射；超时拒绝。需确认 DSH approval service 接口与安全策略；默认沿用最小权限。

### 4. 智能团队协作开关（已落地 R158，以下为原始设计，保留追溯）
- 先探测 DSH 的团队/协作能力对应服务与配置（`agentPresets`、协作插件/开关）；bridge 提供 `GET/POST /shengtan/team` 读取/切换当前会话的开关；F300 提供语音「开启智能团队协作」「关闭智能团队协作」与设置里的大开关，状态持久并显示；若当前 DSH 版本无该能力则明确显示「当前 DSH 未启用团队协作」。

### 5. 压缩上下文（已实现 R159，实际压缩执行待用户现场确认；以下为原始设计，保留追溯）
- 调用 DSH compaction 服务/命令（需探测 `compaction` 相关 service/command），提供 bridge `POST /shengtan/compact`；F300 语音「压缩上下文」或设置按钮；显示压缩前/后 token 或事件数、结果与耗时；失败不破坏会话。压缩期间进度条显示「正在压缩上下文…」。

### 6. 附件处理（DSH 发附件；R161 已落地主机图片对象浏览/校验保存/本机清理，R162 已落地声谈内等比预览；聊天卡片/通用文件/缩放分享仍待实现，以下为原始设计保留追溯）
- DSH 消息带图片/文件附件时：bridge 的 transcript/events 返回附件元数据（名、类型、大小、会话 id、消息 id）；F300 **不要求输入法**：消息气泡显示附件卡（文件名/大小/类型图标），TTS 只播报「收到 N 个附件：…」，用户说「查看附件」「保存附件」「朗读图片说明」或点按附件卡；图片可全屏查看（声谈自绘图片查看层，双指缩放），文本/PDF 可调用系统查看器或内置文本预览；下载到 App 私有附件目录，经桥接带 Bearer 拉取，校验大小/类型，不自动执行。
- 多模态：若 DSH 图片理解返回描述，则在过程/气泡中显示文字摘要；不支持时明确提示「已收到图片，当前模型未提供图片描述」。
- 语音优先：用户无法输入文件名时，按序号/时间/类型选择（「打开第一个附件」「删除今天的附件」）。

### 7. 存储管理（R148 已落地本机清理；R161 已联动真实主机图片对象保存/占用/清理，以下为原始设计保留追溯）
- 设置新增「存储管理」页（声谈自绘 UI）：总占用、分类（会话附件、图片缓存、更新缓存、审计/日志、其他）、按会话列出附件数量/大小/最后时间；支持「清理全部会话附件」「清理 30 天前」「选择会话清理」；必须二次确认（声谈对话框），清理不触碰审计链/配置/配对密钥/当前会话记录；清理后显示释放空间。
- 桥接提供 `GET /shengtan/storage` 或 App 扫描自身目录（`filesDir/attachments`、`cacheDir`、`getExternalFilesDir/updates`）并关联会话；删除用白名单目录，防路径穿越；语音「清理存储」「删除 30 天前的附件」「清理这个会话的附件」。
- 自动策略：附件缓存配额（如 1GB）超限提示；更新包校验后/安装后清理 `.part`；不自动删当前会话正在引用的附件。

## 实施顺序建议

1. **P0**：附件元数据/下载/存储管理（用户明确要求，且能立即缓解存储）；消息队列/插话/编辑删除（体验核心）。
2. **P1**：模型选择、上下文压缩（接口相对清晰）。
3. **P2**：权限设置/审批、智能团队协作（需先探测 DSH 服务与安全策略）。
4. 每项均需：bridge 单测 + JVM 纯逻辑测试 + F300 真机可点按/可语音路径 + 文档证据；不破坏 Kiosk/审计/配对/当前目标。

## 当前限制（诚实记录）

- Goal 控制只对 **DSH 主机上已实时运行的会话**生效（当前桌面会话可控制）；F300 新建的纯语音会话在回合结束后 agent 被释放，尚不能启动持久 goal（需保留 live agent 的生命周期改造）。
- `allowHostTools=false` 下 F300 语音回合没有 host shell 工具；工具步骤只会在工具事件存在时出现。
- 本机更新源为回环 HTTP + `adb reverse`，依赖 F300 USB 连接与主机 HTTP 服务；拔线后「检查更新」会报无法连接。生产应部署 HTTPS 更新源（签名清单 + 备用 mirrors 已支持）。
- 其他系统级界面（运行时权限、键盘、系统安装器/文件选择器）无法由 App 完全替代；本轮替换的是 App 可自绘的对话框/Toast/输入框。
- R157 模型切换作用于 DSH 全局默认模型（后续新建 Agent），不是会话级模型；当前真实目录的模型未声明推理强度选项，App 的强度子菜单由 JVM 测试覆盖，待主机提供可选强度时可在真机验证。
- R158 团队协作开关仅对实时根会话有效；关闭后 DSH 保留既有任务与子代理，不会停止正在进行的成员工作。实际多代理任务运行与 F300 自建会话的 live 生命周期尚未覆盖。
- R159 的上下文读取、菜单与刷新已真机验证；模型摘要压缩只在 mock 中验证成功/无历史/错误，不在用户活跃会话上自动触发。只有实时会话可压缩；F300 自建纯语音会话仍需 live handle 生命周期改造。
- R160 权限预设只对实时会话生效，且只控制 DSH 的 sandbox/approval 预设；未实现工具审批请求的 F300 交互卡片。切换会立即影响该会话后续工具权限，真实危险预设切回使用危险色确认；本轮验证后已恢复原始预设。
- R161 附件闭环仅覆盖 DSH `attachments/v1/objects` 原始图片对象（真实库 95 PNG/1 JPEG/1 WebP）；会话消息里的附件卡/原始名称、通用文件引用、缩略图/全屏预览、分享/外部打开与 TTS 附件播报仍未实现。保存副本仅存应用私有目录，清理只清该副本，不删除主机附件。
- R162 已补屏内预览（主机对象仅内存预览不保存、本机副本直接预览），但仅等比适配；无手势缩放/平移/旋转、分享/外部打开、保存相册或通用文本/PDF预览；PNG在真机实测，其余格式未逐一真机预览。
- R163 按会话模型只对绑定且实时运行的桌面会话可用；F300 自建纯语音会话不是持久 live handle，仍走全局默认创建回合。没有聊天内模型切换按钮或语音切换指令；真实主机模型没有推理档位可测，子菜单/失败恢复为单测覆盖；未强制旧会话下一步推理验证。
- R164 已补附件预览的缩放/拖动/旋转/还原，但双指与双击仅代码/纯状态单测覆盖，未在真机独立注入；仍无外部分享、相册保存、GIF动画、EXIF方向、裁剪或通用文件预览。审批卡、历史消息编辑/删除、聊天附件卡与长期 live 会话句柄仍待做。
- R165 仅提供主机会话记录只读查看最近40条纯文本，不是完整历史/编辑能力：旧408条未加载，无搜索/导出/附件卡/Markdown，编辑、删除、撤回、重试、分支仍未实现。审批 answerer 未拦截（桌面拥有实时会话）；自动测试未发现首版 Activity 未声明缺陷，已由真机发现并修复最终产物。
- R166 已让 R165 的只读窗口按需向前分页（真机实测40→80条，更早408→368），但仍是只读纯文本，不是消息编辑/删除；无搜索/导出/Markdown/附件，全部加载完成态未在真机走完。未实现审批应答或长期live句柄。
- R167 已补角色范围点按筛选（全部/用户/DSH回复），真机验证过滤计数40→80与底部锚定；仍只是只读纯文本，没有关键词/日期搜索、导出、Markdown或附件，无消息编辑/删除/撤回/重试，无审批应答。长期live句柄、正式发布Go/No-Go等仍待。
- R168 已补连续加载全部（真机默认范围从最新40到全部448，约100秒，进度安全文本可见），但仍是只读内存历史增强，不是编辑/删除/审批。角色范围内连续加载、中途失败/取消只由模型与代码路径覆盖；离开Activity不保留已加载页。长期live句柄、R149真PTT、真实压缩和正式Go/No-Go仍待。
- R169 已补固定底部历史导航（真机40→点击顶部→再加载一页80→点击新最早→回最新验证，锚定有效）；仍是只读体验收尾，无编辑/删除/审批。导航只到已加载范围，极端滚动位置无动态高亮；全量448后的导航组合未重复真机验证；无持久缓存/搜索导出/Markdown/附件。R165–R169多为只读历史阅读增强，交互审批/消息写操作仍未实现。
- R170 已补协作式连续加载停止与保留有效页（真机80显示时停止→120保留），减少误启加载无法停的UX问题；仍只是只读历史控制，无编辑删除撤回审批/搜索导出/Markdown/附件。在途HTTP不能立即中止，最多再多保留一页；未反复启停/最后页测试；无持久缓存。R165–R170连续多为只读查看增强，不能当作审批或消息写操作完成。
- R171 新增显式单条正文复制到系统剪贴板（真机助手消息菜单/成功反馈已证，adb无法独立读取剪贴板字节；用户消息文案纯测）。这属于用户主动数据导出，剪贴板可能被其他应用读取并保留至覆盖/清空；无批量/清除/搜索导出/编辑删除撤回审批/Markdown/附件。R165–R171主要仍是只读历史体验，不等于核心写操作或整体生产Go/No-Go完成。

## R173 审批链路加固（2026-12-26）

R173 审批竞态加固（仅桥接）：重复点按/并发POST在同一决定在途时返回 `approval_in_progress`，不会第二次发往网关，首个显式决定保持唯一；通道未就绪返回 `approval_channel_not_ready` 不提交；网关抛错/传输结果未知返回 `approval_unconfirmed`，不自动重试并保留本地待办供用户刷新后显式重试；网关明确非待办仍409并清理。桥接单测 **41/41**（新增延迟首答并发测试：重复提交拦截、首答保持、抛错保留、自动重试次数为0、显式重试成功）。应用APK本轮未改，六项哈希与R172归一后完全一致，gate仍43/43；真实主机重载后 channelReady=true/pending0。真机成功路径仍是R172的允许一次；真实拒绝与双机竞态未在R173单独真机演练。

- **R173 干净克隆已完成：HEAD `9a02b054d8747bc8d4fc983c4673bfe46f40e524`（mainDirty=False），`BUILD SUCCESSFUL in 9m 51s`，桥接 **41/41**、gate **43/43**、compared=6、mismatches=0、elapsed=618.8s，六项首次全部匹配，包括 debug `c50af09a…`，无需归一重建；clone自动清理。**

## R174 已落地：F300 真机拒绝真实工具审批（2026-12-26）

R174 真机拒绝路径已验证：在用户此前授权使用的绑定会话上触发第二个真实 `pwsh` 越界写审批（临时只读探针，仅测试用入口随后移除、GET/POST最终404）。F300 安装的R172/R173 kiosk显示「待处理1项」→自绘菜单→选择「拒绝 · pwsh」→二次确认「拒绝此次工具调用？」明确「拒绝后此次调用不会执行」→点拒绝。F300捕获Toast「已提交『拒绝此次调用』，由 DSH 网关结算；其他客户端将自动收卡。」，待办归零；主机新增用户探针与助手回复 `DENIED-OK`，探针目标文件在 `%TEMP%`、`C:/tmp`、`C:/f300...`、Git `/tmp` 均不存在，证实拒绝到达实际工具门且未写文件。随后恢复 `danger-full-access`、R174桥接重载后 ready/pending0，临时入口已删；本轮无应用/桥接源码净改动与APK改动，仍沿用R173桥接41/41、JVM350、gate43、首次克隆六项匹配。边界：只真机验证一个拒绝案例；超时/网络不确定/真人桌面同时抢答仍未物理设备注入；审批卡仍不含完整参数/diff。

## R175 已落地：F300审批前台自动发现（2026-12-26）

R175 前台自动发现真实审批：`TeSettingsActivity`新增仅前台Runnable，`onResume`后每2.5秒通过现有Bearer接口读取当前会话待办，`onPause`/`onDestroy`移除；提交中或读取中跳过，不自动允许、不新增系统控件/输入法/持久化，其他页面与后台不轮询。真实安装 R175 kiosk `190e57be…`（297,448,723B，12:08:30，实拉base SHA一致）t210：设置先显示「当前会话没有待处理审批」；临时授权探针触发真实 `pwsh` 审批（模型延迟数分钟后到达）。**在审批变为可得后，未再触碰F300任何控件/刷新手势**，前台自动轮询将行更新为「待处理1项」，按钮无障碍desc「工具审批，当前有1项待处理，点按查看」。随后点按该行→拒绝→确认→TeToast由官方网关结算，待办归零；主机新增助手`AUTOPOLL-DONE`，目标探针文件不存在。权限恢复danger-full-access，临时测试入口删除（POST404），桥接ready/pending0，F300回MainActivity t210。验证：全量JVM fresh73 suites/350 tests、桥接未变41/41、gate43/43；kiosk`190e57be…`，release`4dea1d5d…`、standalone`fb51a45b…`，debug`711bb1f9…`（448,595,852B，克隆归一待收尾）。边界：仅设置页前台轮询，无后台通知/主界面新行；权限API外部轮询期间偶发读取失败会重试并显示安全错误态，不误报或自动批准；R175尚未单独克隆。其余消息编辑删除/搜索导出与生产边界未变。

- **R175 干净克隆/归一已完成：HEAD `a75bb30b3cd64a309c02de6432e955b0f48f51cd`（mainDirty=False）；克隆 `BUILD SUCCESSFUL in 9m 40s`、bridge41/41、gate43/43、compared=6、elapsed606.1s，五项首次一致；仅 debug 主树 `711bb1f9…` ≠ 克隆 `17a777b9…`。`:app:packageDebug --rerun-tasks`（`BUILD SUCCESSFUL in 1m 59s`）归一为 `17a777b98886ec7929e1a7ba9e5e0da38230cbf6d1f13a520208c148ee8ded5e`（447,959,125B），随后 `build_release.ps1` 重验 bridge41/41、gate PASS43/43（`BUILD SUCCESSFUL in 4s`），六项全部匹配克隆，克隆自动清理。最终 kiosk 仍 `190e57be…`（297,448,723B，F300已装，base SHA一致）。**

## R176 已落地：真实模型上下文压缩（2026-12-26，用户明确授权当前会话）

R176 真实模型驱动上下文压缩已在用户明确授权的当前绑定会话 `…dcaf` 首次实际执行：F300 R175 设置自绘「上下文压缩」实时显示 **48.2 万 tokens / 100 万（48.2%）· 732 个上下文节点**；点「压缩」→声谈菜单「上下文 · 已用48.2%」→点「立即压缩上下文（较早历史替换为摘要，保留近期内容；原始日志保留）」。DSH真实引擎完成，F300自绘Toast「上下文已压缩：**370,171 tokens** 的较早历史已替换为摘要，用时 **50.8 秒**。」，设置行更新为 **11.6 万 tokens /100万（11.6%）· 3 个上下文节点**。主机 `/shengtan/context` 前后：可用/实时/canCompact均true，实测 `surfaceTokens 482224→115606`（减少366,618）、`nodes 732→3`；`pressureTokens`字段仍482215（不同指标，未声称该字段下降）。原始只读记录主机条数456→457（新增压缩摘要材料），未丢失原始历史用于只读查看。本轮无代码/APK改动，仍沿R175最终产物。边界：已验证真实模型/引擎返回完成且活跃上下文显著缩小；未额外发起压缩后新模型回合评估摘要语义保真，也未推广到其他会话或模型。R159从「仅菜单/桥接验证，实际压缩未执行」更新为「已授权真实会话执行成功」。

## R177 合成语音声学回环初验（2026-12-26）

R177 合成语音声学回环初验（非真人验收）：核对本机确有可用 Realtek 扬声器/麦克风阵列。用 Windows SAPI 中文女声 Huihui 生成合成句 WAV，经本机扬声器真实播放，同时用原始 F300 硬件PTT事件按住麦克风采集；首次原电平只识别尾部「嗯。」，适度增益（均值约-20.1dB、峰值-5.2dB）后离线ASR产生**7字符草稿**，内容与提示句有差异（漏字/近音误识），但完整本地解码并写草稿，证明声音确实经空气进入F300麦克风而非注入文本。空录音还会误识别噪声，故未自动发送并已清除草稿。该验证只覆盖单个合成语音→麦克风→离线ASR草稿，不宣称真人自然度、排队/插话全链路通过；无代码/APK改动。

## R178 已修复：真实合成语音发送暴露 VoiceReply 恢复崩溃

R178 合成语音验收发现并修复真实生产崩溃：真实本机合成语音经F300 PTT进入离线ASR，经硬件B发送给真实DSH Agent后返回了结构化 `A2UI · VoiceReply`；卡片渲染/恢复时重复 `addView`，导致「声谈屡次停止运行」崩溃循环（日志：`The specified child already has a parent`, `TeMainScreen.renderSurfaces -> MainActivity.restoreConversation`）。修复：`assistantBubble(attach=true)`封装自身挂载，`voiceReplySimpleBubble(attach=false)`把挂载交给`renderSurfaces`，不再重复挂到thread。全量JVM fresh73 suites/350 tests通过。新kiosk `ef09b176…`（297,448,723B）真机覆盖安装于崩溃现场数据，t225正常恢复并展示持久化的结构化回复、草稿为空，无新FATAL，证明不是靠清数据恢复。release`71473ca2…`、standalone`7a6705a7…`、debug主树`64968f38…`（448,596,095B待克隆归一）；桥接41/41、gate43/43；清单重签发布，临时私钥删除。边界：本轮修复恢复崩溃并证实真实合成声发送到模型/结构化回复落盘；完整排队/插话流程尚未完成，留后续；R178克隆待收尾。

## R179 R178修复后合成语音回归（2026-12-26）

R179 R178修复后的合成语音连续回归：R178 kiosk `ef09b176…` 在F300上连续多轮真实合成声→麦克风→离线ASR→硬件发送→eyuai结构化VoiceReply均正常，最终Activity t225、ASR/TTS均IDLE、草稿为空、进程存活无新FATAL，UI树可见结构化A2UI回复；R178重复父容器崩溃未复发。尝试在真实模型回合在途时用第二个合成语音验证R149排队/立即插话，但模型回复常常很快，事后只能观察到TTS SPEAK、没有捕获到队列条或立即插话节点的确定证据，无法区分“已排队并自动发送”与“首个回合已先完成”，因此R149排队与立即插话仍不冒称真机通过。仅合成实验室语音，无真人录音。无代码/APK改动；R178克隆归一待后续。

- **R178 干净克隆/归一已完成：HEAD `54ed704d3c721a56f0dfec08869cecd23fd5efcd`（mainDirty=False，含R178修复与R179回归记录）；克隆 `BUILD SUCCESSFUL in 10m 46s`、bridge41/41、gate43/43、compared6、mismatches1、elapsed677.9s；五项首次一致，仅 debug 主树 `64968f38…` ≠克隆 `6c7f921d…`。`:app:packageDebug --rerun-tasks`（`BUILD SUCCESSFUL in 2m`）归一为 `6c7f921d7bc6ad9ae0977b381e407fca831c15c95954287b42d2603ebe816993`（447,959,125B），再跑release管线 `BUILD SUCCESSFUL in4s`、bridge41/41、gate43/43，六项全部匹配克隆并自动清理。已安装kiosk仍`ef09b176…`（297,448,723B），base SHA一致；真实合成语音多轮回归保持正常。**

## R180 合成语音排队真机时序证据（2026-12-26）

R180 合成语音排队路径取得真机证据：用较长合成计数请求作首轮（硬件发送后首答模型用时7.4秒），立即再采集合成短词并按第二次B；计时从首轮发送命令前开始，第二次发送命令已于5.864秒返回，早于首轮7.4秒完成，因此当时发送态仍在途，走的是`enqueueDraft`而非独立新发送。最终对话尾实际出现首轮结构化回复（7.4s，数字计数内容）与随后第二张结构化回复（7.5s，回应短语音ASR近似识别），两者稳定持久化显示，R178修复未复发；最终ASR/TTS均IDLE、草稿空、t225无FATAL。待处理窗口内`uiautomator dump`因进度动画超时，未单独捕获队列条/立即插话节点；排队结论来自严格时间窗+消息顺序+真实回复结果，不夸称直接节点截图。立即插话/打断取消仍未真机验证。无代码/APK改动。

## R181 合成语音立即插话尝试（2026-12-26，未计通过）

R181 真机尝试合成语音立即插话：第一轮长计数请求发送后，在途窗口内第二次合成短句已按发送键（计时约5.78秒<首答模型用时9.4秒），随后在截图定位的橙色左键(128,576)执行点按。**但最终对话仍显示原始长计数结构化回复（用时9.4秒），没有取得已取消/已替换为排队短句的确定证据。** 不能确认是点按未命中瞬态自绘按钮、还是取消未阻止原回复显示；因此立即插话/R149打断取消不算通过，并保留为具体待排查风险。最终F300恢复ASR/TTS均IDLE、草稿空、t225、LOCKED、进程存活无FATAL，主机health200。R178修复仍稳定；无代码/APK改动。下一步应用可控慢后端与设备内测试钩子确定性验证onInterject和取消时序，不再靠时间竞速。

## R182 立即插话确定性测试尝试（WIP未计验证）

R182 按用户选择A尝试确定性慢后端立即插话验收：编写实验性`VoiceInterjectInstrumentedTest`（标记`@Ignore`，未计通过）与仅进程内测试开关`useDirectAiForTest`（默认false，不改变正常绑定路径）。测试拟用loopback ServerSocket首答延迟6.5秒、第二答180ms，备份/恢复加密会话、config.json、UI偏好，真实MainActivity注入两稿并点击声谈自绘「立即插话」，断言旧回复不落库、新回复仅一次。实跑：ActivityScenario冷/热两次卡在45秒idle等待；改手动启动后成功到达Activity，但首轮虽显示直连AI发送态，loopback未在10秒内读到请求且可见树出现ASR ACTIVE残留。失败发生在行为断言前，属共享生产F300不够隔离的测试环境问题，不能作为产品通过或失败依据。已卸载测试APK、复位键并回到正常MainActivity t236，ASR/TTS IDLE草稿空LOCKED、health200。R182产物Kiosk`26fda93d…`等已构建安装但仅属WIP；无插话行为通过证据，仍需独立干净测试设备/测试包或用户明确授权B备份恢复。

## R183 已通过：F300立即插话客户端路径确定性instrumentation（2026-12-27，用户授权B）

R183 按用户授权B在F300完成确定性慢后端立即插话真机instrumentation：`VoiceInterjectInstrumentedTest`取消@Ignore，临时安装releaseTest APK、force-stop并隔离直连loopback；备份加密会话/配置/UI偏好并在finally恢复。loopback首答故意延迟6.5秒，第二答180ms；测试通过（**OK (1 test)，12.64s**）：首稿发送在途→第二稿进入到队列（可见排队中1条、草稿清空、仅1个HTTP请求）；调用真实可见可点的声谈自绘「立即插话」后同步退出旧发送态、显示「已打断上一轮」；队列短句成为替代请求并只持久化一次 `NEW_INTERJECT_REPLY_OK`；超过原6.5秒延迟后旧 `OLD_STALLED_REPLY_MUST_NOT_BE_SAVED` 从未入库，HTTP总尝试恰2次无重试。修复了测试自身3个问题：ActivityScenario主线程常驻ticker等待超时→手动启动；HTTP Content-Length按UTF8字符读取中文body挂起→ISO-8859-1按字节；误把第二请求历史中的首轮prompt当重试→精确核对两次请求顶层正文。恢复：卸载测试APK、复位键并重启，MainActivity t246/LOCKED/100%，生产旧会话及DSH-LOCAL绑定保留、无隔离测试串写入，ASR/TTS IDLE草稿空，主机health200。全量JVM fresh73 suites/350 tests、桥接41/41、gate43/43；kiosk仍`26fda93d…`，仅测试APK更新。**验证边界**：确定性证明了F300侧立即插话按钮/客户端取消/旧回调抑制/队列替换/新回复落库；不证明真实远端DSH模型断开后立即停止内部计算（桥接onClose会abort AbortController并协作调用agent.cancel），R181真实主机表现仍提示服务端取消/并发回合语义需单独核对。R182/R183克隆归一待后续。

- **R183 干净克隆/归一已完成：HEAD `0827984caf3dab80920a0227b1d31d988d56e3d8`（mainDirty=False），克隆 `BUILD SUCCESSFUL in 10m 29s`、bridge41/41、gate43/43、compared6、elapsed654.7s。生产kiosk/release/standalone三项首次一致；增量构建的debug/debugTest/releaseTest三项与克隆不同，属此前已知非确定性打包差异，不涉及源码变更。`:app:packageDebug :app:assembleDebugAndroidTest --rerun-tasks`（`BUILD SUCCESSFUL in 2m 46s`）将debug归一为`2e9f99ac…`（447,959,125B）、debugTest归一为`1f6195c7…`（837,199B）；重跑release管线（总计29s，Gradle4s）重新签名releaseTest为`8e494010…`，bridge41/41、gate43/43，最终六项SHA256SUMS全部等于干净克隆。已安装F300 kiosk仍`26fda93d…`（297,448,723B，实装base与dist一致），本轮真机instrumentation OK所用测试APK为归一前同源构建`253788e8…`；规范化后的最终测试包SHA不同仅来自重打包非确定性，不代表功能变化。R183证据索引已更新。*

## R184 桥接断连传播取消验证（2026-12-27）

R184 新增桥接真实HTTP客户端断开单测：真实本地桥接+受控停滞Agent，客户端fetch在followup在途后由AbortController断开，客户端收到AbortError；桥接恰好一次调用`agent.cancel({kind:"hook",reason:"a2ui-bridge client_closed"})`、恰好一次dispose句柄，之后`/health`仍200，无超时强杀、无重复取消。桥接单测 **42/42通过**，release管线Gradle3秒/总27秒、BRIDGE42/42、gate43/43；仅测试与证据变化，六项APK哈希与R183归一结果完全相同。结合R183，现在确定性证据覆盖两端契约：F300客户端立即插话会取消旧HTTP并抑制旧回调，桥接检测真实断连后传播一次协作取消并释放句柄。**边界仍是远端DSH真实模型内部计算的停止速度/回合并发隔离**：mock的cancel同步完成，不能量化真实模型何时停止消耗或是否仍产生后台输出；R181真实主机两用户回合迹象仍需单独集成核对。无新生产代码/APK，R184测试文件变更未单跑克隆（二进制未变）。

## R185 已修复：当前桌面live会话续聊（2026-12-28）

R185 修复「F300已切到当前桌面会话，语音却落到声谈工作区新会话」：只读证据显示c97仍457条、今天没有新消息；最新默认声谈工作区会话`9bf28531…`今天11:20:55出现3条本次新对话。根因是c97由桌面打开已经live，DSH只允许每个id一个live实例，桥接旧逻辑只调用`ctx.agents.resume(c97)`失败后静默新建默认声谈会话；响应已有`X-F300-Session-Reset:1`但F300解析后未提示且覆盖保存新id，所以用户看到“切过去了”，实际下一句越聊越到新会话。修复：桥接对请求的sessionId先查`ctx.agents.get`活实例，存在则直接向同一桌面Agent `followup`仅新用户句、等待原turn完成、按baseline截取本轮结果并返回同一id且不发重置头；不dispose/不拥有借用的桌面Agent。非live持久化仍走resume；真正无法恢复时才沿用fallback，F300现在明确TeToast「原会话无法继续，主机已新建会话…」不再静默漂移。验证：桥接43/43（新增live attach单测：resume0/create0/不dispose/不取消/同id/仅新句）、全量JVM fresh73 suites/350 tests、gate43/43。R185 kiosk`76a4ea30…`（297,448,723B）已安装实拉SHA一致并重签发布清单；主桥已热载。注意用户旧版本已把保存指针覆盖为新建会话，升级后需在F300工作区/会话列表再选一次当前桌面会话；本轮没有向正在执行本任务的c97硬塞真实语音消息，真实下一句续聊增长待你点按确认。R185克隆待收尾。

- **R185 干净克隆/归一完成：HEAD `061a69274013f9d158f3f1f259c1ece6069a8eba`（mainDirty=False），克隆 `BUILD SUCCESSFUL in 12m 25s`、BRIDGE43/43、gate43/43、compared6、elapsed773.4s。kiosk/release/standalone/debugTest/releaseTest 五项首次一致，仅debug主树增量`9abac141…`≠克隆`2e092eef…`；`:app:packageDebug --rerun-tasks`（`BUILD SUCCESSFUL in 2m 27s`）归一为`2e092eef65068602a225ee837e0993f500b15e230188b60a4873c1f9bae30c4c`（447,959,125B），重跑release管线Gradle4s、BRIDGE43/43、gate43/43，六项SHA256SUMS全部匹配克隆并自动清理。F300安装kiosk仍`76a4ea30…`（297,448,723B，实拉base SHA一致），桥接活会话修复与清单发布保持。真实F300升级后的下一句是否实际续写c97仍待用户重选并发送确认。**

## R186 R185并发加固与503维护事故复盘（2026-12-28）

R186 修复R185后继并发问题：当F300语音发到已被桌面打开且正忙的会话，旧逻辑立即followup入DSH队列，但桥接按first idle采样可能早于队列新turn开始，导致回复丢失/缺turn。现在借用的live Agent先等`whenIdle`真正空闲，再记录baseline并followup；等待期间entry.agent未设置，所以F300取消/超时不会误取消桌面进行中的回合；配置了timeout也会覆盖等待，空闲后同id送新句。桥接新增单测（忙桌面前90ms followup0/create0/resume0，释放后200同id无reset、followup恰1、新回复返回、桌面cancel0/dispose0）并全部 **44/44通过**；release管线Gradle16s/BRIDGE44/44/gate43/43，六项APK哈希与R185归一完全一致，无应用/桥接产物二进制变化。真实主机r67已加载，健康200；用户13:54:48从F300重发已进入当前会话（total124新user len17），路由正常。运维事故记录：此前r67热重载时有F300在途请求，旧桥停服返回503 The DSH A2UI bridge is stopping，F300显示未收到但本地保留消息；这是我在用户测试时重载维护造成，不是自动取消或新会话bug。今后测试期间不热重载；生产部署必须做排空/蓝绿或先通知停发，不能把热更新当零中断。
