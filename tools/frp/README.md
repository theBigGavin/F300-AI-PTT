# Agent 侧 frpc 运行方式

F300 声谈的 Agent 隧道需要三件事同时成立：`frps` 可达、Agent 侧 `frpc` 运行并把 `serverName` 代理到本机 DSH 桥（`127.0.0.1:11435`）、DSH 插件 `dsh-shengtan-a2ui-bridge` 运行。配对二维码/设置表单只保存凭据并生成二维码，**不会自动让 frpc 常驻**；下面三种方式任选其一，不要对同一个 `serverName` 同时启用多种。

## 1. 手动/外部进程（当前测试机方式）

```powershell
C:\workspace\software\frp\frpc.exe -c <私有 frpc-agent.toml>
```

- `tools/agent-pairing/issue_invite.py` 会生成该私有 TOML（含 frps token/secretKey，权限 0600）。
- 测试机当前由 harness 后台 job 托管（PID 17800）；harness/会话结束或机器重启后不会自动恢复。
- 优点：与 DSH 生命周期无关；缺点：需要自己保证后台运行。

## 2. DSH 插件托管（`frpcBinaryPath`，默认关闭）

在 DSH profile 的 `dsh-shengtan-a2ui-bridge` 配置中加：

```yaml
- id: shengtan-a2ui-bridge
  name: dsh-shengtan-a2ui-bridge
  config:
    # ... authToken / pairingConfigPath / ...
    frpcBinaryPath: C:/workspace/software/frp/frpc.exe
```

- 插件从配对凭据生成 `<配对文件去.json>.frpc.toml` 并启动 `frpc -c`；配对保存后自动同步，子进程意外退出 3 秒后重启，插件停止时终止子进程。
- 仅当 DSH Desktop 正在运行且用户已登录时有效；**不是 Windows 服务**。
- 若现有外部 frpc 正使用同一 `serverName`，先停外部进程再启用，否则同名代理冲突。
- 详见 `tools/dsh-a2ui-bridge/README.md` 的 “Optional managed Agent frpc”。

## 3. 当前用户登录自启（`install-agent-frpc-autostart.ps1`，无需管理员）

本机是非管理员账户，`schtasks /Create /SC ONLOGON` 返回 Access denied；因此提供一个**每用户 Startup 文件夹**方案：写一个隐藏的 `wscript.exe` 守护脚本 `F300-Agent-Frpc.vbs`，用户登录后循环执行 `frpc -c <config>`，frpc 退出 3 秒后重启。

```powershell
# 安装 + 立即启动
powershell -NoProfile -ExecutionPolicy Bypass -File tools\frp\install-agent-frpc-autostart.ps1 `
  -Action Install -FrpcPath C:\workspace\software\frp\frpc.exe `
  -ConfigPath C:\Users\guowe\Documents\kimi\Workspaces\F300\.cache\frp\frpc-agent-dsh.toml -StartNow

# 查看状态（兼容 Windows PowerShell 5.1 与 PowerShell 7；使用 powershell.exe 运行最稳妥）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\frp\install-agent-frpc-autostart.ps1 -Action Status `
  -ConfigPath C:\Users\guowe\Documents\kimi\Workspaces\F300\.cache\frp\frpc-agent-dsh.toml

# 卸载（停止 wscript 守护与匹配该 config 的 frpc，删除启动脚本）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\frp\install-agent-frpc-autostart.ps1 -Action Uninstall `
  -ConfigPath C:\Users\guowe\Documents\kimi\Workspaces\F300\.cache\frp\frpc-agent-dsh.toml
```

- 默认写入 `[Environment]::GetFolderPath('Startup')`（当前用户 Startup，不是系统目录）；`-StartupDir` 可覆盖用于测试。
- 只匹配 `CommandLine` 含所给配置路径的 `frpc.exe` 与含启动脚本路径的 `wscript.exe`，不会碰其它 frpc。
- 验证（2026-12-21 Round 29，使用临时测试配置，仅改代理名为 `f300-r29-autostart`，不触碰线上 `f300-dsh-local`）：安装后 `wscript` 守护 PID 13840 + `frpc` PID 27964；经本地 visitor 访问 `127.0.0.1:19139/health` → `ok/v1.2.0`；杀掉 frpc 后约 3 秒重启为新 PID 31352，隧道恢复 `ok/v1.2.0`；卸载后守护/子进程均退出、启动脚本删除，只剩原有 frpc 17800/25120。证据：`verification/audit-2026-12-21/round29-agent-frpc-autostart.json`。
- **限制**：仅在当前用户登录且 Explorer 处理 Startup 后运行，注销即停止；不是 Windows 服务。隐藏控制台无 frpc 日志捕获；固定 3 秒重启无退避上限；无健康 UI。与 DSH 插件 `frpcBinaryPath` 托管互斥（同一代理名会冲突）。live 测试机目前仍使用外部 PID 17800；未把真实配置注册到真实 Startup 文件夹。
