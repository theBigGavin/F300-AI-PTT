# 声谈 × frp 多 Agent 接入方案

## 现有环境（只读核对）

- 本机 `C:\workspace\software\frp\frpc.exe` 版本 `0.72.1`，正在运行 `frpc.exe -c frpc.toml`。
- 现有 frpc 同时：
  - 以 stcp proxy `ssh-sp6` 暴露本机 SSH；
  - 以 stcp visitor `m4-llm` 把远端 frps 上的 `m4-llm-api` 映射到 `127.0.0.1:4088`。
- 现有 frps 入口：`121.9.219.163:50193`，登录方式 token。
- `http://127.0.0.1:4088/v1/models` 返回 OpenAI 兼容模型列表（`qwen3.8-flash-next-iq3_s` 等）。
- 结论：现网已验证 **frps 中转 + stcp visitor → 内网 Agent 的 OpenAI 兼容 API** 是可用模式。

## F300 真机验证（已通过）

- 官方发布资产 `frp_0.72.1_linux_arm.tar.gz` 中的 `frpc` 为 ARMv7 静态二进制。
- 推送到 F300 `/data/local/tmp/frpc-probe` 后，Android 7 真机可直接运行：`frpc --version` 输出 `0.72.1`。
- 用现有 frps token 与 `m4-llm-api` 的 stcp secretKey，在 F300 临时配置一个 visitor：
  `serverName = "m4-llm-api"`，`bindAddr = "127.0.0.1"`，`bindPort = 14088`。
- F300 上 frpc 登录 frps 成功并添加 visitor；通过 `adb forward tcp:14088` 请求 `/v1/models` 返回 **HTTP 200 / application/json / 1175 bytes**，模型列表与 PC 侧访问一致。
- 探针进程、配置和转发已在测试后清理；未修改现有 `C:\workspace\software\frp` 配置。

## 推荐拓扑

```text
每个内网 Agent 主机                         公网 frps                     F300
┌──────────────────────┐              ┌──────────────────┐        ┌─────────────────────────┐
│ Agent API :11434      │              │ :50193 token/TLS │        │ frpc visitor × N        │
│ frpc proxy stcp       │◀──加密隧道───▶│ serverName 路由   │◀──────▶│ 127.0.0.1:18081 → HOME  │
│ name=agent-home-02    │              └──────────────────┘        │ 127.0.0.1:18082 → CLOUD │
└──────────────────────┘                                          │ 127.0.0.1:18083 → ...   │
                                                                  │ 声谈 App 只访问本地回环   │
                                                                  └─────────────────────────┘
```

F300 只做 outbound 连接，不需要公网 IP 或路由器端口映射；Agent 本身不暴露公网端口。frcp 断线重连由 frpc 控制连接维护，App 连接的是稳定的本地回环端口。

## 多 Agent 接入步骤

1. **Agent 端**：每个内网 Agent 增加一个 frpc proxy（或复用已有 frpc），`type = "stcp"`、`localIP = "127.0.0.1"`、`localPort = <Agent API>`、唯一 `name = "agent-<id>"`、独立高强度 `secretKey`，连接同一 frps。
2. **F300 端**：在一个 `frpc-f300.toml` 中为每个已绑定 Agent 增加 `[[visitors]]`，`serverName` 对上 Agent 的 proxy name，`bindPort` 使用高位本地端口（如 18101、18102…），`secretKey` 与 Agent 端一致。
3. **声谈 Agent 配置**：每个 Agent 记录 `id/name/transport=frp-stcp/frps/serverName/bindPort/apiBasePath/model/token/fingerprint`。API 基址写成 `http://127.0.0.1:<bindPort>/v1`，App 仍按 OpenAI Chat Completions 调用；frp 对 App 透明。
4. **配对页扫码**：F300 扫描 Agent 生成的一次性邀请二维码，内容建议：
   `f300://pair?agentId=HOME-02&name=...&serverName=agent-home-02&secretKey=...&bindPort=18102&fingerprint=...&expires=...`
   App 展示安全指纹，用户确认后写入本机私有配置→重载 frpc→健康检查 `/v1/models`→加入 Agent 列表。
5. **切换 Agent**：主界面通道条选择 Agent 后，App 把请求地址切到对应 `127.0.0.1:<bindPort>`；ASR/TTS 仍是 F300 本地服务，不经过 frp。

## F300 上如何常驻

推荐把 frpc 作为独立 root 守护进程，而不是塞进 UI 进程：

- 二进制放 `/data/adb/frp/frpc`（或随 App 作为 `libfrpc.so` 安装到 nativeLibraryDir，由专用 `:frp` 前台服务管理）。
- 本机测试机已有 root，可由 `service.d`/启动脚本常驻；Kiosk BOOT_COMPLETED 也可检查并拉起。
- 配置文件只存 App 私有目录或 `/data/adb/frp/frpc.toml`（0700 权限），不要放 APK assets、日志或 Git。
- App 负责：生成/热重载配置、读取 frpc 日志状态、测每个 Agent 本地端口健康、异常重启指数退避。
- 手机待机策略：frpc 本身只保留控制连接；frp 支持重连，可按息屏策略保持或降频，但绑定状态在列表里必须实时可见。

## 安全要点

- `transport.tls.enable = true`，不要把 frps 明文控制关闭；`auth.token` 与各 Agent `secretKey` 分开，secretKey 每 Agent 独立、可轮换。
- Token/secretKey 不写入 UI、日志、截图、二维码长期存储；二维码邀请设置短有效期与一次性 nonce，确认指纹后才保存。
- stcp 只让持有匹配 secretKey 的 visitor 访问对应 serverName；不要改成公网 `tcp/http` 直接暴露 Agent。
- Agent 仍应验证自己的 Bearer token；frp 只解决可达性，不替代 Agent 认证。
- 解绑 Agent：从配置删除 visitor、重载 frpc、清除本机保存的 secret 与聊天绑定；Agent 端撤销对应 proxy/secret。

## 待落地代码项

- `FrpTunnelManager`：生成 visitor 配置、启停 frpc、解析状态、端口健康检查。
- `AgentRepository` 数据模型与加密存储；Agent 列表/扫码配对页接真实数据。
- AppConfig/网络层支持每 Agent 独立 baseUrl 与 token；当前单一 `apiUrl` 需要升级为 Agent 目标。
- 真机长时间运行需继续测：frpc 后台耗电、断网恢复、frps 重启、二维码过期/重扫、解绑清理。
