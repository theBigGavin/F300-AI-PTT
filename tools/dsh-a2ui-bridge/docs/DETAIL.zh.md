# 声谈 A2UI 桥接

这个仅 Host 端插件让声谈语音客户端与正在运行的 DeepSeek Harness 桌面 Host 中的真实 Agent 对话。它不是固定回复服务器：每个请求都会创建独立的 DSH 会话，通过 `agent.followup()` 发送提示词，等待持久化的轮次结束，再从该会话日志中读取已提交的 `assistant/message` 文本。

## 端点

默认监听 `http://127.0.0.1:11435`（除非另行配置，只绑定回环地址）。

| 方法与路径 | 结果 |
|---|---|
| `GET /health` | `{status:"ok", protocol:"a2ui/1", plugin, version, model:{id, provider, model, reasoningEffort?, source}}`，不含凭据或提示词数据。 |
| `GET /v1/models` | OpenAI 模型列表，包含 `dsh-a2ui`；当前实际模型 ID 不同时也会列出。 |
| `POST /v1/chat/completions` | 标准非流式 `chat.completion` JSON。`choices[0].message.content` 是紧凑 JSON 字符串，即包含一个 `VoiceReply` surface 的 `a2ui/1` 信封。 |
| `GET /shengtan/models` | Bearer。DSH 默认模型状态与实时可路由目录：`{status:"ok", selection, effective, pinned, writable, readOnly, catalog:{groups:[{id,name,models:[{id,name,description?,reasoning?}]}],failures:[...]}}`。可选 DSH 服务缺失时 503 `models_unavailable` / `model_unavailable`。 |
| `POST /shengtan/model` | Bearer。请求体 `{provider, model, reasoningEffort?}`；按实时目录校验模型，按该模型的声明校验推理强度（非推理模型带强度会被拒绝）。调用 `ctx.agentDefaultModel.saveSelection()` 后重读 `currentSelection()` 确认。桥接 `config.provider/model` 固定路由时拒绝切换；失败/未确认返回 `model_save_failed` / `model_save_unconfirmed`，不会报成功。只影响之后新建的 Agent，已有会话保持已捕获路由。 |
| `GET /shengtan/session-model?sessionId=…` | Bearer。R163：经 `agent.model.current()` 读取一个精确实时 Agent 自己拥有的模型选择：`{status:"ok",live:true,selection:{provider,model,reasoningEffort?}}`；离线目标返回 `{live:false,selection:null}`。缺 Agent/model 能力返回 503 `session_model_unavailable`。绝不调用 `agentDefaultModel` 或编辑全局默认。 |
| `POST /shengtan/session-model` | Bearer。请求体 `{sessionId,provider,model,reasoningEffort?}`。要求精确实时 Agent（409 `agent_not_live`）与 Agent model API；按实时目录校验 provider/model 及强度/默认值。与已记录完整选择相同 → `changed:false` 零写入；否则调用官方 `agent.model.select(next)` 并独立重读 `current()`，只有等于请求才报成功。`select` 抛错 → 500 `session_model_switch_failed` 带实际 `selection`/`previous`；读回不符 → 503 `session_model_unconfirmed` 带实际状态。只追加该会话的 log-only `model/selection`；从不改全局默认、桥接路由或直接编辑会话文件。错误日志只含安全码。 |
| `GET /shengtan/model` | Bearer。保留 R156 摘要：当前保存选择、实际生效路由、`writable`、`readOnly`、`pinned`。 |
| `GET /shengtan/team?sessionId=…` | Bearer。对绑定的实时根会话读取 `ctx.get('agentTeams').isEnabled(liveAgent)`：`{status:"ok",live:true,enabled,persisted:true,message}`；离线 → `{live:false,enabled:null}`。服务缺失 503 `team_unavailable`。 |
| `POST /shengtan/team` | Bearer。请求体 `{sessionId, enabled:boolean}`。调用 `agentTeams.setEnabled(liveAgent, enabled)` 后重读状态。选择以追加式 `team/mode` 事件保存；关闭只影响后续步骤，不删除任务/子代理。非法参数 400 `invalid_enabled`；非根 409 `team_lead_required`；一般失败 503 `team_toggle_failed` 不泄露内部详情。若选择已立即生效但 DSH 持久化 flush 失败，返回 200 `persisted:false` 并明确警告，重试同一值会再次 flush，不会重复追加模式事件。 |
| `GET /shengtan/context?sessionId=…` | Bearer。对实时 Agent 读取 `tokenMeter.contextPressure(session)` 与 `measure(session)`：`{status:"ok",live,available,canCompact,pressure:{pressureTokens,projectedTokens,contextWindow,surfaceTokens,nodes},message}`。离线返回 `live:false,available:false,canCompact:false,pressure:null`；缺计量服务返回 `available:false,pressure:null`，不误报不可压缩。 |
| `POST /shengtan/compact` | Bearer。请求体 `{sessionId}`。经 `agentPresets.serviceFor(agent,'compaction')` 解析当前 Agent preset 作用域内的 `compaction.compactNow(agent, AbortSignal)`；响应 `{status:"ok",live:true,compacted:true,elapsedMs,before,after,result:{shadowedTokenCount,shadowedMessages,startSeq,endSeq,summarySeq},message}`。引擎返回 `null` → 200 `compacted:false`（未改动）。摘要正文绝不出主机。上限 10 分钟，响应关闭即取消。引擎预期失败映射为 409 `compaction_busy|cancelled|changed` 或 503 `compaction_not_smaller|persistence|failed`，并带 `before/after/elapsedMs` 供刷新核对。离线 409 `agent_not_live`；无引擎 503 `compaction_unavailable`。 |
| `GET /shengtan/permissions?sessionId=…` | Bearer。读取实时会话的 `permissionPresets.catalog()` 与 `current(agent.session)`：`{status:"ok",live,available,currentValue,currentOption:{value,name,description?,sandbox?,approval?},options:[…],defaultPreset,message}`。离线仍返回目录但 `live:false,currentValue:null`。缺服务 503 `permissions_unavailable`。 |
| `POST /shengtan/permission` | Bearer。请求体 `{sessionId,preset}`。校验实时会话与目录成员后调用官方 `permissionPresets.setPreset({sessionId,preset})`，再独立重读 `current(session)`。同一有效预设为无操作；只有读回等于目标才报成功。写入前失败返回 409 `permission_switch_failed` 并带实际状态；异常但读回已生效返回 503 `permission_state_unconfirmed` 并带新实际状态。选项仅作用于当前会话（追加 permission/preset 与 sandbox/approval knob 事件），不改全局默认；持久化但非实时会话被拒绝。不返回内部错误详情。 |
| `GET /shengtan/attachments?limit&offset` | Bearer，只读。盘点 `~/.dsh/attachments/v1/objects/<2hex>/<64hex>` 原始内容寻址对象：`{status:"ok",readOnly:true,total,totalBytes,limit,offset,maxObjectBytes:33554432,items:[{id,bytes,modifiedAt,mediaType,kind,width?,height?,…}]}`。按修改时间倒序；limit 1..50、offset 0..100000。按魔数识别 PNG/JPEG/GIF/WebP，PNG/GIF 可解析时给出尺寸。主机路径绝不出桥接。 |
| `GET /shengtan/attachments/{id}` | Bearer。`{id}` 必须正好是 64 位小写十六进制；读取该原始对象（≤32 MiB），以安全图片媒体类型或 `application/octet-stream`、`Content-Disposition: attachment`、`X-Content-Type-Options: nosniff`、no-store 返回。非法 ID 400 `invalid_attachment_id`；不存在/超限 404 `attachment_not_found`。桥接绝不删除或改写主机对象；F300 只保存自己的已校验副本。 |

### 示例

```powershell
$body = @{ model = 'dsh-a2ui'; messages = @(@{ role = 'user'; content = '请用一句中文回答：声谈测试是否成功？' }) } | ConvertTo-Json -Depth 6
$reply = Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:11435/v1/chat/completions' -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
$envelope = $reply.choices[0].message.content | ConvertFrom-Json
$envelope.speak                                   # 模型真实最终回复
$envelope.messages[0].createSurface.components[0] # VoiceReply，text 为同一真实回复
```

响应头包含 `X-DSH-Session-Id`（真实持久化的 DSH 会话 ID）和 `X-DSH-Protocol: a2ui/1`。响应 `model` 是已提交助手消息报告的实际模型。仅当每条已提交助手消息都带有完整 token 统计时才返回真实 `usage`，不使用估算值。DSH 将缓存输入单独计数，因此 OpenAI 的 `prompt_tokens` 是未缓存、缓存读取与缓存写入输入之和，`completion_tokens` 为输出，`prompt_tokens_details.cached_tokens` 为缓存读取量。

## 配置

可在配置档的插件行 `config` 中覆盖以下字段：

| 字段 | 默认值 | 含义 |
|---|---|---|
| `host` | `"127.0.0.1"` | 监听地址。 |
| `port` | `11435` | 监听端口，1–65535。 |
| `timeoutMs` | `0` | 可选的强制超时上限（毫秒）。默认 `0` 不设强制超时：长 Agent 轮次（工具/推理）可持续到回复、网络失败或用户主动取消（客户端断开连接会触发 `onClose → abort` 取消会话）；只有显式设为 `100..3600000` 时才在到期后取消会话并返回 504 `upstream_timeout`。 |
| `maxBodyBytes` | `262144` | 请求体最大字节数，超出返回 413。 |
| `maxConcurrent` | `8` | 同时进行的补全请求上限，超出返回 429。每个被接受的请求仍有独立会话。 |
| `allowHostTools` | `false` | 为 false 时，桥接在 Agent 启动阶段应用作用域受限的 `agentCtx.tools.restrict({allow: []})`，使语音请求只做普通对话，不继承任何 Host 工具。设为 true 可为桥接会话保留 Host 的正常工具。 |
| `authToken` | `""` | 可选每设备 Bearer 凭据；非空时至少 24 字符。配置后 `POST /v1/chat/completions` 必须带 `Authorization: Bearer <token>`，否则返回 401 `invalid_api_key`；`/health` 保持无认证用于可达性探测。 |
| `allowedHosts` | 回环绑定时接受任意回环 Host（`127.0.0.1`/`localhost`/`[::1]`，允许任意端口，以适配 F300 visitor 的本地绑定端口）；非回环绑定必须显式配置 | Host 白名单（`host[:port]` 小写）。不匹配返回 403 `forbidden_host`，用于阻止 DNS rebinding。 |
| `allowedOrigins` | `[]` | 允许的浏览器 Origin（`http(s)://host[:port]`）。默认拒绝任何携带 `Origin` 的请求（403 `forbidden_origin`）；原生 F300 请求不带 Origin。 |
| `pairingConfigPath` | `""` | 可选：Agent 侧配对凭据 JSON 路径；留空时默认为 `~/.dsh/shengtan/pairing.json`（可由 DSH 内配对设置路由 `POST /shengtan/pairing/setup` 生成）。包含 `agentId`/`name`/`serverName`/`secretKey`/`bindPort`/`frpsAddr`/`frpsPort`/`frpsToken`/`fingerprint`，可选 `apiBasePath`/`ttlSeconds`/`apiToken`/`workspacePath`。配对文件中的 `apiToken`（≥24 位）是当前生效的 Bearer 与二维码凭据；配对文件没有有效 `apiToken` 时回退 `config.authToken`。setup 首次保存会把 `authToken` 种入配对文件（旧手机继续可用）；`rotateApiToken:true` 生成新的 64 hex token 并立即撤销旧 token；不带 rotate 的重新保存保留现有 token。密钥不写日志、不入库。 |
| `conversationContext` | `"last_user"` | `last_user`：只发送最后一条用户消息（历史/system/assistant 全部丢弃）；`bounded`：在最后一条用户消息前附带最近最多 6 条历史 user/assistant 文本作为上下文（助手 `a2ui/1` 信封解码为朗读文本，不重放原始 JSON；system/developer/tool 始终忽略；单条历史 ≤1500 字符、总上下文 ≤6000 字符）。当前 F300 desktop profile 使用 `bounded`。 |
| `frpcBinaryPath` | `""` | 可选：Agent 侧 `frpc` 可执行文件绝对路径。留空（默认）时插件不管理 frpc，需自行运行 Agent 侧 frpc（现有部署方式）。非空时插件从配对凭据生成 `<配对文件去.json>.frpc.toml`（含 frps token/secretKey，POSIX 0600/Windows 用户 profile ACL），以 `frpc -c <生成配置>` 启动并托管子进程：启动/重新保存配对后同步、异常退出 3 s 后自动重启、插件停止时终止；仅支持现有 frps 的 stcp 代理（name=serverName、localIP 127.0.0.1、localPort=桥 port）。要求 DSH 进程持续运行（非 Windows 服务）。 |
| `workspacePath` | `""`（使用 `~/Documents/声谈`） | 声谈语音会话的 DSH 工作区目录。支持绝对路径或 `~/…`；留空用默认 `~/Documents/声谈`。配对文件中的 `workspacePath`（由「声谈配对」设置表单填写）优先于本配置。请求前自动创建目录、通过 `ctx.workspaceRegistry.create(path,title)` 注册/复用工作区，以 `meta.cwd=workspace.path` 创建会话并在创建后 `attachSession(sessionId)`，因此会话出现在 DSH 的该工作区下；不再落到 desktop profile 目录或 `_no-cwd`。目录不可用返回 503 `workspace_unavailable`（不静默回退）。 |
| `workspaceTitle` | `"声谈"` | 工作区显示标题（仅新建工作区时使用；已存在工作区保留原标题）。≤64 字符。 |
| `provider`、`model` | 未设置 | 可选路由覆盖，必须成对配置；未配置时实时读取 `ctx.agentDefaultModel.currentSelection()`。 |
| `reasoningEffort` | 未设置 | 可选推理强度；未覆盖路由时覆盖默认路由的强度，显式配置的 provider/model 对不继承旧路由的推理强度。 |

覆盖示例：`config: { port: 11436, provider: deepseek, model: deepseek-chat }`。

## 请求与回复约定

- `messages` 必须包含至少一条 `user` 消息，桥接只读取**最后一条**用户消息。其 `content` 可为字符串，或 `{type:"text", text:"..."}` 文本片段数组；多个片段以换行连接。缺失或空白提示词返回 400。
- 不重放缓历轮次，忽略请求中的 system、developer、assistant、tool 消息；DSH Agent 仍使用自身正常的运行时提示。默认 `allowHostTools:false` 时，该桥接专属 Agent 不会看到任何继承的 Host 工具，Host 中其他会话不受影响。
- 成功响应的 `message.role` 为 `"assistant"`，`content` 为字符串，`finish_reason` 为 `"stop"`（达到输出上限时为 `"length"`）。字符串是紧凑 JSON，结构与英文文档一致：`f300:"a2ui/1"`、`speak`、一个 `version:"1.0"` 的 `createSurface`，其中 `surfaceId` 为 `dsh-<uuid>`、`catalogId` 为声谈语音目录，根组件为 `VoiceReply`（`label:"声谈 · DSH"`、`meta:"DSH · <provider/model>"`、`tone:"calm"`、`text`、`duration:"0:00"`、`playing:false`、`playLabel:"重播"`、`playAction.event.name:"replay_reply"`）。
- `speak` 与组件的 `text` 都是经过裁剪的真实助手最终文本。引号、换行、Markdown 均由 JSON 序列化转义，不会拼出非法 JSON。
- 只统计已提交的 `assistant/message` 文本块；推理块、临时流式尝试、工具输出、用户输入和错误片段都不会冒充助手回复。
- 错误格式为 `{"error":{"message","type","param":null,"code"}}`：格式错误的 JSON 或无效请求返回 400，未知路径 404，方法错误 405，请求体过大 413，并发或供应商限流 429，桥接或供应商超时 504，模型轮次失败或未完成 502，桥接/运行时故障 500 或 503。不会回显原始上游错误或密钥；诊断日志仅记录安全的状态、错误码和会话标识。

## 会话复用与工作区选择（Round 60）

- `POST /v1/chat/completions` 可选请求头：`X-F300-Session-Id` 通过 `ctx.agents.resume` 恢复已持久化的 DSH 会话，只提交本次新的用户文本（不再注入 `conversationContext` 历史），响应的 `X-DSH-Session-Id` 为实际会话 id；恢复失败（会话不存在/运行时不支持）时在所选或默认工作区新建会话、使用正常上下文提示，并返回 `X-F300-Session-Reset: 1` 让客户端覆盖旧 id。`X-F300-Workspace-Id` 仅对新建会话生效（`meta.cwd`=所选工作区并 attach）；恢复的会话保持原工作区。
- 选择 API（与 chat 相同的每设备 Bearer）：`GET /shengtan/workspaces` 返回 `{status, default:{title,path}, workspaces:[{id,title,path,sessionCount,isDefault}]}`；`POST /shengtan/workspaces`（JSON `{path,title?}`，≤8 KiB）校验绝对路径/`~/`、`mkdirSync` 并 `workspaceRegistry.create(path,title)`，返回 `{workspace}`；`GET /shengtan/sessions?workspaceId=…` 返回该工作区（省略时取当前「声谈」工作区）最多 50 条会话的 `id/title/createdAt/updatedAt/cwd`（标题来自 `sessionQuery.readTitle`，失败时回退“会话 <shortId>”；不返回消息正文），未知工作区返回 404 `workspace_not_found`。
- F300 App：`OpenAiClient.chatWithSession` 发送 `X-F300-Session-Id`/`X-F300-Workspace-Id` 并读取 `X-DSH-Session-Id`/`X-F300-Session-Reset`；`AgentSessionStore` 按 Agent 私有保存 session/workspace id；`MainActivity` 在发送时携带已存会话 id、成功后保存返回值、“新建对话”清除当前 Agent 的会话 id（工作区保留）。旧桥不识别这些头时仍可工作（每轮新建并覆盖 id）。原生工作区/会话浏览与选择 UI（Phase C）尚未实现；真实生效需重载 DSH 插件。
- `GET /shengtan/sessions/{id}/messages`（Round 63，Bearer）：只读会话记录。会话必须归属某个已登记工作区（否则 404 `session_not_found`）；通过 `sessionQuery.readSession(id)` 读取 `events`，只返回 `user/message` 与 `assistant/message` 的文本（复用 `historyMessageText`，忽略 system/tool/assistant-attempt），每条上限 4,000 字符，保留最新 40 条并带 `truncated`；`title` 取 `readTitle`，失败回退 `会话 <shortId>`；服务不可用 503 `session_unavailable`。用户文本经 `sanitizeTranscriptUserText` 清洗（截断前）：剥离尾部 `<system-reminder>` 注入、纯 reminder 跳过；若为桥接 bounded-context 提示（以 `BOUNDED_CONTEXT_PREAMBLE` 开头）只取最后一个 `\n\n用户：` 之后的实际话语；`assistant/message` 仅取 `text` 块（纯 reasoning/tool-call 跳过）。零文字会话返回 `messages: []`，F300 显示「暂无可显示的文字记录」且不替换当前对话。F300 端 `DshWorkspaceClient.fetchTranscript` 再取最新 20 条载入本地对话。R165 增加 `total`（截窗前全部净化文字消息数）与 `returned`（`messages.length`），让只读客户端说明更早有多少条未加载；`truncated` 仍为 `total > returned`。R166 增加可选 `limit`（1..40，默认40）与 `before`（净化后按时间顺序列表的排他结束索引，缺省=total，钳制0..total）：`start=max(0,end-limit)`，`messages=all.slice(start,end)`，响应补 `start,end,hasOlder,hasNewer`。R167 增加可选 `role=user|assistant`（省略=全部）：在已净化列表上先角色过滤再计算total/游标，响应 `filter:'all'|'user'|'assistant'`，其他role值→400 `invalid_role`。无参数默认仍返回最新一页。接口仍严格只读 GET，没有编辑/删除/重试端点。

## 限制与运维说明

- **每个请求新 DSH 会话 + 可选有界文本上下文。** 每个请求仍创建全新 DSH 会话且只返回该轮最终文本；不是完整 Chat Completions 实现（不支持流式/`"stream":true` 返回 400、工具/函数调用、多模态片段、`n`/logprobs）。`conversationContext:"last_user"`（默认）只发送最后一条用户消息；`"bounded"` 会在提示前附上最近最多 6 条 user/assistant 文本作为上下文（助手 `a2ui/1` 信封解码为朗读文本；system/developer/tool 消息始终忽略；单条 ≤1500 字符、总长 ≤6000 字符）。这使 F300 在其保存的最近 12 条消息窗口内可进行追问，但 DSH 自身系统提示仍来自 Host（F300 的 `systemPrompt` 不转发）、更早轮次会被截断、提示 token 随历史增长。
- **真实会话、真实计费与数据。** 每个请求都会在默认模型上创建新的 DSH 会话并消耗供应商额度。每个会话带显式 `meta.cwd`（声谈工作区）并 attach 到该 DSH 工作区，可在 DSH 侧栏按工作区查看/打开；当前仍是每轮一个新会话，所以工作区会话数会随语音轮次增长（后续计划：一段 F300 对话复用一个可恢复的 DSH 会话，并在 F300 端提供工作区/会话选择，见 `docs/workspace-session-design.md`）。已完成的会话会保留在 DSH 会话存储中，桥接不会删除；提示词与回复因此会存于该存储。不要发送你不愿放入普通 DSH 会话的密钥或敏感数据。
- **默认关闭工具。** 未显式设置 `allowHostTools:true` 时，所创建的 Agent 保留正常 DSH 提示词，但没有继承工具，因此只做单轮对话回复，不能通过桥接运行代码、读取文件或使用电脑控制。如果运维方显式启用 `allowHostTools:true`，所创建会话会保留 Host 已配置的工具和权限：提示词可能让模型调用代码/电脑操作、文件系统或 shell 工具，产生大量额外轮次、消耗更多额度并读取或更改数据。开发期间，未限制工具的简单中文冒烟提示词确实让真实 Agent 多次调用工具，并最终耗尽首个时间预算。默认受限模式下，只有在受信任的提示词与部署中才应启用工具，并监控费用和副作用。
- **可选 Bearer 认证 + Host/Origin 防护，但仍无 TLS。** 默认仅绑定回环；配置 `authToken` 后 chat completions 需要 `Authorization: Bearer`，`/health` 保持开放用于 F300 探测。默认接受回环 Host（含 visitor 端口），拒绝非回环 Host 和任何未列入 `allowedOrigins` 的 `Origin`（原生 F300 不带 Origin）。桥本身仍只提供明文 HTTP，跨主机加密依赖 frp stcp/TLS；不要把 `host` 改为非回环地址，除非已配置 `allowedHosts` 且有额外网络层保护。
- **配对设置路由（Host 端，Round 19）。** `POST /shengtan/pairing/setup` 注册在 DSH WebServer（`auth:'required'`，与配对弹窗同源会话；拒绝跨源 Origin，接受同源或 `allowedOrigins`）。输入 `agentId`/`name`/可选 `serverName`/`frpsAddr`/`frpsPort`/`frpsToken`/可选 `bindPort`/`ttlSeconds`/可选 `fingerprint`；省略 `fingerprint` 时由 Host 连接 `frpsAddr:frpsPort` 读取 TLS 叶证书 SHA-256（6 s 超时），自动生成 `secretKey` 与（当 `authToken` 为空时）`apiToken`，原子写入配对文件（目录 0700、文件 0600 尽力而为）。重复保存保留既有 `apiToken`（已配对手机继续可用）并轮换 `secretKey`；响应不回显任何密钥。**DSH 客户端表单（v1.2.0，Round 20）**：配对弹窗收到 `pairing_not_configured`（无配对文件）时直接显示设置表单；其他错误提供「重新配置」按钮。字段：Agent 名称、Agent ID、可选 frpc 代理名、frps 地址/端口、frps 登录 token（默认 `type=password`/`autocomplete=new-password`，旁边「显示/隐藏」按钮可临时切换为明文并更新 `aria-pressed`；Round 21 加入）、本机回连端口；必填项带 `required`、标签 `htmlFor` 与提示 `aria-describedby`；表单 `noValidate` 由 Host 统一校验并把中文错误内联显示在 `role=alert` 区域。提交成功清空 token 状态并自动 `load()` 刷新二维码；Tab 焦点循环包含 input。真机 DSH 实测：无配对文件时表单渲染；空提交触发真实路由 400 并显示“配对设置无效：frpsAddr”且不写盘；恢复真实配置后弹窗仍显示既有 DSH-LOCAL 二维码。**Round 21 成功提交实测**：临时配对文件 + 合成值（Agent `ROUND21-TEST`/`Round21 向导测试`/`round21-proxy`、frps `121.9.219.163:50193`、合成 token）填写并点保存 → 浏览器同源 POST 成功 → 弹窗显示新 Agent 文本与 `声谈配对二维码：ROUND21-TEST`；临时文件含 64 位 secretKey、ttl 604800、自动探测指纹 `3A19AB44…`（profile authToken 非空故不写 apiToken）；`/pairing/invite` 转为 ok/ROUND21-TEST；随后删除临时文件并恢复真实配对路径，真实配对文件 SHA-256 前后一致 `37FF2C22…`，`/health` v1.2.0、邀请恢复 DSH-LOCAL。证据 `round21-setup-submit-live.json`。Agent 侧 frpc 仍需单独运行；未用生成的临时二维码实际扫码。 **可选托管 Agent 侧 frpc（Round 27）**：配置 `frpcBinaryPath` 后，Host 从配对记录生成 `*.frpc.toml` 并 `spawn(frpc, ['-c', cfg])`；setup 保存后自动 `syncManagedFrpc()`（凭据/代理变化会重启子进程），子进程异常退出 3 s 后重启，插件 stop 时 `kill()`；`frpcBinaryPath` 为空时行为不变（不创建配置、不启动子进程）。live 实测见 `round27-managed-frpc-live.json`（临时配对文件、代理 `f300-r27-managed`、桥端口 19137）：初始登录成功、生成配置含 serverAddr/serverPort/auth.token/proxy name/stcp/secretKey/localPort=19137；杀掉首个 frpc → 3 s 后新 PID 重启并重新登录；停止插件后子进程退出（仅余原有 17800/25120 两个 frpc）；未启用 profile 的该选项（默认空），现有外部 frpc PID 17800 未受影响。
**Round 25 token 轮换（实测）**：设置表单新增「重新配置 / 轮换」入口（已配置二维码视图可见）与「轮换 API token（撤销已配对设备）」复选框；Host `rotateApiToken:true` 生成新 64 hex `apiToken`（优先于 `config.authToken`），旧 token 立即 401。live DSH 实测：临时配对文件 + 合成值（`ROTATE25`/`Rotation Test 25`/`rotate25-proxy`），勾选轮换后保存 → 临时文件 `apiToken` 为新 64 hex 且不等于旧 profile token → 旧 token chat **401**；新 token chat **200/`新令牌`**（1.57 s，真实 DSH）；删除临时文件并恢复真实配对路径后旧 token 恢复 **200/`恢复旧令牌`**（2.28 s），真实配对文件哈希不变。证据 `round25-rotation-live.json`；桥单测 15/15（新增 seed/rotate/revoke 用例）。
- **DSH 内配对 UI（v1.1.0）。** Client 在对话输入区下方注册「声谈配对」入口，点击后在 `shell.overlay` 根覆盖层显示居中模态对话框（二维码、Agent 名/ID、端口、有效期倒计时、安全指纹、刷新；支持 Esc/遮罩关闭、Tab 焦点循环、背景滚动锁定）。Client 只请求同源 `GET /shengtan/pairing/invite`（Host 注册在 DSH WebServer 上，`auth: required`，沿用 DSH 浏览器会话），不跨域访问桥端口，也不需要 CORS。桥端口上另有直接 `GET /pairing/invite`（受 Host/Origin 守卫保护）供本机工具/测试。二维码含长期 `frpsToken`/`secretKey`/`apiToken`，仅应在本机显示，勿截图外传；`ttlSeconds` 只限制二维码有效期，不是一次性兑换。
- **固定展示字段。** `duration:"0:00"`、`playing:false`、`tone:"calm"` 和重播动作是协议要求的固定 VoiceReply 展示元数据；桥接不合成音频，也不测量语音时长。它始终输出 `VoiceReply` surface，不会要求模型生成任意 A2UI 组件。
- **模型行为。** 回复质量取决于所配置的供应商/模型是否可用。供应商失败、限流、取消或超时都按上述状态返回错误，绝不以固定回复兜底。若轮次结束却没有非空助手文本，返回 502。
- **生命周期。** 停用、重载或以其他方式销毁插件时，会停止接受连接、取消进行中的桥接请求、等待相关 Agent 句柄销毁、关闭服务器套接字，已持久化的会话日志则保留。关闭时最多等待进行中的句柄 15 秒，之后会强制关闭剩余套接字。重启插件不会恢复旧会话，每个请求仍会创建新会话。
