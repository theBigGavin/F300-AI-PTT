# F300 作为移动 DSH 客户端：架构纠偏与迁移记录（2026-12-28）

## 已确认的偏差

历史语音链路 `/v1/chat/completions` 是声谈专用代理：桥接驱动 Agent 后自行生成回复，F300 本地 `ConversationStore` 保存副本。它不能代表 F300 是正式 DSH 客户端。R185/R186 只修正“语音送进哪个实时 Agent”，是过渡修复。

## 目标真相源

1. DSH 会话控制器是唯一真相；F300 本地库只作显示缓存。
2. F300 语音识别文字通过官方 `session/prompt` 提交到所选实时会话，桥接不生成或改写回复。
3. F300 订阅官方会话事件/控制流，与桌面看到同一用户输入、助手流、工具进度、取消、模型、权限和压缩状态。
4. 桌面输入也能实时到 F300 并被语音播报；重连带回同一记录。
5. 桥接只负责认证、隧道、协议适配与事件投影，不另建会话。

## 已确认的官方契约（本机安装版本）

- `SessionCommands.prompt` / gateway endpoint `session/prompt`；参数 `{ request: { requestId, sessionId, mode, content } }`。
- `session/control` 是流式端点，首帧基线，后续增量；不可当普通 unary 调用。
- 官方客户端传输层还提供会话日志 replace/prepend/append、assistant-stream 通知、队列与投影。
- 官方 fork 只创建新会话，不删除原历史；不能包装成“删除/撤回”。

## 已落地的第一块（R187）

桥接 `POST /shengtan/official/prompt` 已实现并有 mock gateway 契约测试：只接受实时会话和 queue 模式，调用官方 `session/prompt`，返回 `requestId/accepted` 受理回执，不返回模型回复。桥接单测 45/45。

**尚未完成**：F300 还没改接该入口，官方事件投影还没接入，旧 `/v1/chat/completions` 仍服务当前安装版。R187 未热重载到运行桥接，未做真实输入注入；不得把它说成移动 DSH 客户端已交付。

## 后续验收

同一实时会话：F300 发一句 → 桌面立刻出现用户消息 → 官方回复同时到达两端/由 F300 TTS 播出；桌面发一句 → F300 实时显示并播报；取消、队列、模型、压缩状态一致；断线重连恢复同一会话。

## R188：正式事件投影通道已打通到桥接

- `GET /shengtan/official/events?sessionId=`（Bearer，仅实时会话）转出官方 `session/follow` 的原始 NDJSON 帧：`{official:"session/follow",sessionId,frame}`；首个真实主机探测收到 snapshot，866,030字节一行。
- wire payload 经实测确认须为 `{args:{request:{address:{kind:"session",sessionId},activate:true,assistantStream:true}}}`。
- 桥接单测46/46，真实流打开成功；原始含私有内容的流文件立刻删除。
- 尚未接入F300：下一步是让应用消费snapshot/event/assistant-stream投影，并把语音发送切到official prompt。目前不能宣称移动客户端完成。

## R189：F300端官方帧投影纯逻辑层

- 新增 `DshOfficialProtocol.kt`：解析 official session/follow 的 snapshot/event/assistant-stream NDJSON；只把官方 user/message 文本和 assistant/message 非空文本投影为语音可显示回合，忽略推理、工具调用/结果与空白助手消息。
- 合成数据 JVM 测试3/3通过；没有读取真实内容进测试。
- 尚未接入 Android 网络/UI/TTS，未构建安装新 APK；当前 F300 仍走旧语音路径。

## R190：F300 Android 端官方收发传输代码

- 新增 `DshOfficialSessionClient`：官方 prompt 回执提交（Bearer、sessionId/text、queue，仅匹配accepted回执算成功，不重试）；官方 events 长读流（无读超时、application/x-ndjson、逐行交DshOfficialProtocol、错误或畸形不当文本、可cancel）。
- MockWebServer JVM：SessionClient3/3 + Protocol3/3通过。仅合成数据，没有真实F300内容进入测试。
- **尚未接入MainActivity/TTS，未构建安装APK；安装版仍走旧链路。** 仍需 Android生命周期订阅、语音切官方回执、官方助手事件驱动TTS、真机双向同步。

## R191：官方语音回合开始接入MainActivity（源码已编译，未发APK）

- agent绑定路径先打开官方事件流，在snapshot后以cursor为baseline提交official prompt，随后只返回下一非空官方assistant/message文本；官方取消/错误不回退旧代理、不建新会话。
- MainActivity改用此路径，取消发送同时取消官方流。定向JVM编译及DshOfficialProtocol/SessionClient测试6/6通过。
- **未构建/安装APK，未真机验证；安装版仍为R185旧链路。** 仍缺并发prompt+stream单测、真实主机回合、官方增量TTS、主机主动消息同步、重连与克隆。

## R192：官方语音回合并发单测补全

- 新增 `DshOfficialVoiceTurnTest`：真实Android客户端对本地MockWebServer并发GET官方流、在snapshot回调POST official prompt，返回起点之后新official assistant文本，不带入旧回复/推理；409拒绝返回失败空回复无回退。
- 官方协议/客户端/回合编排定向JVM共8/8通过。未构建安装APK，安装设备仍R185；真实主机回合仍待受控真机验证。

## R192 发布候选与真机安装

- warm retry BUILD SUCCESSFUL6s，BRIDGE46/46，gate43/43；kiosk SHA `00c8c11e…`已安装F300（MainActivity t252 LOCKED，实装base一致），发布清单已重签并校验。
- 这是实验性官方语音回合首次上真机：用户下一句F300语音应走官方订阅+prompt。尚未收到真实主机新回合验收，不宣布完成；旧代理代码仍保留以便定位/回退。

## R193 真机修复：发送键连发不再取消官方回合

- R192首条真实F300语音已进入当前会话3674；F300Keys显示发送键141在发送后又有两次ACTION_UP，旧逻辑误取消。
- 已改为等待中发送键不取消，仅显式声谈「取消发送」控件取消。
- 重建warm retry成功（BRIDGE46/46、gate43/43）；kiosk `cb02b496…`已安装F300 t255 LOCKED，签名清单已发布。尚未复测，未做克隆归一。

## R193 真机通过：首条官方语音完整往返

- 用户从F300说「r一九三测试请回答收到。」；主机当前会话3674于16:14:38新增官方user len12。
- F300Keys显示发送后key141又两次ACTION_UP，16:15:08仍为橙色发送中，未自动取消。
- 助手官方回复len267于16:22:06进入同一主机记录；F300界面显示对应回复且TTS SPEAK、ASR IDLE、草稿空。官方prompt→follow→F300显示/朗读首条真机闭环通过。
- 仍不是完整持续移动客户端：桌面主动新消息/流式增量实时投影到界面、增量TTS、重连游标、弃用本地权威库尚待完成。
- R193 clean clone五项首轮匹配，debug归一后六项全部匹配，最终bridge46/46、gate43/43。

## R194：持续订阅用官方时间线状态（纯JVM，尚未接主程序）

- 新增 `DshOfficialTimeline`：snapshot重建窗口，后续event必须seq连续，重复/旧事件去重忽略，缺口标needsResync不编造不应用，有界2048窗口、可见源最多256条；流式chunk不冒充当正式回合。
- 合成JVM3/3通过。尚未接入MainActivity生命周期/重连，也未重新构建安装；设备仍R193真机已通过版本。

## R195：官方可见用户投影过滤主机内部包装

- 真实快照元数据：assistant38；user按source.kind为goal7、time-context4、真实user1。
- 修正 `DshOfficialProtocol.visible` 只显示`source.kind=="user"`的用户输入，避免持续订阅把目标轮次/时间包装渲染为气泡；定向官方JVM11/11通过。
- 仅源码/测试，未重装APK；设备仍R193已验证版本，持续后台观察器尚未接入。

## R196 用户决定：后台允许、只展示不自动朗读；常驻观察器首装

- 用户明确：只展示不自动朗读；允许常驻通知保持后台连接；测试由电脑端发。
- 在既有Kiosk前台VoiceResidentService中加入DshOfficialObserver：官方session/follow快照建基线，仅投递之后真实用户输入/正式助手最终文本；不prompt、不建会话、不调用speak。MainActivity收到后仅追加自绘界面与本地显示缓存，不自动朗读。
- R196 kiosk `2845fdc4…`已安装F300 t258 LOCKED，build warm retry成功bridge46/46 gate43/43，签名清单已发布。
- **尚未观察安装后的真实桌面主动消息到达F300，也缺专门单元/真机验证、回显竞争与断线重连测试、克隆归一。**

## R196 真机验收：桌面主动消息自动出现在F300，未自动朗读

- 17:14:24观察：F300 MainActivity t258 LOCKED，顶部自动显示上一条电脑端官方助手最终回复（420字符前缀与提交b591ec6报告一致），底部提示「已同步桌面新消息（仅展示，不自动朗读）」。TTS IDLE、ASR IDLE、无发送中橙色按钮。
- F300OfficialSync日志显示17:08期间数次连接18102失败/流中断，后续自动重试最终显示成功，证明实跑中重试可恢复；非受控断网注入，重连时延/去重仍需专项测试。
- 至此R193官方语音主动往返+R196后台被动只读展示均真机观测。R196克隆/debug归一及受控回声/重连压力测试尚未完成。

## R196 克隆与归一

- HEAD `47a15ba…` mainDirty=False，克隆BUILD SUCCESSFUL16m48s，BRIDGE46/46、gate43/43，compared6首轮五项匹配。
- debug主包增量不同，经`:app:packageDebug --rerun-tasks`2m49s归一为`0764ac51…`（447,975,509B）；重跑发布管线3s后六项SHA256全部等于克隆。F300安装kiosk `2845fdc4…`保持且真实后台只读展示已通过。

### R196 连续观察第二次

- 17:38:22：未操作F300，第二条后续电脑端官方助手最终报告（843字符渲染文本）自动显示，提示仍为只展示不自动朗读，ASR/TTS均IDLE。
- F300OfficialSync最新警告仍为17:08 transient failures，此后至17:38无新断线警告。证明常驻订阅跨后续桌面回合继续工作。未进行进程强杀/整夜电池/受控断网注入。

## R197 真机复测：需要查天气的语音回合只显示/朗读最终答复

- 18:28:39 F300真实说「帮我查一下明天广州的天气。」（host user len13），助手通过外部天气查询后在18:28:52生成正式最终答复（host assistant len475）。
- 18:33:03 F300 UI显示用户气泡与最终天气回复154字符，ASR/TTS均IDLE、无错误/取消提示。未观察到中间口诀被当最终答案。
- 合成测试确定性排除前导过渡句；真实天气回合证明工具调用后最终答复可正常返回并显示朗读。R197克隆归一待做。

### R197 克隆与归一

- HEAD `b5799ba…` mainDirty=False，克隆BUILD SUCCESSFUL15m49s，BRIDGE46/46、gate43/43，compared6五项匹配。
- debug归一`fbe8b95b…`（447,975,509B）后重跑warm发布管线5s，六项SHA全部匹配克隆；F300安装kiosk`610795…`对应已真机通过只播最终答复的版本。

### R197 全量 JVM 回归

- 19:01 fresh `:app:testDebugUnitTest --rerun-tasks`：BUILD SUCCESSFUL4m58s，**77 suites / 361 tests / 0 failures / 0 errors / 0 skipped**。包含新增官方协议、传输、时间线、最终回复回合编排测试；此前定向11/11、桥接46/46、gate43/43、克隆六项保持。

