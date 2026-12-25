# F300 投资人演示就绪核对（2026-12-25 12:47，现场：办公室）

> 目的：下午带 F300 外出、连接**另一部手机热点**后，仍能从 F300 用语音跟进当前 DSH 会话。本文记录演示前的实际核对结果与现场步骤/注意事项；不改变产品行为。

## 1. 已验证可用（12:44–12:47）

| 项 | 实际状态 |
|---|---|
| F300 设备 | 官方 R140 kiosk `d6a1656e…`（0.4.1 / BUILD 38），Kiosk LOCKED、Device Owner 为声谈；MainActivity 正常前台；电量 100%（USB 供电） |
| F300 网络（核对时） | 办公室 WiFi `192.168.147.232/24`；外出后改连手机热点（见 §3） |
| 主机侧 DSH | 本会话正在运行；DSH 桥 `127.0.0.1:11435` 监听，`/health` HTTP 200（`dsh-shengtan-a2ui-bridge` 1.2.0，模型 `dsh-a2ui / eyuai / DeepSeek-V4.1-Flash-1214`） |
| 主机侧 frpc/守护 | 受管 frpc **pid 13556**（11:02:25 启动）+ watchdog **pid 26540**（11:02:27 启动，10 s 心跳、`restarts=0`）；截至 12:46:51 存活约 1 小时 44 分；无关 hermes frpc 23796 未触碰 |
| 隧道端到端 | 经主机 frpc 转发的访客 `/health` HTTP 200、`v1.2.0`；F300「Agents」页显示 **DSH-LOCAL 在线 · 隧道与 DSH 桥健康** |
| 当前会话可见 | F300 → Agents →「工作区与会话」已通过隧道加载：工作区 `F300`（9 个会话，当前选择），会话列表首项 **「生产就绪度分析继续开发」· 当前会话**；未改动会话内容，已返回主界面（MainActivity t117、LOCKED） |
| 主机休眠 | `powercfg` 当前交流/直流待机超时均为 0（不休眠） |
| 当前会话落盘 | `~/.dsh/sessions/--C-Users-guowe-Documents-kimi-Workspaces-F300--/session-c97d40ae-f91b-4677-a3f1-f78f0fb6dcaf/` 持续更新中（12:45:42 仍写入） |

## 2. 从 F300 跟进当前会话的步骤

1. 确认 F300 已连上可上网的热点（状态栏出现 WiFi/4G，能打开网页即可）。
2. 在声谈主界面点顶部 Agent 切换条（当前显示 `● DSH 桌面 Agent DSH-LOCAL ▾`）→ 进入 **Agents**，确认 `DSH-LOCAL` 显示「在线 · 隧道与 DSH 桥健康」。
3. 点 **工作区与会话** → 选择工作区 `F300` → 在「会话」列表点 **生产就绪度分析继续开发（当前会话）** → 确认「载入会话」。
4. 返回主界面，即可看到该会话最近历史；按住 PTT 说话，下一条语音会继续此 DSH 会话（桥通过 `X-F300-Session-Id` 恢复同一会话）。新话题可用「新建对话」。
5. 若只是看/跟进当前会话，直接载入它即可；不要点「新建会话」或其它工作区，以免切换当前对话上下文。

## 3. 换到手机热点的注意事项

- F300 与主机都只**主动出站**连接 frps（主机 frpc 与 F300 内置 frpc），不依赖办公室局域网互访；因此换热点后只要热点能上公网、允许出站 TCP（frps 端口 50193），隧道会自动恢复。
- 切换瞬间会断网：F300 内置 frpc 退出后由 `EmbeddedFrp` 自动退避重连；主机侧 frpc 保持在线即可。等待约 5–20 秒后按 §2 第 2 步确认「在线 · 隧道与 DSH 桥健康」；如仍离线，先在 F300 打开/关闭飞行模式或重连热点，再检查主机侧 `agent_frpc_manager.ps1 -Action Status`（应显示 frpc+watchdog running、`/health` 200）。
- 部分手机热点会开启「客户端隔离/省电」：请保持热点手机亮屏/不休眠，避免热点自动关闭；如热点限速或拦截非常见端口，可改用另一部手机热点。
- 演示期间**主机必须保持开机、联网、不休眠**（已确认当前电源计划不休眠；请勿合盖/手动睡眠）。主机侧 watchdog 只守护 frpc，不守护 DSH 进程或系统睡眠；本会话与 DSH 桌面保持运行即可。
- F300 请保持 USB 供电或电量充足；演示中不要退出 Kiosk 或清除应用数据。

## 4. 现场快速自检（可选）

- 主机 PowerShell：
  - `powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Status` → 应见 `running pid=…`、`watchdog=running … restarts=0`。
  - `Invoke-RestMethod http://127.0.0.1:11435/health` → `status: ok`。
- F300：Agents 页 `DSH-LOCAL` 在线；工作区与会话能列出 `F300` 的会话。
- 如需重启守护：`-Action Watch`（只影响主机 frpc/watchdog，不影响本会话）。

> 备注：若现场网络临时不可用，F300 主界面已有本会话已加载的历史；语音继续依赖热点 + 主机隧道。当前隧道、桥与当前会话列表在 12:44–12:47 实测均正常。
