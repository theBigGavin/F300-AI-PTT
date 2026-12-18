# 声谈 × A2UI v1.0 设计原型

依据：[A2UI Step-by-Step Walkthrough](https://a2ui.org/quickstart/step-by-step/)、[Catalogs](https://a2ui.org/concepts/catalogs/)、[v1.0 Basic Catalog Guide](https://a2ui.org/specification/v1.0-basic-catalog-implementation-guide/)。

## 分工：固定 App 壳 vs Agent Surface

A2UI 的核心不是一套皮肤，而是把界面拆成两类：

| 层 | 谁负责 | 声谈中的内容 |
|---|---|---|
| App 壳 | App 代码，固定不变 | 状态栏、品牌页头、用户原话气泡、草稿 Dock、硬件键图例 PTT/A/B、录音覆盖层、设置页 |
| A2UI Surface | 本地/云端 Agent 按 Catalog 动态组合 | 助手回复 `VoiceReply`、可写入草稿的 `DraftProposal`、后续可扩展的翻译/摘要/选项卡 |

App 不渲染模型给的 HTML/CSS/脚本，只渲染 Catalog 中声明过的组件。Agent 只能决定“这次回答用什么组件、什么文案、什么动作”，不能改变固定壳、发送按钮或自动写入草稿。

## 文件

- `catalog.json`：声谈专用 A2UI v1.0 Catalog。从官方示例的 Basic Catalog 派生，保留 Text/Row/Column/List/Card/Button/Icon/Divider/TextField/ChoicePicker 等基础组件，新增 `VoiceReply` 与 `DraftProposal`。
- `messages.json`：真实的 A2UI v1.0 `createSurface` 消息，包含 `conversation`、`draftProposal`、`shortReply` 三个场景。
- `messages.js`：同一份消息供 file:// 原型读取的脚本包装。
- `renderer.js`：极简原型渲染器：解析 `createSurface` 扁平组件表，映射到声谈的原生风格组件；点击 Button 发送 A2UI action。
- `prototype.css`：App 壳与两个自定义 Surface 的视觉实现。
- `conversation.html` / `draft-proposal.html`：480×800 原型页面，可用浏览器直接打开；`conversation.png`、`draft-proposal.png` 为渲染结果。

## 声谈 Catalog 的自定义语义组件

### `VoiceReply`

普通回答统一用它，不允 Agent 每次自己拼头像、标题、播放条。

属性：`label`、`meta`、`tone`（calm / mint / warm）、`text`、`duration`、`playing`、`playLabel`、`playAction`、`actions`。

渲染：蓝绿渐变头像 + 声谈名称 + “本机 · 离线回复”胶囊 + 正文 + 内嵌播报条。播放按钮点击后发送 `replay_reply` action，由 App 调 `:tts` 服务重播；Agent 不直接操作 AudioTrack。

### `DraftProposal`

当用户要求起草、改写、翻译、润色时使用。它只提出草稿，不发送。

属性：`title`、`note`、`text`、`actions`。`actions` 必须包含两个标准 `Button`：

- `写入草稿`：`insert_draft`，`mode=append`
- `替换选区`：`insert_draft`，`mode=replace`

渲染：暖橙软卡 + 建议文本 + 两个确认动作；原型中点击“写入草稿”会把建议文本填入底部草稿 Dock，但仍需按硬件 B 或确认发送。

## 消息示例

```json
{
  "version": "1.0",
  "createSurface": {
    "surfaceId": "reply-1",
    "catalogId": "https://f300.aiptt.local/catalogs/voice/v1/catalog.json",
    "components": [
      {
        "id": "root",
        "component": "VoiceReply",
        "tone": "calm",
        "text": "本机测试回复，不是 AI 内容。离线识别和播报流程已走到这里。",
        "duration": "0:08",
        "playAction": { "event": { "name": "replay_reply", "context": { "surfaceId": "reply-1" } } }
      }
    ]
  }
}
```

Button 动作遵循 v1.0：

```json
{
  "id": "write",
  "component": "Button",
  "child": "write_text",
  "variant": "primary",
  "action": { "event": { "name": "insert_draft", "context": { "surfaceId": "draft-1", "mode": "append" } } }
}
```

## 视觉系统

- 壳保持安静：雾白冷灰底 `#F5F7F6`、白色 Dock、蓝绿品牌渐变、深墨用户气泡，不让 chrome 与动态 Surface 抢注意力。
- Surface 有语义色调：`calm` 蓝绿、`mint` 薄荷、`warm` 暖橙；同一回复内文字始终高对比深色。
- 圆角统一：大 Surface 26dp、Dock 25dp、输入区/播报条 17–18dp、按钮 15dp、用户气泡 22dp。
- 字号：消息正文 22px、Draft 引用 22px、标题 28px、元信息 11–13px；行高 1.5–1.56。
- 阴影全部柔和低透明；不使用硬描边、全屏高饱和渐变、随机粒子。动效只保留播报波形和按压反馈。

## 为什么这样用 A2UI

- 普通回答和草稿建议是两种不同任务：普通回答需要“读 + 听”，草稿建议需要“看 + 确认写入”，因此用两个语义组件而不是一套气泡硬套所有情况。
- 未来 Agent 可以继续组合基础 `Row`/`Column`/`Button`/`ChoicePicker` 形成翻译对照、待办清单、候选项；App 只需实现 Catalog 中的原生组件，不需要每次发版改布局。
- 发送权始终留在固定 App 壳：Surface 只能提出 `insert_draft`，不能生成发送按钮或绕过硬件 B。

## 当前阶段

这是 A2UI 协议与视觉原型，尚未接入真机 Agent 或替换旧原生 UI。正式落地时：Android 7 原生自定义 View 作为 Renderer，`:tts`/`:asr` 服务作为 App 壳能力，本地模型输出 `createSurface` JSON，客户端校验 Catalog 后渲染。
