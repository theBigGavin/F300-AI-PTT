# Agent 配对邀请签发（Agent 侧）

> **DSH 用户无需本工具**：`dsh-shengtan-a2ui-bridge` v1.1.0 已在 DSH 内提供「声谈配对」按钮与居中模态二维码（Host 端从 `pairingConfigPath` 读取同一份私有配置）。本脚本保留给非 DSH 的 Agent、离线预生成二维码/邀请文件或排查问题。

`issue_invite.py` 在 Agent 主机上生成：

- `f300://pair?...` 一次性配对 URI（含 frps 入口/凭据、stcp secretKey、每设备 `apiToken`、绑定端口、指纹、过期时间）；
- 可选的 QR PNG / SVG（供 F300 后置摄像头扫描）；
- 可选的 Agent 侧 frpc stcp proxy 配置（`[[proxies]]`，`localPort=11435` 指向 DSH 桥）；
- 可选的无密钥摘要 JSON（agentId/端口/过期时间/URI 哈希，不含 token/secret）。

**密钥只从 JSON 配置文件读取**，不通过命令行参数传递，也不会打印到 stdout。生成的 URI、frpc 配置与二维码含密钥，必须放在私有/忽略目录（例如 `.cache/agent-invites/`），不要提交 Git、不要发到公开聊天。

## 用法

```powershell
# 1) 准备私有配置（可复制 deploy/frp/agent-invite.example.json 后填入真实值）
#    frpsToken: 现有 frps 登录 token；secretKey: 随机 48 字符；apiToken: DSH 桥 Bearer token（>=24）
# 2) 生成
python tools/agent-pairing/issue_invite.py `
  --config .cache/dsh-agent-invite.local.json `
  --png .cache/agent-invites/dsh-01.png `
  --uri-file .cache/agent-invites/dsh-01.uri `
  --agent-frpc-out .cache/frp/frpc-agent-dsh.toml `
  --summary-out .cache/agent-invites/dsh-01.summary.json `
  --qrlib .cache/qrlib
```

`--qrlib` 指向含 Python `qrcode`/Pillow 的目录（本机审计时安装在 `.cache/qrlib`，被 gitignore）。不生成二维码时不需要该依赖。

## 绑定链路

```text
DSH Host (127.0.0.1:11435, Bearer authToken)
  ▲  127.0.0.1:11435
Agent 主机 frpc  [[proxies]] type=stcp name=f300-dsh-01  ──TLS──▶ 公网 frps ◀──TLS── F300 frpc [[visitors]]
                                                                                   127.0.0.1:18102
                                                                                         │
                                                                                  声谈 App（扫码/确认后）
```

1. Agent 端用生成的 `frpc-agent-dsh.toml` 启动（或并入现有 frpc）stcp proxy；DSH 桥配置相同的 `authToken`。
2. 在另一块屏幕显示 QR PNG；F300 打开 Agents → 扫码，核对指纹后确认绑定。
3. F300 写入 visitor 配置并热重载 frpc；主界面当前 Agent 切到该 Agent；发送草稿时用 `Authorization: Bearer <apiToken>` 调 `http://127.0.0.1:18102/v1/chat/completions`。
4. DSH 桥校验 Host（默认只接受 `127.0.0.1:11435`/`localhost:11435`）、拒绝浏览器 Origin、校验 Bearer token。

## 当前安全边界（仍需后续轮次）

- 邀请仍是**短 TTL + 静态共享凭据**（frpsToken/secretKey/apiToken 在扫码后长期有效）；不是一次性兑换、无服务端 nonce/撤销/签名。泄露二维码仍可在有效期内被重放；扫码后泄露的长期凭据需轮换。
- `fingerprint` 目前由签发者填入（本机取公网 frps 自签证书 SHA-256）；App 仅显示并让用户核对，**尚未在 TLS 握手中校验证书**。frpc 仍为 `transport.tls.enable=true` 默认跳过服务端校验，直到 frps 换稳定证书/私有 CA 并在 frpc 配置 `trustedCaFile`/`useSystemCa`。
- `apiToken` 已接入 DSH 桥 Bearer 校验与 Android 请求；`frpsToken`/`secretKey` 仍明文存于应用私有 `agents.xml`（无 Keystore）。
- 真机相机扫码→确认→frpc→正式 App 对话链路仍需实测；本工具只解决 Agent 侧签发与配置生成。

## 可选：FRP TLS 证书固定（CA + serverName）

默认邀请与旧版一致（`transport.tls.enable = true`，不校验证书）。若 frps 已配置由受控 CA 签发、带正确 SAN 的证书，可在私有邀请 JSON 中同时提供：

- `frpTlsCa`：PEM 文本（一个或多个 `-----BEGIN CERTIFICATE-----` 块，≤16384 字符；可用 JSON 的 `\n` 换行）；
- `frpTlsServerName`：frps 证书上的 DNS 名称（如 `frps.example.com`，不带协议/端口）。

生成器会：把两项写入配对 URI（仅配置时追加，旧 URI 不变）；在 `--agent-frpc-out` 同目录写出 `frps-ca.pem`（0600），并在 Agent 侧 frpc 配置中加入 `transport.tls.trustedCaFile` 与 `transport.tls.serverName`；F300 扫码后在应用私有目录写 `no_backup/frp/frps-ca.pem`，其内置 frpc 使用同一 CA 与 serverName 校验服务器证书（错误 CA 或主机名不匹配会拒绝连接）。解绑/停止隧道时 CA 文件一并删除。未配置时行为与旧版完全一致。

自测：`python -m unittest discover -s tools/agent-pairing -p "test_issue_invite.py"`（4 项）。

## Agent 侧 frpc 安装/守护管理器（Windows 主机，R122）

F300 端已内置并自愈 `frpc-arm`；主机侧代理可用 `agent_frpc_manager.ps1` 管理（固定 frpc 0.72.1 windows_amd64 的 SHA-256/大小/版本，拒绝被篡改或伪造的二进制）：

```powershell
# 1) 安装/校验二进制（来源可以是官方 zip 或已解压的 frpc.exe；默认目标 C:\workspace\software\frp\frpc.exe）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Install -SourcePath C:\path\to\frpc.exe
# 2) 启动并等待登录 frps + 代理上线（日志/状态写到 ..\.cache\frp）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Start
# 3) 查看状态 / 重启 / 停止
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Status
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Restart
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Stop
# 4) 可选：生成/移除每用户登录自启 .cmd（仅显式调用；脚本不会自行注册计划任务/服务）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action InstallAutoStart
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action RemoveAutoStart
```

默认配置为 `..\.cache\frp\frpc-agent-dsh.toml`（由 `issue_invite.py` 生成的 Agent 侧 proxy 配置）；可用 `-FrpcPath/-ConfigPath/-LogDir/-StartupDir` 覆盖。退出码：0 正常/健康；1 Status 未运行；2 用法/配置/来源错误；3 二进制或压缩包校验失败。

### 守护模式 `-Action Watch` / `Unwatch`（R136，2026-12-25）

实测发现手工/`Start` 启动的主机 frpc 会在网络重连后无日志退出（R133/R136 各观察到一次；`Start` 的 WMI+cmd 包装进程本身不提供重启能力）。新增守护进程：

```powershell
# 启动并保持受监督（先确保 frpc 在线，再以 WMI 分离启动 watchdog；默认每 10 s 检查一次）
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Watch
# 可选：-WatchIntervalSeconds 5（测试用更短间隔）
# 查看状态：Status 会多打印一行 watchdog=running pid=… childPid=… restarts=… lastCheck=…
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Status
# 只停 watchdog，保留受管 frpc 继续运行
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Unwatch
# Stop 会先停 watchdog（避免被重新拉起），再停受管 frpc
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Stop
```

- watchdog 脚本：`agent_frpc_watchdog.ps1`（由 `Watch` 以 `Win32_Process.Create` 直接启动 `powershell.exe -WindowStyle Hidden`，不经 cmd 重定向、不继承工具管道）。它按 `ConfigPath` 识别受管 frpc；发现进程消失时调用 `agent_frpc_manager.ps1 -Action Start` 重新校验并拉起，等待登录/代理成功。
- 状态/日志：`..\.cache\frp\agent-frpc-watchdog.json`（heartbeat：pid、childPid、restarts、lastCheck、lastStartExit）、`..\.cache\frp\agent-frpc-watchdog.log`（追加式事件）。更新器只匹配 `agent_frpc_watchdog.ps1` + 该 `ConfigPath`，不触碰其它 frpc。
- `InstallAutoStart` 生成的登录自启 `.cmd` 现在调用 `-Action Watch`（受监督启动）；**本轮未运行 InstallAutoStart，未注册任何自启/计划任务**。
- 实测（R136）：`Watch -WatchIntervalSeconds 5` → 强杀受管 frpc（pid 21172，10:51:18）→ watchdog 10:51:21 检测并调用 Start → 10:51:23 新 frpc pid 30264 上线、`restarts=1/lastStartExit=0`、隧道 `/health` 恢复 200（中断约 5 s）。`Unwatch` 只停 watchdog、frpc 继续 200；`Stop` 在 watchdog 运行时 `watchdogStopped=1` 同时停两者，12 s 后无重新拉起且 `/health` 失败；再次 `Watch` 恢复（watchdog pid 25308 / frpc 27592 / interval 10）。
- 边界：若 **watchdog 进程自身被结束或主机重启**，且未启用登录自启，则无人监督/不会自动恢复；本轮未注册自启，也未做真实系统重启验证。watchdog 只负责重启受管 frpc，不修复 frps/网络/凭据/证书问题；频繁重启仍应查看 `agent-frpc-watchdog.log` 与最新 `agent-dsh-*.log`。分发签名/AV 问题仍在。

**R136 长期观察更正（11:01 复核）**：上述「再次 `Watch` 恢复」只证明 watchdog 存活期间的进程强杀可自愈。将受监督实例持续观察 7 分钟后发现：10:56:14 watchdog 心跳停止、10:56:17 受管 frpc 也消失且 `agent-dsh-20261225-105226.err.log` 记录 `^C`，两者同时被 console Ctrl+C/关闭类信号终止，期间 watchdog 来不及重启、`/health` 在 11:01 失败；历史 err 日志（12-24 15:28、12-23 18:10）也有 `^C`。**结论：`Watch` 不是完整的长期保活方案**；需改为无 console/服务/登录自启的启动方式并定位 Ctrl+C 来源，且未注册自启。11:02:24 已再次 `Watch`（watchdog 26540 / frpc 13556），11:02:31 `/health` 200；长期存活尚未证明。详见 `verification/audit-2026-12-21/round136-frpc-watchdog/postcheck-1101-observation.txt`。

注意：Microsoft Defender 会把官方 frp 0.72.1 Windows zip 报为威胁（误报），正式分发需代码签名/白名单或改用自研隧道 SDK；详见 `docs/production-readiness-0.4.1.md` §4.1 产品化缺口。

## 演示/值班只读自检 `demo_status.ps1`（R141，2026-12-25）

给现场演示或值班用的一键只读核对：不启动/停止/安装任何东西，不打印 token/密钥。检查主机 frpc + watchdog 心跳、DSH 桥 `127.0.0.1:11435/health`、经主机 frpc 的隧道 `/health`（临时 `adb forward tcp:19102`，用后移除该条映射）、F300 是否主界面/Kiosk LOCKED/电量/boot_count，并把 F300 `agent_session.xml` 中保存的 session id 与 DSH 工作区最近写入的 `session.v4.jsonl.zstd` 对比。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\demo_status.ps1
# 只看主机侧（不连 F300）：
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\demo_status.ps1 -SkipDevice
```

全部通过时输出 `DEMO READY: all checks passed.` 并退出 0；有失败项退出 1 并给出 `[FAIL]` 行。若 `[WARN] F300 stored session differs from the most recently active DSH session`，说明 F300 当前载入的不是正在跑的会话——不要相信工作区列表上的「当前会话」标签，进入「工作区与会话」载入与实时 id 对应的会话（R137/R141 实测：活跃会话可能以旧标题/旧日期显示在第二张卡，第一张标「当前会话」的可能是旧会话）。`-SessionDir` 可覆盖默认的 F300 工作区会话目录；`-AdbPath` 可覆盖 adb 路径。
