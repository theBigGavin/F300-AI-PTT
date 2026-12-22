# Agent 侧 frpc 运行方式

F300 声谈的 Agent 隧道需要三件事同时成立：`frps` 可达、Agent 侧 `frpc` 运行并把 `serverName` 代理到本机 DSH 桥（`127.0.0.1:11435`）、DSH 插件 `dsh-shengtan-a2ui-bridge` 运行。配对二维码/设置表单只保存凭据并生成二维码，**不会自动让 frpc 常驻**；下面三种方式任选其一，不要对同一个 `serverName` 同时启用多种。

**当前 live 部署（Round 42 起）**：测试机已从旧的外部/harness 进程 PID 17800 切换到 **方式 3：当前用户 Startup 自启 + 稳定私有配置**（`C:\Users\guowe\.f300\frp\frpc-agent-dsh.toml`）。旧 PID 17800 已退役；**当前 live（2026-12-22 09:xx 中断恢复后）为 Startup VBS 启动的 supervisor PID 11896（`wscript.exe`）→ worker frpc PID 17828**（命令行为稳定配置 `C:\Users\guowe\.f300\frp\frpc-agent-dsh.toml`）；此前依次为 32440/19732（Round 45 后）与 10900/32360→9920（Round 42 后），无关长期 frpc 25120 已不在运行。DSH 桥 `/health` ok/v1.2.0。详见第 3 节“live 切换记录”。

## 1. 手动/外部进程（历史/备用）

```powershell
C:\workspace\software\frp\frpc.exe -c <私有 frpc-agent.toml>
```

- `tools/agent-pairing/issue_invite.py` 会生成 `.cache/frp/frpc-agent-dsh.toml`（含 frps token/secretKey，仅本地使用，不入库）。
- Round 42 之前 live 由 harness 后台 job 托管（PID 17800）；harness/会话结束或机器重启后不会自动恢复，因此已退役。
- 备用/回退：如自启不可用，可用 `Start-Process` 等手动启动同一配置并保证后台运行；不要与自启/插件托管同时使用同一 `serverName`。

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
- 若现有外部/自启 frpc 正使用同一 `serverName`，先停掉再启用，否则同名代理冲突。live 未启用此方式（`frpcBinaryPath` 仍未设置）。
- 详见 `tools/dsh-a2ui-bridge/README.md` 的 “Optional managed Agent frpc”。

## 3. 当前用户登录自启（`install-agent-frpc-autostart.ps1`，无需管理员）——**live 使用中**

本机是非管理员账户，`schtasks /Create /SC ONLOGON` 返回 Access denied；因此使用**每用户 Startup 文件夹**方案：隐藏的 `wscript.exe` 守护脚本 `F300-Agent-Frpc.vbs` 在用户登录后循环执行 `frpc -c <config>`，frpc 退出 3 秒后重启。

```powershell
$cfg = 'C:\Users\guowe\.f300\frp\frpc-agent-dsh.toml'

# 查看 live 状态
powershell -NoProfile -ExecutionPolicy Bypass -File tools\frp\install-agent-frpc-autostart.ps1 `
  -Action Status -FrpcPath C:\workspace\software\frp\frpc.exe -ConfigPath $cfg

# 安装 + 立即启动（live 已安装；重复执行会重写 Startup VBS）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\frp\install-agent-frpc-autostart.ps1 `
  -Action Install -FrpcPath C:\workspace\software\frp\frpc.exe -ConfigPath $cfg -StartNow

# 卸载（会停掉 live 隧道；仅在明确切换/回退时使用）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\frp\install-agent-frpc-autostart.ps1 `
  -Action Uninstall -FrpcPath C:\workspace\software\frp\frpc.exe -ConfigPath $cfg
```

- 默认写入 `[Environment]::GetFolderPath('Startup')`（当前用户 Startup）；`-StartupDir` 可覆盖用于测试。当前文件：`C:\Users\guowe\AppData\Roaming\Microsoft\Windows\Start Menu\Programs\Startup\F300-Agent-Frpc.vbs`（仅含 frpc 与配置路径，不含密钥）。
- 只匹配 `CommandLine` 含所给配置路径的 `frpc.exe` 与含启动脚本路径的 `wscript.exe`，不会碰其它 frpc。

### live 切换记录（Round 42，2026-12-22 03:20–03:35）

- 稳定配置：把 `.cache/frp/frpc-agent-dsh.toml` 复制到 **`C:\Users\guowe\.f300\frp\frpc-agent-dsh.toml`**（495 B，SHA-256 与源一致）；`icacls` 移除继承，仅 `SURFACEPR6\guowe:(R)`、`SYSTEM:(F)`、`Administrators:(F)`；不打印内容。
- 安装 Startup launcher 后停止旧外部 PID 17800（harness job 结束）；通过工具 `-StartNow` 启动隐藏 supervisor **PID 10900**，worker frpc **PID 32360**；主机 frpc 只剩 25120（无关长期进程）与受守护的 32360。
- **隧道实测**：`adb forward tcp:19102 tcp:18102` 后访问 `http://127.0.0.1:19102/health`（设备内置 visitor → frps → 新自启 frpc → 本机 DSH 桥 11435）返回 **ok / v1.2.0**；本机 `/health` 同为 ok/v1.2.0。
- **守护实测**：`Stop-Process -Id 32360 -Force` → 约 3 秒后 Status 显示 supervisor 10900 + 新 worker **PID 9920**；设备 visitor `/health` 再次 **ok/v1.2.0**（首次即成功）。
- **Round 56 观察（中断恢复后的 Startup 实例）**：约 2 小时中断后，live 进程为 `wscript.exe` PID 11896（命令行指向 Startup `F300-Agent-Frpc.vbs`）+ `frpc.exe` PID 17828（`-c C:\Users\guowe\.f300\frp\frpc-agent-dsh.toml`）；原 32440/19732 与 25120 已退出；设备 visitor `/health` ok/v1.2.0。说明 Startup 启动器在新会话中实际拉起了守护与隧道（未直接目击登录过程）；当前 PID 已同步到 README。
- **Round 45 host 中断/恢复实测**：在设备 Agents 页打开时主动停止 host supervisor 10900 + worker 9920（仅剩无关 25120）；此时设备内置 visitor 仍在 frps 登录，`adb forward tcp:19102 tcp:18102` 的 TCP connect **仍成功**，但经隧道 HTTP `/health` 失败（连接被关闭）；设备 Agents 页由“1 个在线 / ● 在线 · 隧道与 DSH 桥健康”正确变为“0 个在线 / ● 等待对端在线 · frpc 已登录”。随后 `install-agent-frpc-autostart.ps1 -Action Install … -StartNow` 重启，新 supervisor **32440** + worker **19732**；设备 visitor `/health` 1495 ms 恢复 ok/v1.2.0，约 2 s 后 Agents 页回到 1 个在线。证据：`round45-agent-health-probe.json`、`round45-agents-online/offline/recovered.xml/png`。
- 设备侧：切流期间发现一个更早安装遗留的旧主进程 11384/内置 frpc 11503（force-stop 未清，root `kill -9` 清除；与本次 frpc 切换无关）；清理后 `am force-stop`/重启应用得到唯一主进程 12127 + asr 12145 + tts 12156 + 内置 visitor frpc 12187；`adb forward` 再测 `/health` **ok/v1.2.0**。最终 `MainActivity` resumed、Kiosk `LOCKED`、versionCode 34/0.4.0、`lastUpdateTime=2026-12-22 02:55:10`、config 47 B、audit 634 B、vaults 保留；APK 未变（kiosk `75fd3f6d…`）。临时 `adb forward` 已移除。
- 证据：`verification/audit-2026-12-21/round42-agent-frpc-live-cutover.json`；Round 29 的临时配置测试记录保留在 `round29-agent-frpc-autostart.json`（代理名 `f300-r29-autostart`，未触碰线上）。

### 配置轮换与限制

- **配置轮换**：配对/Agent 凭据重新生成后，`.cache/frp/frpc-agent-dsh.toml` 会更新，但**不会自动同步**到稳定路径；需把新文件复制覆盖 `C:\Users\guowe\.f300\frp\frpc-agent-dsh.toml`、重新收紧 ACL，然后杀掉 worker PID（supervisor 约 3 秒后自动重启加载新配置）或停/启 supervisor。稳定配置放在工作区 `.cache` 之外，避免缓存清理影响自启。
- **不是 Windows 服务**：仅在当前用户登录且 Explorer 处理 Startup 后运行，注销即停止；**真实注销/重新登录后的自启未实测**（已验证 Startup 文件写入、手动启动隐藏守护、worker 被杀后重启恢复、设备 visitor 端到端 health）。
- 隐藏控制台无 frpc 日志捕获；固定 3 秒重启无退避上限；无健康 UI；与 DSH 插件 `frpcBinaryPath` 托管/外部进程互斥（同一代理名冲突）。
- frpc 仍仅 `transport.tls.enable=true`，**无受信 CA/证书固定**；frps 为自签无 SAN 随机证书，TLS 校验仍为未闭环项。
- `-Action Uninstall` 现在会停止 live 隧道并删除 Startup VBS；仅明确切换/回退时使用。
