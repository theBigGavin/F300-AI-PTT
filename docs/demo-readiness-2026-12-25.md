# F300 投资人演示就绪核对（2026-12-25 13:05，现场：办公室）

> 目的：下午带 F300 外出、连接**另一部手机热点**后，仍能从 F300 用语音跟进当前 DSH 会话。**当前 F300 主界面已预先载入正在进行的当前会话**，可直接拿起按住 PTT 续聊；本文记录实际核对结果、步骤与热点注意事项。

## 1. 已验证可用（12:44–13:05）

| 项 | 实际状态 |
|---|---|
| F300 设备 | 官方 R140 kiosk `d6a1656e…`（0.4.1 / BUILD 38），Kiosk LOCKED、Device Owner 为声谈；MainActivity 前台；电量 100%（USB 供电） |
| F300 网络（核对时） | 办公室 WiFi `192.168.147.232/24`；外出后改连手机热点（见 §3） |
| 主机侧 DSH | 本会话正在运行；DSH 桥 `127.0.0.1:11435` 监听，`/health` HTTP 200（`dsh-shengtan-a2ui-bridge` 1.2.0，模型 `dsh-a2ui / eyuai / DeepSeek-V4.1-Flash-1214`） |
| 主机侧 frpc/守护 | 受管 frpc **pid 13556**（11:02:25 启动）+ watchdog **pid 26540**（11:02:27 启动，10 s 心跳、`restarts=0`）；截至 12:59:44 存活约 1 小时 57 分；无关 hermes frpc 23796 未触碰 |
| 隧道端到端 | 经主机 frpc 转发的访客 `/health` HTTP 200、`v1.2.0`；F300「Agents」页显示 **DSH-LOCAL 在线 · 隧道与 DSH 桥健康** |
| 当前会话已载入 F300 | 13:01–13:05 经「Agents → 工作区与会话 → 工作区 F300」载入正在进行的会话 `session-c97d40ae-f91b-4677-a3f1-f78f0fb6dcaf`；`agent_session.xml` 已记录该 session id；主界面显示 **「已切换会话，已载入 20 条历史记录。」**、最新时间 **13:00**（即本会话近期内容），MainActivity t117、LOCKED。**下一条语音将续接此 DSH 会话。** |
| 主机休眠 | `powercfg` 当前交流/直流待机超时均为 0（不休眠） |
| 当前会话落盘 | `~/.dsh/sessions/--C-Users-guowe-Documents-kimi-Workspaces-F300--/session-c97d40ae-f91b-4677-a3f1-f78f0fb6dcaf/` 持续更新（13:01 仍写入） |

### 会话列表里的命名注意（已核实）

- 真正正在进行的会话是 `session-c97d40ae-…`，在 F300 工作区列表里显示标题为 **「项目生产就绪度深度分析」**（第二张卡片；日期行显示 `12-21 15:03 · 0fb6dcaf`，是 DSH 的旧元数据，实际文件一直在更新）。
- 第一张卡片 **「生产就绪度分析继续开发」**（`12-24 02:11 · 23421279`，session `ff41bd68…`）是**较早的旧会话**；列表上的「当前会话」标签来自 F300 本地先前保存的选择，并不代表 DSH 正在跑的会话。**演示请勿点这张旧卡**，否则会切到旧会话。
- 现在 F300 已载入真正的当前会话，**无需再进列表**；若误点/需要重新载入，请选「项目生产就绪度深度分析」。

## 2. 现场怎么用

1. 确认 F300 已连上可上网的热点（状态栏有 WiFi/4G，能打开网页即可）。
2. F300 已在主界面并载入当前会话（显示「已切换会话，已载入 20 条历史记录。」/最新 13:00 内容）；**直接按住左侧 PTT 说话**，松开后即续接当前 DSH 会话。
3. 若需重新确认在线：主界面点顶部 `● DSH 桌面 Agent DSH-LOCAL ▾` → Agents 页应显示 **「在线 · 隧道与 DSH 桥健康」**，再返回主界面。
4. 若需重新载入当前会话：Agents →「工作区与会话」→ 工作区 `F300` → 点 **「项目生产就绪度深度分析」**（第二张卡）→「载入」→ 返回主界面。不要点「生产就绪度分析继续开发」旧会话；新话题才点「新建对话」/「新建会话」。

## 3. 换到手机热点的注意事项

- F300 与主机都只**主动出站**连接 frps（主机 frpc 与 F300 内置 frpc），不依赖办公室局域网互访；换热点后只要热点能上公网、允许出站 TCP（frps 端口 50193），隧道会自动恢复。
- 切换瞬间会断网：F300 内置 frpc 退出后由 `EmbeddedFrp` 自动退避重连；主机侧 frpc 保持在线即可。等待约 5–20 秒后按 §2 第 3 步确认「在线 · 隧道与 DSH 桥健康」；如仍离线，先在 F300 开关飞行模式或重连热点，再检查主机侧 `agent_frpc_manager.ps1 -Action Status`（应显示 frpc+watchdog running、`/health` 200）。
- 部分手机热点会开启「客户端隔离/省电」：请保持热点手机亮屏/不休眠，避免热点自动关闭；如热点限速或拦截非常见端口，可改用另一部手机热点。
- 演示期间**主机必须保持开机、联网、不休眠**（已确认当前电源计划不休眠；请勿合盖/手动睡眠）。watchdog 只守护 frpc，不守护 DSH 进程或系统睡眠；本会话与 DSH 桌面保持运行即可。
- F300 请保持 USB 供电或电量充足；演示中不要退出 Kiosk 或清除应用数据。

## 4. 现场快速自检（可选）

- 一键只读核对（推荐）：`powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\demo_status.ps1` → 全部正常时输出 `DEMO READY: all checks passed.`；会同时核对 F300 当前保存的 session id 是否等于 DSH 最近活跃的会话（避免载入旧卡）。只读，不启动/停止/安装任何东西，不打印 token。
- 主机 PowerShell：
  - `powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Status` → 应见 `running pid=…`、`watchdog=running … restarts=0`。
  - `Invoke-RestMethod http://127.0.0.1:11435/health` → `status: ok`。
- F300：Agents 页 `DSH-LOCAL` 在线；主界面显示当前会话历史；可直接 PTT。
- 如需重启守护：`-Action Watch`（只影响主机 frpc/watchdog，不影响本会话）。

> 备注：若现场网络临时不可用，F300 主界面已有当前会话已载入的历史；语音继续依赖热点 + 主机隧道。当前隧道、桥、当前会话载入在 12:44–13:05 实测均正常。
