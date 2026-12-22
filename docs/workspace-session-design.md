# 声谈 × DSH：工作区与会话设计（问题、根因、分阶段完善）

## 1. 现象与根因（2026-12-22 实测）

- 声谈经 DSH 桥接插件（`tools/dsh-a2ui-bridge`）接入后，新建的 DSH 会话没有工作区：`~/.dsh/sessions/_no-cwd` 下累计 30 个会话（最近一次为当天 09:34），`~/.dsh/storages/workspace.json` 里只有 `default-workspace` 与 `F300` 两个工作区，没有任何声谈会话被归入工作区。
- 根因在桥接层，而不是 DSH 没有工作区能力：
  1. `runCompletion()` 调 `ctx.agents.create({ sessionId, agentOptions, signal })` 时**没有传 `meta.cwd`**；DSH 的 `agentLoop.create(id, options, meta)` 只能记录“无原始目录”的会话，`workingDirectory.defaultDirectory` 回退到部署/配置目录（desktop profile：`C:\Users\guowe\.dsh\profiles\desktop`），因此界面上看起来默认工作区在 desktop 配置目录。
  2. 桥接直接调 `ctx.agents.create`，**绕过了 `ctx.workspaceRegistry` 的 `create/resolveByPath` 与 `workspace.attachSession(sessionId)`**。DSH 的 `Workspace.sessionIds` 只认显式 attach 的会话；没有 attach 的会话不会出现在任何工作区的会话列表里。
  3. 桥接每个语音请求都创建全新 DSH 会话（`session-<uuid>`），没有 F300 会话 ↔ DSH 会话的持久映射；F300 端只有“新建对话/重播”和本机草稿，没有工作区/会话列表接口，也没有选择入口。
- 结论：用户看到的是“无 cwd 的临时会话 + 回退到 profile 目录 + 未归入工作区 + 每轮新建 + 客户端无入口”的叠加结果，确实是产品设计缺口，不是合理默认。

## 2. 已落地（Phase A，本轮代码）

目标：**先让声谈会话落在明确、可见、可管理的 DSH 工作区里**，消除 profile 目录默认值。

- 桥接配置新增：
  - `workspacePath`（默认 `~/Documents/声谈`；支持 `~/…` 或绝对路径）；
  - `workspaceTitle`（默认 `声谈`）。
- 配对文件可选 `workspacePath`；DSH「声谈配对」设置表单新增「声谈工作区目录（可选）」字段（留空使用默认），保存时校验/创建目录并写入配对文件（0600）。
- 每次请求前 `prepareWorkspace()`：`mkdirSync(path,{recursive:true})` → `ctx.workspaceRegistry.create(path, title)`（已存在则复用；返回 canonical path）→ `ctx.agents.create({ ..., meta: { cwd: workspace.path } })` → `workspace.attachSession(handle.agent.id)`。工作区注册失败时降级为显式 `meta.cwd`（仍不落到 profile 目录）；目录不可用返回 `503 workspace_unavailable`，不静默回退到 desktop 配置目录。
- `/health` 增加 `workspace: { title, path }` 便于客户端/运维确认当前工作区。
- 测试：`bridge-unit.mjs` 新增“voice sessions run in the explicit workspace cwd, register/attach there, and expose it in /health”；现有 16 项 + 新增 1 项 = **17/17 通过**。
- 生效条件：DSH Desktop 需重新加载/重启该 Host 插件后才会运行新代码（本轮未重启正在承载会话的 DSH Desktop；代码与单测已就绪，live `/health` 仍为旧进程输出）。

### Phase A 之后用户在 DSH GUI 能看到什么

- 首次语音请求后自动出现标题为「声谈」的工作区（默认 `Documents/声谈`，可在配对设置中改成已有目录/新目录）；每个语音会话被归入该工作区，可在 DSH 侧栏按工作区查看/打开/切换。
- 仍存在的不足（下一阶段解决）：每个语音请求仍是一个新 DSH 会话，工作区会按“每轮一个会话”累积；F300 声谈 App 内仍没有工作区/会话浏览器，也无法把某条 DSH 会话选回来继续。

## 3. 目标设计（Phase B/C，建议接下来重点实施）

### 3.1 会话模型：一轮一会话 → 一段 F300 对话一个 DSH 会话

- F300 的 `ConversationStore` 生成/持久化 `conversationId`（“新建对话”换新 ID；草稿/历史不变）。请求头带 `X-F300-Conversation-Id`。
- 桥接维护 `conversationId → { dshSessionId, workspaceId }` 映射（桥接私有状态文件，0600；不写入配对文件）。
  - 首次请求：按当前选择的工作区创建 DSH 会话（`meta.cwd` + attach），发送用户消息，记录映射。
  - 后续请求：对已存在的 DSH 会话用 `ctx.agents.resume({ resumeSessionId, agentOptions, setup })`（或 DSH 官方 session-controller 的继续接口）恢复，只发送**新的**用户消息；不再重复注入 `conversationContext` 文本（DSH 自己保留历史），避免双份上下文/重复计费。
  - 超时/取消/恢复失败：保留映射但标记不可用；下次可新建会话并 attach 到同一工作区，不静默丢历史。
- 好处：一个 F300 对话在 DSH 工作区里是一条完整会话，可查看/选择/继续；会话列表不再被单轮碎片淹没。
- 需先验证：`ctx.agents.resume`/session-controller 的精确契约、恢复后的 `whenIdle`/事件读取/用量归属、与 `conversationContext` 的兼容、超时/取消清理；补桥接单测与真实 DSH 冒烟。

### 3.2 工作区与会话 API（桥接，沿用每设备 Bearer 鉴权）

- `GET /shengtan/workspaces`：`[{ id, title, path, status, sessionCount, isDefault }]`（来自 `workspaceRegistry.list()` + 当前配置）。
- `POST /shengtan/workspaces`：`{ path?, title? }` → 校验/创建目录 → `registry.create(path,title)`；返回新工作区。默认路径规则同 Phase A。
- `GET /shengtan/sessions?workspaceId=…`：`[{ id, title, updatedAt, preview, attachedToWorkspace }]`（来自 `workspace.sessionIds`/session header/投影，限制条数与长度；不返回密钥）。
- `POST /shengtan/sessions`：`{ workspaceId }` → 显式新建会话（供“新对话”预创建）。
- `POST /shengtan/sessions/{id}/resume` 或 `PUT /shengtan/active`：切换当前 F300 Agent 的活跃会话；也可通过请求头 `X-F300-Session-Id` 指定单次会话。
- 不暴露 `apiToken`/`secretKey`/`frpsToken`；路径与标题清洗；只允许 loopback/隧道 Bearer；限制请求体与频率。

### 3.3 F300 App UI（重点补齐）

入口建议：Agents 页顶部/卡片区新增「工作区与会话」按钮，或主界面 Agent 胶囊旁显示当前工作区/会话名，点击进入管理页。页面分两段：

1. **工作区**：当前工作区高亮（标题 + 路径）；列出 DSH 工作区；点选切换（下一次请求/新会话使用）；「新建工作区」→ 输入标题与目录（默认 `~/Documents/声谈` 或 `~/Documents/声谈-<名称>`），确认后调用 `POST /shengtan/workspaces` 并选中。
2. **会话**：当前工作区的会话列表（标题、时间、预览、当前标记）；点选 → 恢复/切换，主界面显示该会话最近回复并可重播；「新建会话」清空当前 F300 对话并创建新 DSH 会话；支持“查看历史”（拉取该会话的 user/assistant 文本，只读回放，不在 F300 本地重写 DSH 历史）。
3. 状态与错误：桥接不可用/工作区缺失（`workspace_unavailable`）/会话不可恢复时显示明确原因与重试；切工作区/会话时停止当前播报/发送并保留草稿（与现有“新建对话”保护一致）。
4. 无障碍：所有新控件 48dp、沿用 TE 字体/字号/对比度/`FontScale`，列表项可 TalkBack 朗读；大字体与 xlarge 走现有测试矩阵。

### 3.4 DSH 配对弹窗（辅助入口）

- Phase A 已加「声谈工作区目录」字段；后续可显示当前工作区标题/路径与会话数，提供“打开 DSH 工作区查看会话”的提示，不在配对弹窗内做完整会话管理（交给 DSH 侧栏与 F300 管理页）。

## 4. 分阶段与验收

| 阶段 | 内容 | 验收 |
|---|---|---|
| A（本轮代码完成，待 DSH 重载 live 验证） | 显式 `meta.cwd` + `workspaceRegistry.create` + `attachSession` + `/health.workspace` + 配对工作区字段 + 单测 | bridge-unit 17/17；DSH 重载后新语音会话出现在「声谈」工作区，`_no-cwd` 不再新增；F300 语音正常、健康检查含 workspace |
| B（下一轮优先） | 会话映射/恢复（一段 F300 对话一个 DSH 会话）+ 工作区/会话 API + 单测/真实 DSH 冒烟 | 同一 F300 对话多轮只产生 1 条 DSH 会话；新建对话产生新会话；列出/选择/恢复可用；token/取消/超时正常 |
| C | F300「工作区与会话」页面 + 主界面当前工作区/会话显示 + 会话历史只读查看 | 真机可新建/切换工作区、查看/选择/恢复会话；切回后语音走所选会话；xlarge/TalkBack 可读；E2E 证据 |
| D | 旧 `_no-cwd` 声谈会话处理说明/可选归档；运维文档 | 文档说明旧会话不自动迁移；不破坏历史；清理策略明确 |

## 5. 明确不做/边界

- 不把 `~/.dsh/profiles/desktop` 当默认工作区，也不静默回退到它；默认是 `~/Documents/声谈`，可在配对设置/插件配置中改。
- 不在 F300 本地伪造/重写 DSH 会话历史；DSH 会话存储仍是唯一事实来源，F300 只做选择/只读展示。
- 不修改 DSH profile 的 `package.json`/`cordis.patch.yml`；桥接仍是已安装的本地 bundle（junction），DSH 重载后生效。

## 6. Round 60 进展（Phase B 后端 + 自动会话续聊已完成；UI 待做）

- **桥接（已实现，20/20 bridge-unit）**：`X-F300-Session-Id` → `ctx.agents.resume`，只发送新用户文本；按 followup 前的基线切分事件，usage/终态只统计本轮；恢复失败回退新会话（正常上下文提示）并返回 `X-F300-Session-Reset: 1`。`X-F300-Workspace-Id` 让新会话在所选工作区创建并 attach；`GET/POST /shengtan/workspaces`、`GET /shengtan/sessions?workspaceId=` 提供工作区列表/创建与会话列表（标题来自 `sessionQuery.readTitle`，最多 50 条，不含正文）。均要求每设备 Bearer。
- **F300 App（已实现，JVM 41 suites / 176 tests）**：`OpenAiClient.chatWithSession` 发送 `X-F300-Session-Id`/`X-F300-Workspace-Id`、读取 `X-DSH-Session-Id`/`X-F300-Session-Reset`；`AgentSessionStore` 按 Agent 保存 session/workspace id；`MainActivity` 发送时带已存 session id、成功后保存返回 id、“新建对话”只清当前 Agent 的 session（保留工作区）。**效果**：同一 F300 对话的后续语音轮次会恢复同一个 DSH 会话（不再每轮新建），在 DSH 工作区里表现为一条连续会话；新建对话产生新 DSH 会话。
- **尚未实现（下一轮重点 Phase C）**：F300 原生「工作区与会话」页面（工作区列表/切换/新建；会话列表/选择/新建/恢复；只读历史回放——需新增会话消息 API）；主界面显示当前工作区/会话。桥接与 App 的自动续聊路径需在 DSH 重载插件后做真实语音 E2E。
- **兼容**：未重载的旧桥忽略新请求头，App 仍能工作（每轮新建并覆盖 id）；新 API 在旧进程返回 404。

## 7. Round 63 进展（Phase C 已完成：原生工作区/会话 UI + 只读记录 API + 历史载入）

- **桥接**：新增 `GET /shengtan/sessions/{id}/messages`（Bearer）：会话必须已归属某工作区；`sessionQuery.readSession(id)` 读取 `events`，只返回 `user/message` 与 `assistant/message` 的文本（忽略 system/tool/assistant-attempt），单条 ≤4,000 字符、最新 40 条、`truncated` 标志；标题 `readTitle` 回退 `会话 <shortId>`；未知/未归属 404 `session_not_found`。bridge-unit 22/22。
- **App**：`DshWorkspaceClient`（OkHttp，绑定 Agent 的本地 visitor 源 + Bearer；工作区/会话/记录/创建工作区；MockWebServer 3 项）；`TeWorkspaceActivity`（工作区列表/当前/默认/切换、新建工作区对话框预填名称与 `~/Documents/声谈-MMdd-HHmm`、会话列表/当前标记、点选会话确认→拉取记录→替换本地 `ConversationStore` 最新 20 条→保存 session/workspace→请求主界面重载、新建会话清 session+本地对话保留工作区、旧桥 404 错误卡+重试）；`TeAgentsActivity` 当前 Agent 下新增「工作区与会话」48dp 入口；`MainActivity.onResume` 消费 `AgentSessionStore` 重载标志，清草稿/撤销栈并 `restoreConversation()`，提示已切换/已新建。
- **语义**：选择会话 = 只读载入其历史到本地对话并设为当前 DSH 会话（下一条语音 `X-F300-Session-Id` 恢复该会话，仅发新用户文本）；不修改/删除 DSH 会话；切换工作区会清除当前 session（下一条语音以 `X-F300-Workspace-Id` 在该工作区新建）；新建会话清除当前 session 与本地对话但保留工作区。仅显示已归属工作区的会话，旧 `_no-cwd` 不列出。
- **验证**：JVM 43 suites / 182 tests、bridge 22/22、gate 43/43；真机 xlarge 通过临时 mock 桥（同合同，`adb reverse tcp:18102 tcp:18081`）验证：入口→列表→选会话确认→4 条历史回主界面→新建工作区（预填默认值一键创建）→新建会话清空；旧桥 404 时显示旧版错误卡。证据 `verification/audit-2026-12-21/round63-*`。
- **仍未做/下一轮**：真实 DSH Desktop 仍是旧桥进程（`/shengtan/workspaces` 404、`timeoutMs=120000`），需重载插件或重启 Desktop 后做真实工作区/会话/记录/续聊 E2E；自定义工作区名/路径需硬件输入（无语音填表）；会话记录无工具/系统/推理内容，不提供搜索/分页/删除；F300 主界面未显示当前工作区/会话名（仅状态提示/列表「当前」）；Phase D（如多端同步/更多管理）未开始。

## 8. Round 64 进展（真实 DSH 激活 + live E2E + 真实记录修复）

- **live 激活**：`plugin_manager set_plugin` 对 `include:shengtan-a2ui-bridge` 先 disabled 再 enabled（`application=applied`），未重启 DSH Desktop；`/shengtan/workspaces` 无认证由 404→401，`/health` ok/v1.2.0；live 桥现运行当前代码（22/22）。
- **真实记录清洗**：原始 DSH `user/message` 含桥接 bounded-context 前缀与独立 `<system-reminder>` 注入；`sanitizeTranscriptUserText` 在 4,000 字符截断前剥离尾部 reminder、取最后一个 `\n\n用户：` 后的实际话语、跳过纯 reminder；`assistant/message` 仅取 `text` 块，纯 reasoning/tool-call 跳过。真实验证 `ac7417ad`/`460384b2`/`3c9f7cd7` 均只返回实际话语与助手文本；bridge 记录测试改为真实形态 → 22/22。
- **frp 隧道 EOF 修复**：`DshWorkspaceClient` 复用 keep-alive + 禁用重试导致经 STCP visitor 载入记录 `unexpected end of stream`；改为移除禁用重试并对 UI API 请求 `Connection: close`；真机载入真实会话成功。MockWebServer 3/3。
- **零文字会话**：`TeWorkspaceActivity.selectSession` 对空 `messages` 显示「该会话暂无可显示的文字记录（可能只有图片、工具调用或尚未产生回复）；当前对话未被替换。」并滚到顶部；错误卡同样滚到顶部；不清空本地对话/session。
- **真实 E2E**：真实工作区 声谈 `3789441b-…`（13 会话）/F300 `81726ac0-…`（8）/default-workspace `0cc1b76a-…`（1）；真实聊天 `X-F300-Workspace-Id` → `session-01fbbff6-…`（200，1.4 s，VoiceReply「实时续聊验证通过。」）；`X-F300-Session-Id` → 同 id、无 reset、回复「第二轮续聊成功。」（1.1 s）；记录 4 条 UAUA 干净文本；真机载入真实会话 2 条、新会话 4 条历史，最后「新建会话」清空并保留真实工作区 id。证据 `verification/audit-2026-12-21/round64-*`。
- **仍未做**：真实 PTT 语音轮次（ASR→粘性 session→resume→TTS）复测；真实 DSH 的 UI「新建工作区」；纯图/工具会话的图片/工具输出展示（当前只读文本）；验证会话保留在声谈历史（未删除）；standard 字号/instrumentation 未跑。

## 9. Round 67 进展（历史 `_no-cwd` 测试会话迁入正式声谈目录）

- **背景**：正式声谈工作区 `3789441b-a371-4f84-b382-4557952168c4` 位于 `C:\Users\guowe\Documents\声谈`，原有 13 个会话；`~/.dsh/sessions/_no-cwd/` 还留有 30 个 2026-12-18～12-22 的旧声谈测试会话（无 `cwd`、未归属工作区）。用户要求迁入正式声谈目录。
- **迁移**（`verification/audit-2026-12-21/round67-migrate-legacy-sessions.cjs`，备份 `.cache/legacy-migration-backup/`）：
  - 每个 `session.v4.jsonl.zstd` 仅重写第一个 zstd frame（header 加 `"cwd":"C:\\Users\\guowe\\Documents\\声谈"`），后续事件帧逐字节保留；30 个目录从 `_no-cwd/` 移到官方项目目录 `--C-Users-guowe-Documents-~58F0~8C08--/`；projcache `record.identity.cwd` 补官方路径。
  - live registry：临时维护路由更新内存 header/path 缓存 → `attachSession` + `insertSessionBefore(id, undefined)`；最终 `workspace.json` 为原 13 个 + 迁移 30 个（新→旧）= 43；临时路由已移除、桥接已重载，产品代码无改动。
- **验证**：43 个日志逐帧解压 1071 事件 0 错误；live `/shengtan/sessions` 43 个、迁移标题真实；`session-18415955-…` 记录读取 2 条；`session-3b24749e-…` 带 `X-F300-Session-Id` 真实续聊成功（同 id、无 reset、记录 2→4 条）；真机 `工作区与会话` 显示「声谈，43 个会话」并可见迁移后的旧标题；当前会话 `session-01fbbff6-…` 未变。
- **边界/后续**：DSH 桌面 UI 若缓存旧列表需刷新/重开；历史助手正文中旧 desktop 路径文字保持原样；两个原有空会话仍无标题；仅 1 个迁移会话做真实续聊；无 APK 改动，沿用 Round66 产物；备份留在本地 `.cache/legacy-migration-backup/`（未入库）。
