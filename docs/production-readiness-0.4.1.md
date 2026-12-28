# 生产就绪度评估与发布检查清单（0.4.1 / BUILD 38，2026-12-22，Round 75/85 汇总）

> 目的：把 84 轮（goal round）以来的验证证据、仍未关闭的风险与下一次正式发布（建议 0.4.1 / 38）的门槛集中到一页，供发布决策与后续轮次排期。详细逐轮记录见 `verification/audit-2026-12-21/REMEDIATION-STATUS.md` 与 `docs/release-notes-0.4.0.md`。

## 1. 当前基线

- 版本：**`0.4.1` / `versionCode 38`**；官方 kiosk `07a6be3316fc8aaec4f30ceca896e1f9a55e0edb579b8946c1e7325d0782ba7d`（R143 新最终构建，297,317,559 B；旧 R142 `0217cd98…` 等已被取代）
- 设备当前安装：kiosk `07a6be33…`，`lastUpdateTime=2026-12-25 14:21:51`，安装 base.apk SHA-256 与 dist 一致；`versionCode=38/versionName 0.4.1`，`firstInstallTime=2026-12-21 16:46:50`；`boot_count=226`，Kiosk LOCKED，审计 43 行/3056 B + 189 B 链，config 47 B 原样；`com.f300.aiptt.test` 未安装、探针/测试文件已清。
- 原生：`libonnxruntime.so` `0cc155f92fde01eb49837fe1f52164bb48698769bccb85fa2d9460543ed867c2`（14,246,216 B，本机 ORT 1.28.2 源码 + 11 文件 ARMv7 NEON 补丁构建）；`libsherpa-onnx-jni.so` 本地 sherpa-onnx v2.0.4 源码构建。
- 可复现性：R85 `aafdd6e`、R86 `a110736`、R87 `9fffd6f`、R88 `e809a1f`、R89 `297fcf3` 历史构建均通过干净克隆 6/6；**R91 最终构建（HEAD `542b1f1`，mainDirty=False）首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 4m43s、bridge 22/22、gate 43/43（0.4.1/38）、compared=6 mismatches=0、elapsed 312.9s、exit 0；克隆内 JVM 52 suites/233 tests 通过；六项最终 APK 逐字节一致（kiosk `2fae64a5…`、standalone `ecd2431a…`、release `146e4bc0…`、debug `f77a71c9…`、debugTest `756242b0…`、releaseTest `95a24a98…`）。
- 最近提交：`c5ba082`（R91 干净克隆记录）、`542b1f1`（R91 真实安装失败+持久失败提示）、`364613a`（R90 弱网组合演练记录）、`297fcf3`（R89 审计链头显示）。远端 `main` 已同步 `c5ba082`，工作区干净。

## 2. 结论（Go / No-Go）

- **受控试点 / 内部试用：Go（有条件）**。核心语音链路、离线 ASR/TTS、Kiosk 锁定与审计、OTA 验签/下载/失败处理、DSH 桥接均有真机证据；**0.4.1/38 已通过真实 37→38 Device Owner 静默 OTA（自动重启/数据保留/DO/Kiosk/审计/Keystore 保留）**；kiosk 构建可逐字节复现。
- **无人值守生产发布：No-Go（暂缓）**，直到关闭 §4 中的 P0/P1 项：OTA 失败/PENDING/超时/回滚演练、真实生产 HTTPS 更新源与发布密钥轮换、frp 服务器证书校验、审计外部锚定/回滚防护、真人语音 WER/TTS 听感/TalkBack/长稳热测。
- 当前正式版本：**0.4.1 / versionCode 38**；下一次发布（0.4.2 / 39）以关闭上述 P0/P1 为目标。

## 3. 已验证能力（证据索引）

| 领域 | 已验证 | 关键证据 |
|---|---|---|
| 构建/发布工程 | 干净克隆逐字节一致（6 APK）、gate 43/43、bridge 22/22、JVM 52 suites/233 tests；debug 强制 `--rerun-tasks` 归一 | `round82-clean-clone-*`、`round82-build-release*.log`、`round82-repackage-debug.log` |
| 托管 CI（R128） | `.github/workflows/host-ci.yml`：每次 push main/PR/手动触发在 GitHub-hosted ubuntu-latest 跑 Python invite 生成器 4 项 + counting-ASR 评分器 6 项 + DSH bridge 单元 22/22；首次运行 **run 51564912233** `completed/success`（约 24s），job 各步骤全部 success；本地等价输出 4 OK / 6 OK / 22/22。Android JVM/构建/干净克隆/真机仍走本地 gate（hosted runner 无 SDK/模型/F300） | `round128-hosted-ci.json`、`round128-host-ci-run-*.json`、`.github/workflows/host-ci.yml` |
| 公网 HTTPS 更新运输（R129） | 发布密钥签名的非生产自检清单（commit `f196d95`，`deploy/update/test-manifests/`；versionCode 39，目标为 Aliyun 254,968 B 公开文本非 APK）经 jsDelivr 公网 HTTPS 提供：① 直连清单 → UI `发现新版本 v0.4.2-https-public` → 下载 → `更新下载未完成 / 更新包不是声谈安装包`；② 主地址缺失（jsDelivr 404）→ 首次检查 CDN 瞬时失败、重试显示 `v0.4.2-https-mirror` → 下载 → `更新包不是声谈安装包（已尝试 2 个更新源）`（镜像回退成功）。两次 `updates/` 均为空、版本 38/0.4.1 与 base SHA 不变。边界：非真实 APK/安装；第三方 CDN 非生产托管源；无密钥轮换 | `round129-public-https-update.json`、`round129-https-update/`、`deploy/update/test-manifests/` |
| 离线 ASR | 真实 PTT→麦克风→离线 Paraformer→草稿/发送；部分结果/修订/最终回写；声学回环（TTS 外放→麦克风）多次成功；F9/F10/F11 真实按键 | `round79-asr-streaming-latency-live-corrections.json`、`round76-*`、`round82-acoustic-*` |
| ASR 性能（应用层） | 首字 2.97s→约 0.66–1.44s；修订随解码即时刷新并同步暂定草稿；尾静音复用松手→草稿 0.25–1.45s；松手仍在说话时回退全量解码（约 2.5–4.7s） | `round79-*`、`round82-operator-profile-comparison.txt` |
| ASR 原生算子 | ARMv7 NEON LayerNorm/RMSNorm（ORT 源码补丁，11 文件）；单线程微基准 4–5.8×；per-op 118.2→61.4 ms/run（−48%）；生产 sherpa A/B：1760 vs 1816.5 ms 中位（约 −3%）；文本不变 | `round82-armv7-neon-layernorm.json`、`round73-production-ab-layernorm.*` |
| 原生调研 | 真机 per-op 画像：DQMM 1032 ms/run（42.9%）为最大热点；QGEMM 单线程基线 3.06–3.27 GFLOP/s；逐元素 NEON 快速路径阴性（已回退） | `round81-*`、`round83-*`、`tools/native/mlas/{qgemm_bench,layernorm_bench}.cpp` |
| ASR 长语音吞吐/精度（R123 定量） | 30 个数 TTS 回环三探针（连读无停顿 / 每数停顿 350 ms / 单次全量解码），判分离线重算（可跳过 token 的最大按序匹配、忽略标点）：修复前 **22/30、23/30、22/30**；静音感知分段后 **28/30、26/30、27/30**；预览 `decodeMs` 线性升至 4.1–4.3 s、`previewDecodeTotalMs` 25–37 s、文本停更最长 6.6 s 且会回退改写；**单次全量解码不比流式好** → 丢字主因是「预览每次重解全部未提交尾音」的吞吐局限 + 模型对密集数字的固有精度，**不是分段问题、也不是新版本回归** | `round123-long-utterance-asr-analysis.json`、`round123-long-utterance-asr-silence-aware.json` |
| ASR 长语音有界预览（R124 配对 A/B） | 同一组持久化 TTS clip（23.31 s 连读 / 32.30 s 停顿）分别跑 R123 基线与 R124：预览 `decodeMs` 最大 **8414/3888 ms → 1742/1959 ms**、完成间隔最大 **8430/3923 → 1767/1991 ms**、均值 3.06/2.02 s → **1.01 s**，23 s 连读整段 wall 47.0/28.5 s → 25.2/25.8 s；最终判分 连读 **27 vs 28**（差 1：该组 TTS「七」clip 仅 ~40 ms 有效能量）、暂停 **26 vs 26**、oneShot 均 **28/30**；回放验证 6 个提交边界全部落在 RMS<0.012 静音窗。JVM 57/278；离线 DP 评分器。结论：**不是新版本回归**；长按吐字不稳的根因（预览全尾重解）已由有界分段修复；单次连读 30 数仍受模型固有精度限制，建议 2–3 次按键、每 ~10 数停 0.5 s | `round124-bounded-preview.json`、`round124-probe/`、`tools/eval/score_counting_asr.py` |
| 审计锚点真实公网 HTTPS（R125） | 设备 R124 `bccfd8ce…`：`https://echo.zuplo.io/post`（GTS R4→GlobalSign Root CA）→ 两次启动均无待发/无重试任务、锚点 exportedAt 更新 → 真实公网 HTTPS POST 2xx 成功；`https://ntfy.sh`、`https://httpbin.org/post`（LE YE1/YE2→Root YE→ISRG X2/X1）主机同请求 200，但设备 DNS 解析后 TLS 失败 → 待发 400 B + attempts=1 + 持久重试任务保留。设备 148 个系统根含 GlobalSign/DigiCert/USERTrust，**无 ISRG/GTS/Amazon 等新根**。生产管理端需用 Android 7.1 可验证的链或应用内 CA 固定；outbox 失败关闭行为符合设计 | `round125-real-https-audit.json`、`round125-https/` |
| 审计锚点 CA 固定（R126） | `auditAnchorCaPem`（私有 config.json 可选 PEM CA；仅信任该 CA、保持主机名校验）；`AuditAnchorReporter` 用其建 SSLContext；`F300AuditAnchor` 成功/失败诊断日志（不含 token/正文/PEM）。JVM `AuditAnchorTlsPinnedTest` 5 项（真实 TLS：CA 固定成功、错误 CA/默认库拒绝、无效 CA 不连接）；总 58 suites/283 tests。真机 kiosk `1ec61b2f…`：本机 TLS 服务+测试 CA（SAN 127.0.0.1）下两次 POST 400 B 送达，`Authorization: Bearer r126-demo-token`、头/正文/exportedAt 全部正确、无待发/任务；去掉 CA 后 TLS 失败、服务器 0 新请求、待发 400 B+重试任务保留、logcat 明确 `Trust anchor for certification path not found`。结论：私有 CA/自签管理端可用固定 CA 接入；生产管理端可用受控 CA 或兼容公网链 | `round126-audit-ca-pinning.json`、`round126-tls/` |
| 审计锚点待发跨真实重启补发（R127） | 端点不可达时启动 → 待发 400 B + PERSISTED 任务（min 5s/backoff 10s）→ `adb reboot`（boot 225→226，Kiosk 自动恢复）→ 重启后端点仍不可达：onResume 新锚点 exportedAt 1798106888357 覆盖待发，JobScheduler 于 18:08:16/18:08:26 自动重试 refused → 18:08:42 服务器+reverse 就绪 → 18:08:47 `post ok`、18:08:49 服务器收到 400 B `exportedAt=1798106888357`（与待发/本地一致）→ 待发清除、任务取消；无需用户操作。清理后 boot 226、kiosk 未变、无待发/任务、审计/config 未动。边界：送达的是重启后新锚点；Kiosk 自动启动重排任务，未隔离“未被重排的持久任务独立触发” | `round127-reboot-outbox.json`、`round127-outbox/` |
| 静默安装进行中状态/90 秒超时（R131） | 静默安装启动落盘私有标记（仅起始时间+目标版本），Settings 销毁/进程重启后再开可恢复等待并继续 90 s 墙钟超时；任何持久化结果优先并清 marker。JVM `UpdateInstallInFlightTest` 5 项（严格 >90 s 边界、倒计时钳制、文案、marker 内容）；总 59 suites/288 tests。真机故障注入（R131 kiosk `d663d050…`）：新 marker → `正在后台安装更新…` + `正在安装…` disabled；同一会话跨 90 s → `后台安装未完成 / 后台安装等待超时（90 秒）… / 再次尝试`、marker 清空；过期 marker 立即超时；PENDING 结果 → `需要确认安装` + 重查引导、清空；SUCCESS 结果 → 正常更新区、清空。**边界：故障注入非真实安装会话；真实 PENDING/90 s/断电仍未实触发** | `round131-silent-install-resume.json`、`round131-silent-install-resume/` |
| 审计上报状态文件（R133） | 新增外部 `audit-anchor-report-status.json`（schema `f300-audit-report-status/1`：exportedAt/attemptedAt/ok/httpCode/errorClass/errorDetail/attempts/pinnedCa/pendingRetained/retryAttempt；无 token/PEM/URL/正文）；`postDetailed` 返回详细结果，MainActivity 成功/失败均写状态，Job 每次重试覆盖写；禁用上报时删除状态文件。JVM `AuditAnchorReportStatusTest` 6 + reporter 详细结果 1（总 60 suites/295 tests）。真机 R133 kiosk `36456f05…`：带 CA 的 TLS 成功 → `ok=true,httpCode=200,attempts=1,pinnedCa=true,pendingRetained=false,retryAttempt=0,exportedAt=1798164543911`；去 CA → `ok=false,errorClass=SSLHandshakeException,errorDetail=…Trust anchor…,attempts=2,pinnedCa=false,pendingRetained=true,retryAttempt=0,exportedAt=1798164573107`，后台重试后同文件 `retryAttempt=1`、待发 attempts=1、POST 数仍 2；恢复原配置重启后状态文件被删除、仅锚点+updates | `round133-audit-report-status.json`、`round133-report-status/` |
| 设置页审计上报状态行（R137） | `AuditAnchorReportStatus.describe` 从 R133 状态文件生成紧凑行（成功含 HTTP/时间/固定 CA/重试序号；失败含截断错误类+详情/待补发/后台重试 #N；无秘密）；`AuditAnchorReportStatusStore.read`；`TeSettingsActivity.renderAuditIntegrity` 将其追加到设置页审计链文本与 contentDescription（maxLines 6）；无状态文件时仅原链行。JVM `AuditAnchorReportStatusTest` 9 项（+3）；总 60 suites/300 tests。真机 R137 kiosk `a3c186cb…`：固定 CA 成功 → `审计上报：成功 · HTTP 200 · 12-25 11:25:55 · 固定 CA`；去 CA → `审计上报：失败 · … SSLHandshakeException: java.security.cert.CertPathValida… · 待补发 · 后台重试 #1`，返回重开后显示新锚点立即失败（无重试序号）、磁盘后由后台重试更新 retryAttempt=1；恢复配置后状态文件删除、设置页无上报行。边界：仅打开/恢复设置页时刷新；失败不改链颜色；详情截断 56 字符 | `round137-report-ui-status.json`、`round137-report-ui/` |
| 设置页审计上报行实时刷新（R138） | `TeSettingsActivity` 新增 `reportStatusRefresh`（1 s）仅在 resumed 时读取状态文件刷新 `auditSub` 上报行，不改基础链文本/不重验链/不重写锚点；onPause/onDestroy 取消。JVM 60 suites/300 tests 不变（生命周期由真机验证）。真机 R138 kiosk `0488ce34…`：固定 CA 配置但服务器未起 → 设置页 `审计上报：失败 · … ConnectException: Connection refused · 待补发 · 后台重试 #2`；**不离开页面**启动服务器+reverse → Job 第 3 次重试 11:52:12 送达 400 B → 11:52:16 同屏抓取 `审计上报：成功 · HTTP 200 · 12-25 11:52:12 · 固定 CA · 后台重试 #3`，状态 `ok=true,retryAttempt=3`，待发/任务清除。恢复原配置后无待发/任务、外部仅锚点+updates、审计/config 未动、`/health` 200 | `round138-report-live-refresh.json`、`round138-live-report-status/` |
| 成功升级后残留 in-flight 标记误报（R140 修复） | R139 真实 38→39 成功后进程重启，`update_install_inflight` 标记（目标 39）残留；旧构建下次打开设置页显示假 `后台安装未完成/等待超时`。修复：`UpdateInstallInFlight.isAlreadyInstalled(marker>0 && current>=marker)`；`resumeSilentInstallIfAny` 命中则静默清标记返回；目标>当前仍走等待+90 s 超时。`UpdateInstallInFlightTest` 7 项（+2）；JVM 60 suites/302 tests。真机 R140 kiosk `d6a1656e…`：注入目标 38=当前 38 → 无等待/超时提示、正常 `检查更新`、标记清空；注入目标 39 已过 95 s → 仍显示超时+`再次尝试`、标记清空、重启正常 | `round140-inflight-fix/`、`round140-inflight-fix-rotation-lab.json` |
| 内置 WiFi 连接页（R142） | 新增 `TeWifiActivity`：当前连接/已保存/扫描附近/密码框/手动 SSID+密码/返回声谈；`WifiManager` WPA/WPA2/开放网络；WPA3 专用/EAP 明确拒绝；Device Owner 自动授予定位用于扫描；`配置 WiFi` 不再启动系统 Settings（旧方案回退）。真机 R142 kiosk `0217cd98…`：页内显示当前 `OnePlus Open` 与已保存网络；扫描出附近网络；点按加密网络弹密码框；返回设置→主界面正常。未做：实际连新热点、忘记网络 UI | `round142-wifi-native-ux/` |
| 实时进度：思考/工具/用时（R143） | 桥接 `GET /shengtan/progress?turnId=…`：带 `X-F300-Turn-Id` 的回合每 350 ms 折叠 DSH 事件（turn/start、step/start、job/registered、tool/call、tool/result、assistant reasoning/tool-call、turn/end）→ `steps[]/thinking/toolCalls/elapsedMs`；App `fetchProgress` + `progressTicker` 500 ms 更新等待气泡（`已等待 N 秒` + 步骤）；最终气泡 `用时 X 秒` + `过程` 摘要持久化到 `ChatMessage.meta`；`TurnProgressTest` 3 项、bridge-unit **23/23**、JVM 62 suites/310 tests、gate 43/43。**崩溃教训**：首版轮询器引用未定义 `closing` 致 14:26:13 DSH host 崩溃；已传 `() => closing` 并全 try/catch，520 ms 在途 mock 测试覆盖 tick；真实短回合实测运行中 `开始处理/思考中…`、完成 `elapsedMs=1378`、HTTP 200、无崩溃。边界：F300 桥默认 `allowHostTools=false`（正常回合无 shell 工具；tool 步骤由 mock 覆盖，启用后才显示）；真实回合未吐 reasoning 文本只显示占位；F300 真机 PTT 的步骤 UI 未实际观察 | `round143-live-progress.json`、`round143-progress-live/` |
| 统一简单气泡 + Markdown + A2UI 徽标 + 用时（R142） | `VoiceReply` 与普通回复共用 `assistantBubble`（旧花哨麦克风/波形卡不再用于会话）；`MarkdownFormatter` 标题/粗斜/代码/列表/引用/链接/删除线 + `plainText`；`MarkdownFormatterTest` 5 项；JVM 61/307；实时回复带 `A2UI · VoiceReply · DSH · provider/model` 徽标与重播；历史 DSH transcript 为纯文本无 A2UI 徽标；`ChatMessage.meta` 存 durationMs；最终气泡 `用时 X 秒`；等待气泡 `已等待 N 秒`（`updatePendingProgress` 预留 steps）；真机历史气泡 Markdown 渲染核对。未完成：思考/工具调用/工具返回步骤（需桥接进度端点 + DSH 重载，演示后做）；实时新气泡/用时未真机 PTT 观察 | `round142-wifi-native-ux/`、`round142-wifi-native-ux.json` |
| 轮换演练（R140 lab） | 临时 lab 构建加入一次性 `release-2027-lab` 公钥（lab 私钥用后删除）；`release-2027-lab` 私钥签清单 → `发现新版本 v0.4.2-nextkey-lab`；交叉错配两种 → `更新清单签名验证失败…`；旧钥 v1 → `发现新版本 v0.4.2-legacy-oldkey`；lab 构建已由官方 R140 覆盖，官方构建仍仅 `release-2026` | `round140-rotation-lab/`、`round140-inflight-fix-rotation-lab.json` |
| 更新清单 keyId/v2 签名（R134） | `keyId` 绑定 `f300-update-v2` 载荷 + 内置 keyring（当前仅 `release-2026`→现有发布公钥）；`sign_update_manifest.py --key-id`；未知 id 明确拒绝并提示升级，无 v1↔v2 降级；旧 v1 仍接受。JVM `StatusAndUpdateTest` 10 项（+2）；总 60 suites/297 tests。真机 R134 kiosk `638e2e5a…`（测试清单 `ac71f7d` 经 jsDelivr）：`0.4.2-https-keyid` → `发现新版本 v0.4.2-https-keyid`；`0.4.2-https-badkeyid`（release-2099）→ `暂时无法检查更新` + 「当前版本尚未支持的签名密钥（keyId=release-2099）；请先升级…」；旧 `0.4.2-https-public` v1 仍 `发现新版本 v0.4.2-https-public`。Runbook：`docs/release-key-rotation-runbook.md`。**边界：当前仍只有一把生产钥，未生成/登记下一把私钥，轮换未实际执行** | `round134-keyid-rotation.json`、`round134-keyid/`、`docs/release-key-rotation-runbook.md` |
| 交互效率（R123） | 长按 A 连续删除：450 ms 起、75 ms/步、删空自停、冲突态中文提示；OS 自动重复的 82 个 `repeatCount>0` DOWN 被忽略不叠加节奏；**一次撤销恢复整段**（真机 26 字草稿 26→0→26）；按键说明页文案已同步 | `round123-delete-repeat-manual.json` |
| TTS/播报 | Matcha/Piper 离线合成、试听、彩灯律动、TTS 预热、长回复；R82 新 ORT 库下试听+ASR 正常 | `round72-*`、`round82-acoustic-*`、`round79-*` |
| Kiosk/安全 | PIN PBKDF2 哈希、错误锁定/跨重启冷却、re-arm；审计单调锚点+哈希链+Android Keystore HMAC+应用内校验；root 重算/降级均被设备检测；恢复后绿色 | `round80-keystore-hmac-kiosk-audit.json`、`round80-settings-*` |
| OTA | 清单 URL 校验、RSA 验签、版本/降级拒绝、SHA-256/大小校验、TLS/DNS/超时/HTTP 500 中文映射、下载失败原地重新检查；**真实 37→38 OTA 成功**：回环 HTTP+adb reverse，发现 v0.4.1/38→下载→静默会话 `id=166403558`（23:36:49 created→23:37:13 committed）→系统换包/自动拉起，82s 内 `versionCode=38/0.4.1`、`lastUpdateTime=23:37:24`、`firstInstallTime` 不变；会话/草稿/审计链/Keystore/DO/Kiosk 全部保留；真实公网 HTTPS 签名清单读取（httpbin.io/Amazon 证书） | `round85-ota-*`、`round85-settings-audit-38.*`、`round85-final-main.*`、`round73-*`、`round74-*`、`round75-*`、`round78-*`、Round58 记录 |
| 设备/运行态 | F300/DOSMONO T2 Android 7.1/API24；Kiosk LOCKED、Device Owner；visitor `/health` ok/v1.2.0；LED 守护绿色待机；frpc 常驻；重启/进程恢复多轮验证 | 各轮最终状态与 `REMEDIATION-STATUS.md` |
| 草稿/UI | 多行草稿、限高 160dp + 自绘滚动条、光标可见；主题/大字体覆盖主界面/设置/Agents/扫码/旧 VoiceUi；审计状态行 | `round62/68/72/80/82` 记录 |
| DSH/Agent | 44 个声谈会话（43 原 + App 验证），live bridge 正常，真实 DSH 回复/A2UI 中文卡片/朗读；会话迁移到官方目录 | `round64/67/69/70` 记录、`docs/te-native-dsh.md` |

## 4. 未关闭风险登记（按优先级）

| 优先级 | 项 | 现状 / 影响 | 建议下一步 |
|---|---|---|---|
| **P0** | OTA 失败/PENDING/回滚分支未闭环 | **37→38 成功路径已闭环**（R85）。**R86**：minSdk 29 包被安装前校验拒绝；debug 签名包触发 DO 拒绝并修复误导性回退 UI。**R91**：临时 release 签名 v39（缺失必需 uses-library）真实进入 DO 静默会话，`02:03:57 session result status=7 FAILED INSTALL_FAILED_MISSING_SHARED_LIBRARY`，系统重启 HOME 后 `UpdateInstallReceiver` 写结果 prefs；**发现并修复**重开设置页看不到持久失败结果的 bug（`UpdateInstallNotice`，显示「后台安装未完成 / 更新包与当前系统不兼容… / 重新检查」后清空 prefs），真机遗留记录验证通过；设备保持 38/0.4.1。仍未真机演练：`PENDING_USER_ACTION`、90s 超时、commit 前失败、升级中断电/回滚、真实移动网络耗时 | 构造 PENDING/超时/断电场景或明确 OEM 回滚边界；在 0.4.2/39 上回归 |
| **P0** | 生产 HTTPS 更新源与密钥轮换 | 仅用第三方 echo（httpbin.io）验证真实公网 HTTPS 签名清单；无生产托管/CDN/灰度/可用性；发布密钥轮换流程未演练；Android 7 不信任 Let's Encrypt YE2 链（须用 Amazon/DigiCert/SSL.com 等并在旧设备实测） | 选定并部署生产 HTTPS 主机（设备信任的 CA 链），演练灰度/回滚/密钥轮换；把 CA 要求写入运维手册（已记 `docs/ota-deployment.md` §8） |
| **P1** | 更新源单点/备用镜像/弱网下载 | **R115 真实公网 HTTPS 阳性**：临时清单指向 `https://mirrors.aliyun.com/ubuntu/dists/noble/Release`（254,968 B 公开文本，非 APK；sha `26758a13…`）；预置 65,536 B `.part`+meta；设备发现 v0.4.2-https-transport 后点下载约 **4.6s** →「更新包不是声谈安装包」，updates 清空、包保持 38/0.4.1、boot 225 未变、无新崩溃。证明 Android 7.1 系统 CA 信任链下公网 HTTPS 下载+大小/SHA-256/归档校验可用；Range 续传与逻辑/主机 206 一致，但设备实际 Range 头为推断（阿里云无服务端日志；回环 R93/R109 已直接观测 206）。R94 GitHub 直连阴性、R115 阿里云 HTTPS 阳性；仍无自有生产 HTTPS 主源/密钥轮换/大文件吞吐/CDN 多区域实测。 | 部署自有 HTTPS 更新源并实测 TLS/大文件/Range/吞吐/密钥轮换；真实弱网/满盘；GitHub 仅考虑作稳定代理后的备用镜像 |
| **P1** | 更新源单点/备用镜像/弱网下载（R109 旧行） | **R109 真实重启续传**：限速下载临时目标 29,163,520 B → `adb reboot`（boot_count 224→225）→ `.part` 持久化 56,754,176 B + `.meta` → 重启后检查/下载 → `Range=bytes=56754176-` 206 续传 243,348,475 B → 完整通过大小/SHA-256 后被安装前校验拒绝；`updates/` 清空、包保持 38/0.4.1。R87 mirrors、R88 Range、R90/R93 取消重启、R109 真实重启均通过；真实 GitHub/HTTPS CDN 仍不可测（R94 设备直连 GitHub 阴性）。 | 继续找稳定窗口验证真实 HTTPS 源；真实弱网/满盘/多区域 CDN |
| **P1** | 更新源单点/备用镜像/弱网下载（旧行） | **R94 真机直连 GitHub 阴性**：公开 Release 资产仅 1856 B（主机可 200 获取），设备两次下载约 30s/23s 均「网络超时，请检查 WiFi 后重试」，保持 38/0.4.1；当前设备 Wi-Fi 直连 GitHub 连 1.8 KB 都不可用，不宜作直连/唯一更新源。R87 签名 mirrors 回退、R88 Range 续传、R90/R93 回环弱网/取消重启演练均通过；自有 HTTPS/CDN + mirrors 仍为推荐。 | 若仍要用 GitHub，需经稳定代理/镜像或换网络实测；优先自有 HTTPS 主源+备用镜像；真实弱网/满盘/多区域 CDN | R93 已验：取消下载并强停应用后重启，`.part/.part.meta` 持久化，重新下载用 `Range=bytes=<partial>-` 206 续传成功（104,988,672 B → 195,113,979 B），随后完整通过大小/SHA-256 校验。 | 真实 GitHub/HTTPS CDN 传输仍因主机网络不稳未完成实测（本轮下载中断/后续 TLS 失败，结论不成立）；继续找稳定网络窗口验证；真实弱网/满盘/多区域 CDN |
| **P1** | 更新源单点/备用镜像/弱网下载（旧行） | R87 已支持签名 `mirrors` 回退；R88 已支持 Range 断点续传（`.part` 按 `sha256:size` 绑定、严格校验 206 Content-Range、同源重试一次、可切 mirrors 续传）与磁盘空间预检，本机回环断连演练通过；但**真实 GitHub/HTTPS CDN 镜像未实测**（API24 证书链/302/速度/Azure Range 行为），未在真实弱网/满盘下演练。 | 在 Android 7.1 真机实测 GitHub Release/其他 HTTPS 镜像；真实弱网/满盘演练；多区域 CDN；生产仍以自有 HTTPS 主源 + 备用镜像为方案 |
| **P1** | frp 隧道服务器证书校验 | **R121 可选证书固定（CA + serverName）**：`issue_invite.py` 可选 `frpTlsCa`/`frpTlsServerName` → 配对 URI 与 Agent 侧 frpc 配置携带固定参数并写 `frps-ca.pem`；F300 `FrpTlsPin` 校验、`AgentInvite`/`AgentRegistry` 持久化（损坏 pin 失败关闭）、`FrpConfigBuilder` 输出 `transport.tls.trustedCaFile`/`transport.tls.serverName`、`EmbeddedFrp` 写私有 CA 文件并在停用/解绑删除；旧配对配置逐字节不变。真机 frpc 0.72.1：`verify` 接受 pinned 配置；假 TLS frps 实测 pinned-ok（CA+serverName）→ TLSv1.3 握手成功+12 B 登录前导；badca → `x509: certificate signed by unknown authority`；badname → `certificate is valid for frps.example.test, not wrong.example.test`；legacy 无 pin → 仍与私有测试 CA 握手成功（证实原风险）。JVM 55/260、Python 4 项。**仍开放**：生产 frps 仍是现有证书，未部署受控 CA/SAN 证书；未真机用 pinned 邀请重新配对/连真实 pinned frps（演练为内置 frpc 手动测试配置连本机假 TLS 服务器）；Agent 侧需用新配置部署；邀请 URI 随 PEM 变长。 | 为 frps 配置带 SAN 的受控证书；用含 `frpTlsCa`/`frpTlsServerName` 的新邀请重新配对并真机验证真实 pinned frps；Agent 侧部署新配置；密钥/证书轮换流程 |
| **P1** | Kiosk 审计回滚/整份删除 | HMAC 阻止重算/降级；R89 起设置页正常时显示短链头指纹（如 `f28c1d7d…3b35ba`）供操作员外部记录，contentDescription 提供完整 64-hex 链头 + MAC 起始序号，真机与链文件一致；但 root 清空审计+Keystore 密钥、回滚旧快照仍不能本地防，且**尚无自动定期上报/管理端或 OTA 对账**。 | 管理端/OTA 对账或定期自动上报锚点；操作员流程写入运维手册；真机触发 64KiB 轮转；`pin_migrated` 签名路径真机验证 |
| **P1** | 审计外部锚定/上报 | **R120 定时巡检/告警脚本**：`tools/release/audit_anchor_watch.ps1` 周期调用收集器写巡检日志；异常（回滚/分叉/校验失败 exit 3、无效 exit 4）追加告警日志并支持 `-StopOnAnomaly`；本次运行出现过异常则最终退出码非 0（即使后续恢复）；设备不可用仅 WARN、最终 exit 2；全健康 exit 0。真机 3 周期 `FIRST_SEEN→UNCHANGED_OK×2`、无告警、exit 0；合成 fork/rollback/ok=false → exit 3 各 1 条告警；fork 后健康仍 exit 3；adb 不存在 2 周期 exit 2 无告警。**不自行注册计划任务/不发邮件或分页**（退出码 + 告警日志为集成点）；设备离线仅 WARN 不产生告警行；工具信任收集器/应用 `ok`。 | 由 MDM/管理员配置周期执行与告警通道；设备离线超时也升级告警；真实回滚/分叉现场演练 |
| **P1** | 审计外部锚定/上报（R119 旧行） | **R119 持久待发 + JobScheduler 指数退避补发**：POST 仍失败时把锚点 JSON 存应用私有 `audit-anchor-pending.json`（400 B，不含令牌）并调度持久 JobScheduler 任务（id `0x46533001`，最小延迟 5s、网络 ANY、退避 10s 起、每待发锚点最多 5 次后台尝试；成功清空并取消任务）。真机：服务器未启动时重启应用 → 待发 400 B + attempts=0、任务 PERSISTED；启动回环服务器后 JobScheduler 历史 START 间隔约 10.4s/20.5s/40.4s，第 4 次成功，服务器收到 200/400 B/exportedAt=1798007880237 与本地锚点一致（期间未重新打开应用）；待发/任务清除。JVM 55/255（+3 `AuditAnchorOutboxTest`）。**边界**：最多 5 次后台尝试；超限后待发保留到下次恢复；跨重启持久任务未单独演练（仅 PERSISTED 标志）；设备实测回环 HTTP；新锚点覆盖旧待发；管理端需去重。 | 跨重启持久任务演练；真实 HTTPS 管理端 TLS/令牌轮换；MDM 定时采集告警 |
| **P1** | 审计外部锚定/上报（R118 旧行） | **R118 单次瞬时失败重试**：`AuditAnchorReporter.post` 对 I/O 异常/超时、HTTP 5xx、408、429 在 300ms 后重试一次；其他 4xx 不重试。JVM 54/252（500→204 成功、401 不重试、429→204、500×2 false）；真机回环服务器首次 500 → seq1 500 exportedAt=1798005787527、seq2 200 同一 exportedAt（重试成功）、seq3 200 新 exportedAt；锚点 ok=true/seq=4/head `f28c1d7d…3b35ba` 一致。**仍无指数退避/抖动/持久重试队列**（进程死亡或长时间离线不补发）；设备实测回环 HTTP；管理端需去重。 | 持久重试队列/离线补发；真实 HTTPS 管理端 TLS/令牌轮换/失败演练；MDM 定时采集告警 |
| **P1** | 审计外部锚定/上报（R117 旧行） | **R117 远程上报 Bearer 令牌**：`auditAnchorToken` 私有配置；非空时 POST 加 `Authorization: Bearer <token>`（仅请求头，不进正文/日志/外部文件）；空令牌不加。真机回环服务器要求令牌否则 401：2 次 POST 均 accepted=true、400 B、正文不含令牌、exportedAt 与锚点一致；清理后审计字节/config 未动。JVM 54/250（令牌头/正文无令牌/空令牌无头）。**仍无重试队列/令牌轮换**（改私有 config 轮换）；设备实测为回环 HTTP，生产 HTTPS 仅策略/JVM；管理端需去重。 | 部署真实 HTTPS 管理端并演练 TLS/令牌轮换/失败重试；MDM 定时采集告警 |
| **P1** | 审计外部锚定/上报（R116 旧行） | **R116 异常路径真机演练**：篡改链头 → 应用锚点 `ok=false`、head/shortHead/macFromSeq=null、reason 明确；收集器 `VERIFICATION_FAILED` exit=3 + ALERT；恢复备份字节后 `ok=true`、head `f28c…`、`UNCHANGED_OK` exit 0。异常导出/收集告警已真机闭环（此前仅 JVM/合成）；篡改方式为单次链头替换，未复跑其他形式；恢复后审计 mtime 变为 13:36（字节/哈希与备份一致）。 | 保持外部台账保管；更多篡改形式（截断/追加/MAC 剥离/整份删除）演练；MDM 定时采集告警 |
| **P1** | 审计外部锚定/上报（R115 旧行） | **R113 可选远程上报**：`auditAnchorUrl` 配置后，应用启动/恢复时把锚点 JSON POST 到 HTTPS（或回环 HTTP 测试）端点；真机回环实测 2 次 POST 各 400 B、头/正文正确（seq 4、head `f28c1d7d…3b35ba`、totalLines 43、chainedLines 4、macVerified true、macFromSeq 3、exportedAt 与最新锚点一致）；清理后 config 恢复、审计链未动。JVM 54/248（含 URL 策略/POST/失败处理）。**仍无重试队列/鉴权令牌**；设备实测为回环 HTTP，生产 HTTPS 仅策略测试；管理端需按 serial+seq/head 去重。 | 部署真实 HTTPS 管理端并演练 TLS/鉴权/失败重试；MDM 定时采集与告警；真实回滚演练 |
| **P1** | 审计外部锚定/上报（R112 旧行） | **R112 自动刷新锚点**：`MainActivity.onResume` 校验后自动写 `audit-anchor.json`（无需打开设置页）；真机安装/启动后 exportedAt 1797999355196→1798000483587、seq=4/head 不变、审计链/config 未动；收集器 `UNCHANGED_OK`。**仍非后台定时/远程 HTTPS 推送**；需 MDM/管理员定期运行 `collect_audit_anchor.ps1` 并保管离机台账；异常路径未真机演练。 | 配置 MDM/计划任务定期采集告警；可选后台定时 HTTPS 上报；真实回滚场景演练 |
| **P1** | 审计外部锚定/上报（R111 旧行） | **R111 外部保管/对账工具**：`tools/release/collect_audit_anchor.ps1` 拉取锚点→校验→追加离机 JSONL 台账并检测 `ROLLBACK_SUSPECTED`（seq 倒退）/`FORK_SUSPECTED`（同 seq 不同 head）/`VERIFICATION_FAILED`（exit 3）、无效锚点（exit 4）。真机两次采集 `FIRST_SEEN`→`UNCHANGED_OK`（seq 4/head `f28c1d7d…3b35ba`）；合成回滚/分叉/异常/无效均按预期 exit 3/3/3/4。仍非后台自动推送；需管理员/MDM 定时执行并保管台账；工具信任应用 `ok` 标志，不自行复算 MAC。 | 配置 MDM/计划任务定期采集与告警；可选后台定时导出/HTTPS 上报；演练真实回滚场景 |
| **P1** | 审计外部锚定/上报（R110 旧行） | **R110 锚点导出**：打开设置页校验后自动写 `/sdcard/Android/data/com.f300.aiptt/files/audit-anchor.json`（schema f300-audit-anchor/1，含 ok/reason/seq/完整 head/shortHead/MAC 计数/exportedAt；异常时 head=null；temp+rename）；真机 400 B 实测 head `f28c1d7d…3b35ba`、totalLines 43、chainedLines 4、macVerified true、macFromSeq 3；审计链/config 未动。**仍非后台/远程自动上报**；需管理端/MDM 定期取走保管并与工单/OTA 对账；外部文件与日志同机，防回滚依赖外部保管。 | 管理端/MDM 定期采集与对账；可选后台定时导出/HTTPS 上报；对账流程演练 |
| **P1** | 设备可用性/恢复（R100 事故） | **已关闭（R105 解决）**：R100 第二次 app instrumentation 触发 ROM InstrumentationWatcher/system_server 崩溃（04:36:27）；R105 方案 C ROM 修复模块（Magisk `f300_services_instrumentation_fix`，修补 `services.odex` 内嵌 dex 的 InstrumentationWatcher NPE）真机验证通过（`TtsQualityInstrumentedTest` OK 57.774s、boot_count 224 未变、无新增 system_server_crash）；设备恢复在线并清理测试包/WAV；事故记录 `docs/incident-2026-12-23-instrumentation-crash.md` 标 RESOLVED；R106 起多轮真机/重启/干净克隆正常。 | 保持模块；重大升级后复验；重刷 system 后按 `docs/rom-instrumentation-fix-plan.md` 重装模块；避免高频 instrumentation |
| **P1** | 真人语音与 TTS 听感 | **R114 带分隔符号码**：`matchFormattedPhone` 整号识别 `-`/空格分组号码（7–12 位白名单；日期/范围不匹配）；真机 small.en：`138-0013-8000` →「138-0013-8000」✅（修复前「138-00-138-thou-der」）、`400-830-9418` →「400-830-9418.」✅（修复前「400-839-408」）、space/landline 正常；日期/尾段 ASR 修复前后均不稳（展开未改，音频时长相近），需人工听感确认；`+86`/括号格式暂不支持。JVM 54/250。 | 人工听感确认日期/长号码；支持国家码/括号格式（如需要）；更大模型复测 |
| **P1** | 真人语音与 TTS 听感（R113 旧行） | **R108 号码前引导停顿**：`expandPhoneNumbers` 在 ASCII 字母/数字后的号码前补 `. `；原始句「We need 3 or 4 agents online, or call 13800138000.」→ small.en「…or call 138-001-38000.」（首组 138 正确；第二组漏一个 3；R107 为 13-00-13-8000）；带句号 `call. one three eight…` → 完整「138-0013-8000」；中文夹号码时 small.en 可识别数字 13800138000，中文部分 tiny 仅部分识别（混合语言 ASR 限制）。JVM 53/243。仍需人工听感/更大模型确认；仅一个号码模式声学验证。 | 人工听感确认整句与混合句；更大模型复测；其他号码模式声学抽检 |
| **P1** | 真人语音与 TTS 听感（R107 旧行） | **R107 长号码二次修复**：新增 `expandPhoneNumbers` 将 ≥7 位/前导零数字展开为英文逐位词组并用句号分组（3-4-4 等），先展开再分段；纯号码 `13800138000` 经生产 TTS→Whisper small.en **完整「1 3 8 0 0 1 3 8 0 0 0」**（修复前「balingling」）；整句「…call 13800138000.」→「…call 13-00-13-8000.」（仅首组漏一个 8）；JVM 53/242。仍需人工听感确认整句/其他号码模式；仅小模型筛选。 | 人工听感确认；更大模型复测；其他号码长度/中文夹杂号码的声学抽检 |
| **P1** | 真人语音与 TTS 听感（R106 旧行） | **R106 生产英文 OOV 实测**：临时生产路由探针（8 条）Whisper small.en 对 AI/hello/Agent WiFi/not AI content/F300/offline/45%/WiFi/email/3 or 4 agents 基本可辨；发现长号码 13800138000 被读成巨大基数（「13-duh-uh…」/「call 13.」）。已修 `PiperEnglishTokenizer` 长数字逐位+逗号分组（11 位 3-4-4），5 项 JVM 测试；真机复测 08 由乱读变为「…call 138.」（small.en）/「…1-3-8.」（base.en）：不再乱读、首组可辨，但后两组仍未被 Whisper 完整转写，**需人工听感/更大模型确认**；其他 OOV 仅单次小模型筛选。中文 TTS→ASR 仍 3/3（R100）。 | 人工听感确认长号码完整可懂度；必要时调整分组/语速或改用其他读法；更大模型复测；真人 WER |
| **P1** | 真人语音与 TTS 听感（旧行） | **R102 复核**：Whisper small.en 与 base.en/tiny 一致把生产英文句的 offline 听成 flying（品牌/句式可辨）；Matcha 原始英文探针 small.en 仍差（AI→Oh, you saw that.；Agent WiFi→거치 와와 等）。静态：Piper 前端 `english_lexicon.tsv` 已含 offline `ˈɔflaɪn`/ai/agent/wifi，tokenizer 正常查表 → 非缺词/拼读 bug，疑为 Piper lessac-low 声学音质或 Whisper 偏差；**需人工听感/更大模型确认**。生产英文仅测一句，AI/Agent WiFi/not AI content 未在生产路由下测。可复现脚本 `tools/release/whisper_tts_screen.py`。设备仍不可达（连续第 2 轮）。 | 设备恢复后清理并复核；人工听感确认 offline/AI 等 OOV；若确为 Piper 音质问题，考虑换声/升级英文引擎/词典补充；真人 WER | **R100 客观初测**（本机 Whisper base.en/tiny）：生产路由中文 TTS→生产 ASR **3/3 准确**；生产英文句品牌/句式可辨，但「offline」被两模型误听为 Flying/AirFline（需人工/更大模型确认）；原始 Matcha 英文 OOV 探针（AI、hello、Agent WiFi、not AI content、F300/offline）转写差（非生产 Piper 路由，但提示 Matcha 英文弱）。小模型局限存在，仍需真人听感/更大模型验收。**设备事故**：R100 第二次 app instrumentation 触发已知 ROM InstrumentationWatcher/system_server 崩溃，设备 04:36:27 后 ADB/USB 失联、>10min 未恢复；当前设备不可达，最终状态未核验，需物理断电/重新插拔；测试包 com.f300.aiptt.test 与测试 WAV 待恢复后清理；后续避免在该 ROM 运行 instrumentation。 | 设备恢复后清理测试包/WAV 并复核 app/审计/健康；TTS 听感用人工或更大模型确认 offline/AI 等 OOV，必要时修词典/替换英文声音；真人语音 WER | ASR 仅用声学回环（TTS 外放→麦克风，内容/准确率非真人）与一条 test_zh 基准；Piper/Matcha 真机听感/OOV 未人工验收；R82 仅测一条语音+一次声学 PTT | 组织真人安静/嘈杂环境 WER 与延迟测试；Piper/Matcha 听感与 OOV 词表抽检；保留测试音频/脚本 |
| **P1** | 无障碍（TalkBack/大字体 PIN） | **大字体 PIN 弹窗已验（R92）**：应用字体 `xlarge` 下退出 PIN 弹窗标题/三行说明/输入框/「取消」「确认退出」均在 480×800 屏内无截断（按钮 82×61、106×61）；Back 取消不改审计/guard；恢复原 config 后审计/guard 未变。设备仍无 TalkBack 包，未人工听读/未测候选卡 xlarge 与对比度。 | 安装 TalkBack 或人工逐页听读；补候选卡 xlarge 与对比度修复；错误/锁定/正确 PIN 流程已由 JVM+历史真机覆盖，本轮未重做以免改审计 |
| **P1** | 稳定性/热/长稳/CI/许可 | **R99 单次连续 75 轮（28 分 39 秒）**：PSS 44.4–52.6 MB 锯齿波动（峰值第40轮 52,591、末次 52,173，无单调上升）；温度 zone0 29.98→37.83°C（+7.85°C）、zone1 30.96→39.00°C（+8.04°C）；电池 100%/20.0°C；PID 全程稳定；`F300AsrPerf` 179 行（final=true 5），**0 FATAL/0 ANR/0 崩溃**；草稿累积 186 字后 63 次撤销清空；审计/配置/健康未变。累计 R95+R96+R97+R99 = 135 轮约 55 分钟。许可（R98）：Piper lessac 指向未复核 Blizzard 2013 条款（潜在商业 blocker）；ASR/标点/Matcha/Vocos 无随包许可文本；内部试点可带风险继续，公开/商业分发许可未通过。仍无 60 分钟长稳、OTA/审计事件风暴/重启/弱网混合、托管 CI。 | 法务复核模型条款/必要时替换英文声音；可选 60 分钟 soak；托管 CI | R95+R96+R97 累计 60 轮约 26.5 分钟，0 FATAL/0 ANR，PID 稳定；R97 PSS 平台期后回落。**许可（R98）**：`THIRD_PARTY_NOTICES.txt` 已按实际 INT8 资产更正并补 ORT MIT / kaldi-native-fbank Apache-2.0 文本；新增 `docs/model-license-review-0.4.1.md`：**Piper en_US-lessac-low 的 MODEL_CARD 指向 Blizzard 2013 lessac 数据许可（未复核，潜在商业 blocker）**；ASR/标点/Matcha/Vocos 无随包许可文本。**内部试点可带风险继续；公开/商业分发许可未通过。** 仍无单次连续 30–60 分钟长稳、OTA/审计事件风暴、重启/弱网混合、托管 CI。 | 法务复核 Piper lessac / 上游模型条款，必要时替换英文声音；单次 30–60 分钟 soak；托管 CI | R95 10 轮 + R96 20 轮 + **R97 30 轮（累计 60 轮约 26.5 分钟；R97 单独 30 轮约 11.5 分钟）**：0 FATAL/0 ANR/0 崩溃，PID 全程稳定；R97 PSS 45,700→峰值 52,357（第20轮）→49,911 KB（平台期后回落，非单调增长）；温度 zone0 30.76→36.26°C、zone1 31.76→37.39°C；电池 100%/20.0°C。许可：`THIRD_PARTY_NOTICES.txt` 已按实际 INT8 TTS 资产更正并补全模型 SHA-256、本地修改的 ORT(MIT)/kaldi-native-fbank(Apache-2.0) 说明，新增两份上游许可证文本；**模型再分发条款仍未独立确认**。仍无单次连续 30–60 分钟长稳、OTA/审计事件风暴、重启/弱网混合、托管 CI。 | 设计单次 30–60 分钟 soak（周期采 PSS/温度/电量、含 OTA/审计事件/重启）；建立托管 CI；推进模型许可/上游条款复核 | R95 10 轮（~5min）+ **R96 20 轮（~9.5min，累计 30 轮 ~15min）**：0 FATAL/0 ANR/0 崩溃，PID 全程稳定；R96 PSS 40,493→峰值 50,104（第12轮）→44,508（第14轮）→47,593 KB（非单调增长，GC/释放迹象）；温度 zone0 31.55→36.26°C、zone1 32.56→37.39°C；电池 100%/20.0°C；R96 逐轮草稿抓取失败、草稿累积后手动 6 次撤销清空，审计/配置未变。仍无 30–60 分钟长稳、OTA/审计事件风暴、重启/弱网混合、托管 CI、许可清单复核。 | 设计 30–60 分钟 soak（周期采 PSS/温度/电量、含 OTA/审计事件/重启），建立托管 CI 与 license/NOTICE 复核 | **R95 短时声学压力**：10 轮 TTS 试听→真实 F9 5s→离线 ASR→撤销（约 5 分钟），0 FATAL/0 ANR/0 崩溃，PID 稳定；温度 zone0 30.76→33.12°C、zone1 32.56→33.37°C；Native Heap 7035→12725 KB、Dalvik 1761→6476 KB、Java 2504→7328 KB（末次总 PSS 40,537 KB；未采基线总 PSS，需更长 soak 复核）；审计/配置未变。仍无 30–60 分钟长稳、OTA/审计事件风暴、重启/弱网混合、托管 CI、许可清单。 | 设计 30–60 分钟 soak（周期采 PSS/温度/电量、含 OTA/审计事件/重启），建立托管 CI 与 license/NOTICE | 无 30–60 分钟连续 PTT/TTS 热测与内存/温度曲线；无托管 CI（仅同机 clean clone）；第三方模型/库许可证清单未完成 | 设计 soak（连续 PTT/TTS/OTA/审计事件）记录温度/内存/PSS；建立托管 CI；整理 license/NOTICE |
| **P2** | ASR 最坏松手延迟 / QGEMM | 松手时仍在说话最坏约 2.5–4.7s（在途预览不可取消 + 全量解码）；DQMM/ARMv7 QGEMM 占 42.9%，尚未有更快的自研内核 | 在 `qgemm_bench` 基础上实验自定义/特化内核或图融合；用生产 sherpa A/B 验证；评估双 recognizer/可取消推理 |
| **P2** | A2UI 真实模型/发送/多轮 | 真实 DSH 会话与 A2UI 卡片已通，但真实大模型 DraftProposal/多轮边界/异常回复覆盖仍有限 | 补充真实模型长对话/异常/取消/重试回归 |
| **P2** | 其他 | Kiosk 4 位 PIN 熵有限、无应用内改 PIN UI、无递增惩罚；内置 frpc 监督整进程被杀；TTS filler 对比；扫码确认三态/超时；旧 VoiceUi 等 | 按产品优先级排期 |
| **P3** | 文档/证据本地化 | `verification/audit-2026-12-21/` 被 gitignore（仅本地）；干净克隆复用本机 `.toolchain`/密钥/Gradle 缓存，主机侧 Python/bridge 已有托管 CI（R128 host-ci）；Android 构建/干净克隆仍为本地流水线（非托管 CI） | 发布时归档证据包；逐步把关键证据/脚本纳入可复现流水线 |

## 4.1 产品化缺口（对外销售前，R122 评估）

> 触发：R122 用户误删主机 `C:\workspace\software\frp` 导致 F300 隧道对端离线。恢复后发现这不是单次误操作，而是「Agent 侧 frpc 靠用户手工安装/启动/保活」的产品化缺口；也说明对外销售前需要默认托管中继服务与 Agent 侧零安装分发。

| 缺口 | 现状与证据 | 对外销售前的最低要求 |
|---|---|---|
| Agent 侧 frpc 分发与守护 | DSH 插件/桥接本体只监听 `127.0.0.1:11435`；主机侧 `frpc.exe` 需用户自行下载、放置、启动、保活（本次误删即导致 0 在线）。Microsoft Defender 将官方 `frp_0.72.1_windows_amd64.zip` 判为威胁（本机 2026-12-23 17:26:09 threatId 2147939874；12-17 还检测过 Downloads 下 frpc.exe threatId 335323），直接随包分发会被误报/隔离。R122 已加 `tools/agent-pairing/agent_frpc_manager.ps1`（固定 SHA-256/大小/版本校验、Install/Start/Stop/Restart/Status、可选登录自启 .cmd 生成）作为第一步，但仍是脚本而非签名安装包。 | 正式签名安装包/服务（自动更新、崩溃自启、防火墙规则）；向 Microsoft 提交误报申诉或改用自研隧道 SDK；把 frpc 安装纳入配对流程，用户无需手工放置二进制 |
| 默认 frps 托管服务/租户/计费 | 当前为自建 frps（单一入口）+ 静态 token；邀请手工携带 `frpsAddr/frpsPort/frpsToken`；无默认服务、无租户隔离、无限流/SLA/订阅计费。 | 多地域托管中继（受控 CA/SAN 证书接 R121 固定、按设备/Agent 短期凭证、租户隔离、限流、监控、SLA）；扫码即用的默认配对；硬件含首年服务 + 按设备/年续订；保留自带 frps/私有化部署给大客户 |
| 信任与合规 | 中继承载 F300 与用户 PC Agent 之间的业务文本；语音识别/TTS 在端侧。运营方中继意味着信任转移。 | 明确 E2E 加密边界与是否落盘、数据出境/个保法评估；提供审计与数据保留策略；敏感客户走自带 frps/私有化 |
| 其他商业化门槛 | 模型许可未通过（Piper lessac 等）；Windows 二进制/更新通道签名；托管控制面（OTA/审计锚点收集）与定价模型未定义。 | 法务复核或替换英文声音；代码签名证书与更新签名/回滚；云控制面与计费系统设计 |


> **R136 更新（2026-12-25）**：`agent_frpc_manager.ps1` 新增 `-Action Watch/Unwatch` + `agent_frpc_watchdog.ps1` 守护：受管 frpc 被强杀后 watchdog 在一个间隔内检测并重新 `Start`（实测 ~5 s 恢复登录/代理与 `/health` 200，重启计数/心跳/日志落盘）；`Stop` 先停 watchdog。**但 11:01 复核发现 watchdog 心跳停在 10:56:14Z、受管 frpc 与其同时消失（err 日志 10:56:17 记录 `^C`），守护并未长期存活**：只对「watchdog 存活期间的进程强杀」有效（~5 s 自愈），长期保活需无 console/服务/自启启动并定位 Ctrl+C 来源；11:02:24 再次 Watch（watchdog 26540/frpc 13556），`/health` 200，长期存活待观察。仍未纳入配对自动安装、未注册自启/计划任务、未解决 Defender 误报与签名分发，**零安装/分发缺口未关闭**；frpc 静默退出根因仍未定位。

**建议路线**：近期把 Agent 侧 frpc 安装/自启纳入配对流程（`agent_frpc_manager.ps1` 可直接作为安装器内核）；中期上线默认 frps 托管 + 设备激活/订阅/配额 + 扫码即用配对，同时保留自带 frps；长期评估自研/内置隧道 SDK，降低对 frp 二进制的依赖与 AV 误报风险。

## 4.2 R123 复核：长语音 ASR 归因、长按连删与本 ROM 的 instrumentation 限制（2026-12-24）

**背景（使用者反馈）**：「F300 上跑的是新 ASR 优化版吗？连续 1→30 报数不稳、丢字多、草稿没救回——是方法问题还是新版本 bug？」

**① 版本核对（是最新）**：设备 `com.f300.aiptt` = `versionCode 38 / 0.4.1`、kiosk base.apk SHA-256 `a237bebf…`（与 dist 逐字节一致）。ASR 相关改动全部是该构建的祖先提交：`bbdba00`（R79 预览需求驱动：300 ms 首解、解完有 180 ms 新音频即再解）、`efada73`（10 s 增量分段）。**没有未部署的 ASR 优化**，因此「不是新版本 bug、也不是漏了新版本」。

**② 定量归因（不是方法单一因素，也不是回归）**：TTS 外放→麦克风回环，三探针各跑「1→30」，判分必须离线重算（探针自带 greedy 匹配会被 `二十` 吞掉 `二十一`，会误判）：

| 探针 | 修复前 | 静音感知分段后 |
|---|---|---|
| A 连读无停顿（gap 40 ms，22.4 s） | 22/30 | 28/30 |
| B 每数停 350 ms（31.7 s） | 23/30 | 26/30 |
| C 单次全量解码（无分段、无流式） | 8219 ms → 22/30 | 8215 ms → 27/30 |

关键量化：预览 `decodeMs` 随未提交音频线性增长（287→4122 ms，修复后 max 4310 ms）、`previewDecodeTotalMs` A 26.2 s / B 37.0 s；B 的音频已推进到 15,600 ms 而预览文本**停更 6.6 s**，且预览文本会回退改写；final 复用末次预览（`reusedPreview=true`、`decodeMs=0`）所以「松手后草稿没有救回更多」。**C（完全不分段）同样只有 22/30** → 分段不是丢字主因；结论是「一次长按连读 30 个数不停顿」的方法 + 既有预览全尾音重解的吞吐局限 + 模型对密集数字的固有精度三者叠加。静音感知分段（切点落到 ≥120 ms 静音、最小段长 4 s）在真机复跑**无回归**（cadence 仍线性、finalMs A 3559/B 4590 ms），精度改善属方向性。

**③ 使用建议（可立即执行）**：1→30 分 2–3 次按键、每约 10 个数停 0.5 s 让预览追平；不要指望单次 45 s 长按一次报完。

**④ 遗留改进（已登记，未实做）**：把预览改成**只解最后 N 秒尾窗**（而不是每次重解全部未提交音频），可把 `decodeMs` 从线性增长压成近似常数；见 `verification/audit-2026-12-21/REMEDIATION-STATUS.md`。

**⑤ 长按连删已上线并真机验证**：见 §3 表与 `round123-delete-repeat-manual.json`。Android 7 的 `input keyevent` 只支持 `--longpress`，真机长按须 root `sendevent /dev/input/event0`（scan code 68 = A/删除）。

**⑥ 本 ROM 的 UI instrumentation 不可用（新确认，影响回归策略）**：

- 现象：任何启动 `MainActivity` 的 androidTest 在 `ActivityScenario.launch` 处 45 s 超时（含历史上通过的 `SendCancelInstrumentedTest`，今天同样失败于 line 86）；不启动 Activity 的 `ConversationVaultInstrumentedTest` 仍 `OK (1 test)`；force-stop 后重试无变化 → **环境问题**（Device Owner + lock-task + Kiosk guard 自动拉起主界面）。
- 处置：`DeleteRepeatInstrumentedTest` 用 try/catch + `Assume.assumeNoException("MainActivity cannot be launched from instrumentation on this kiosk ROM; run on a device without lock-task.")` 降级为跳过，真机 `OK (2 tests)`（两项跳过，elapsed 103 s）；UI 类仪器测试在本设备只能当骨架，真跑需换无 lock-task 设备。
- **坑（务必写入运维手册）**：instrumentation 会把 Kiosk 关掉（`ui.xml kiosk_enabled=false`、`mLockTaskModeState=NONE`），`tools/release/recover_after_instrumentation.ps1 -Apply` **不会自动重开**；须手工：设置入口 427,77 → 下滑 → 「开启 Kiosk」`[367,396][448,457]`（tap 407,426）→ 确认「Kiosk 正在运行 · 单应用锁定」且 `mLockTaskModeState=LOCKED` → 返回 50,45。`dpm list-owners` 在该 ROM 不是有效命令。
- 观测噪声：instrumentation 会在 dropbox 产生 `system_server_wtf` 条目（非 crash）；dropbox 目录已达 1000 条轮换上限，因此历史 `system_server_crash` 计数会因轮转而下降（42→41），**不能据此判断「崩溃减少」**，应以 boot_id 未变 + 无新 crash 条目为准。
- 访客 `/health` 真机核对已通（`adb forward tcp:19102 tcp:18102` → 200 / v1.2.0），**前置条件是主机侧 frpc 在跑**（本轮 pid 26772，`loginSuccess=True proxyStarted=True`）；frpc 不在跑时该项不是缺陷而是未满足前置。

## 4.3 R124：长语音有界预览分段（已实做，2026-12-24）

**回应 R123 遗留项**：R79 需求驱动预览让每次预览重解全部未提交尾音，导致 `decodeMs` 随音频线性增长、长按后段文本刷新越来越慢。R124 在 `VoiceEngine.kt` 引入 `StreamingSegmentPolicy`：

- 预览（`final=false`）：未提交尾音 >4.5 s 时，从 `minEnd=1.5 s` 到 `limit=3.5 s`（可滑入 +1 s 内的停顿）用 R123 的静音感知切点提交已完成短语；已提交文本永久保留、不再重解；预览只解剩余尾音（通常 ≤3 s）。无合格停顿时回退最安静帧，切点仍限制在 [2.5 s, 3.5 s]。
- 最终（`final=true`）：仅追加剩余尾音；若尾音 >11 s 仍按 R123 的 10 s 静音感知规则提交（`FINAL_MAX_MS=10000`）。
- 每段提交写 `F300AsrPerf: segment final=… fromMs=… toMs=… decodeMs=… chars=…` 便于后续真机诊断。

**真机配对 A/B（同一组持久化 TTS clips：23.31 s 连读 / 32.30 s 每数停 350 ms；临时探针已删）**：

| 指标 | R123 基线 `a237bebf…` | R124 `bccfd8ce…` |
|---|---|---|
| 连读预览 decode 最大（两次） | 8414 / 3888 ms | **1742 / 1959 ms** |
| 连读完成间隔最大（两次） | 8430 / 3923 ms | **1767 / 1991 ms** |
| 连读预览 decode 均值（两次） | 3063 / 2018 ms | **1006 / 1011 ms** |
| 暂停句预览 decode 最大 | 3908 ms | **1629 ms** |
| 23.3 s 连读整段 wall（两次） | 47.0 / 28.5 s | **25.2 / 25.8 s** |
| 最终判分：连读 / 暂停 / oneShot | 28 / 26 / 28（/30） | **27 / 26 / 28**（/30） |

**准确率解读**：这组 TTS clips 存在弱发音（「七」clip 有效语音仅约 40 ms，「五」几乎无 ≥0.012 RMS 帧；「十一/十八」两版 oneShot 都混淆），所以基线对同组音频也仅 28/30；有界版多缺的 1 个字是弱「七」clip 落在首段（0–3260 ms）较短上下文中。对真实人声，切点均落在 ≥120 ms 的低能量停顿中，不会把词从中间切开。结论：**长按吐字速度问题已修复（≤约 2 s 刷新）；最终准确率与基线相当（同音频 ±1 字）**；但单次长按不停顿连读 30 个数仍是 Paraformer 的固有高密度难点，建议分 2–3 次按键、每约 10 个数停 0.5 s。

**遗留**：真人声学 WER/延迟未测；无停顿长语音（如极快报数）仍会回退最安静帧，可能切在词内；提交段的识别错误会保留到 final。工具：`tools/eval/score_counting_asr.py`（DP 最大按序匹配）+ 6 项单测；`StreamingSegmentPolicyTest` 7 项。

## 4.4 R125：审计锚点真实公网 HTTPS 上报验证（2026-12-24）

**目的**：关闭 R113–R119 遗留边界「设备只测过回环 HTTP，真实公网 HTTPS 管理端未测」。在设备 R124 `bccfd8ce…` 上用临时 `auditAnchorUrl` 实测三类公网 HTTPS 端点，原 47 B config 事后恢复。

| 端点 | 主机 curl（应用同款头/正文） | 设备结果 | 证书链 / 原因 |
|---|---|---|---|
| `https://echo.zuplo.io/post` | 200 | **成功**：两次启动后待发/重试任务均不存在，锚点 exportedAt 1798103522769、1798103606592 更新 | zuplo.io ← GTS WE1 ← GTS Root R4（由 **GlobalSign Root CA** 交叉签名，设备根库 `b0f3e76e.0` 存在） |
| `https://httpbin.org/post` | 200，回显正文==锚点 JSON、`X-F300-Audit-Anchor` 正确 | **TLS 失败**：DNS 已解析（54.172.45.38/44.209.237.184）；待发 `audit-anchor-pending.json` 400 B 保留 + 持久任务待执行（重试 job 运行 attempts=1） | Let's Encrypt YE2 → Root YE → ISRG Root X2（X1 交叉签名）；设备 148 个根中 **无 ISRG/Let's Encrypt、无 GTS/Google Trust、无 Amazon/ZeroSSL/Sectigo** |
| `https://ntfy.sh/<topic>` | 200，消息正常回显（id 57JuVrMgQvs3） | 同上失败；主机轮询主题仅见主机探针消息、无设备锚点，待发 attempts=1、任务保持 | Let's Encrypt YE1 → Root YE → ISRG Root X2；设备不信任 |

**结论**：① F300 Android 7.1 的系统信任库较旧（148 根，含 GlobalSign/DigiCert/USERTrust 等，无 2021 后新根）；真实公网 HTTPS 上报只有在端点证书链可验证时才成功（zuplo 已验证两次，成功清空 outbox/取消任务）。② 使用 Let's Encrypt 新链的现代端点（ntfy/httpbin/postman-echo）在设备上 TLS 失败，**主机可访问不代表 F300 可访问**；失败时应用按设计保留待发锚点并由 JobScheduler 退避重试（fail-closed，非静默成功）。③ **产品要求**：生产审计管理端证书需锚定 Android 7.1 受信根（GlobalSign/DigiCert/USERTrust 等）或后续为 `AuditAnchorReporter` 增加可配置的 CA 固定；当前失败原因无日志（best-effort 静默），建议补失败日志/指标。

**边界**：真实 HTTPS 成功仅证明 2xx/TLS；精确 400 B 正文/头由 R113 回环服务器捕获，并以同正文 curl 验证 httpbin/ntfy 可接受；Bearer 令牌仅回环验证（R117）；失败根因由设备根库 + 主机同请求 200 + 设备失败/成功对照推断，未取到应用异常日志；仅一个成功端点（第三方 echo 服务，非生产管理端）；ntfy 测试主题含非敏感锚点哈希/计数与主机探针，无令牌/秘密；无产品/APK 改动，最终 kiosk `bccfd8ce…` 未变。

## 4.5 R126：审计锚点上报可选 CA 固定与失败诊断（已实做，2026-12-24）

**回应 R125 发现**：F300 Android 7.1 根库不含 ISRG/GTS 等新根，现代 Let's Encrypt 管理端会 TLS 失败；同时原上报静默失败无日志。R126 产品改动：

- `config.json` 新增可选 `auditAnchorCaPem`（PEM CA 包，私有配置；空=系统信任库）。非空时 `AuditAnchorReporter` 构造只信任该 PEM 证书的 `SSLContext`（**不加入系统根**，仍强制主机名校验），用于私有 CA/自签或兼容管理端；无效 PEM 使上报视为关闭且不建连接/不排队；token 仍仅走 `Authorization` 头、绝不入正文/日志/PEM。
- 新增 `F300AuditAnchor` 诊断日志：成功 `post ok host=… http=200 attempt=1 pinnedCa=true`；失败 `post failed … http=503 retryable=true` 或 `post error … SSLHandshakeException: … Trust anchor …`（host+异常类+截断详情，不含 token/正文/PEM）。
- 新增 `AuditAnchorTlsPinnedTest` 5 项（真实 `SSLServerSocket` + 测试 PKI，测试资源 `app/src/test/resources/audit-tls/` 仅用于单测、不进 APK）；JVM **58 suites / 283 tests**、bridge 22/22、gate 43/43。

**真机验证（kiosk `1ec61b2f…`，主机 Python HTTPS 服务 127.0.0.1:18443 + adb reverse，测试 CA 签发 server.pem，SAN `localhost,127.0.0.1`）**：

| 场景 | 服务器侧捕获 | 设备侧 | logcat |
|---|---|---|---|
| 带 `auditAnchorCaPem=ca.pem` + `auditAnchorToken=r126-demo-token` | 2 次 POST（17:44:07/17:44:10），各 400 B；`Authorization: Bearer r126-demo-token`（tokenOk=true）；`X-F300-Audit-Anchor: f300-audit-anchor/1`；正文无 token；exportedAt 1798105444594/1798105448406 = 最新本地锚点 | 无待发文件、无重试任务 | `I F300AuditAnchor: post ok host=127.0.0.1 http=200 attempt=1 pinnedCa=true` |
| 同 URL/token，去掉 CA | 请求数保持 2（无新请求） | `audit-anchor-pending.json` 400 B + attempts=1；`JOB #u0a92/1179856897` 待执行（fail-closed） | `W F300AuditAnchor: post error host=127.0.0.1 attempt=1/2 pinnedCa=false SSLHandshakeException: java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.` |

**结论**：私有 CA/自签或受控公网 CA 的管理端可通过 `auditAnchorCaPem` 与 F300 建立受信任 TLS 并完成锚点上报（头/正文/令牌全部服务器侧核实）；不带固定 CA 时旧系统库仍拒绝不可信链并按设计保留待发/重试；失败原因现在可在 logcat 直接看到。清理后设备恢复原 47 B config、boot 225、LOCKED、无待发/任务、审计/config 未动、隧道 `/health` 200。

**边界**：设备实测是本机 TLS 服务+私有测试 CA，不是公网管理端；固定的是信任锚（CA），不是叶证书，且无 CRL/OCSP/自定义 TLS 版本策略；CA/token 仅私有 config.json（无设置 UI/远程下发）；诊断仅 logcat；测试私钥只在测试资源。

## 4.6 R127：审计锚点待发队列跨真实重启自动补发（验证，2026-12-24）

**目的**：关闭 R119 遗留边界「跨重启的持久任务/待发补发未演练」。

**过程（R126 kiosk `1ec61b2f…`，boot 225 起）**：临时 `auditAnchorUrl=http://127.0.0.1:18086/audit-anchor`，主机服务器与 adb reverse 均不可达时启动应用 → `audit-anchor-pending.json` 400 B（`exportedAt=1798106806375`）、`JOB #u0a92/1179856897 .AuditAnchorRetryJobService` PERSISTED、logcat 两次 `ConnectException: Connection refused`。**18:07:19 `adb reboot`** → 18:08:13 boot_completed，**boot_count 225→226**，应用/Kiosk 自动恢复（MainActivity t0、LOCKED、frpc 已起）。重启后端点仍不可达：onResume 生成新锚点 `exportedAt=1798106888357` 并覆盖待发；18:08:16、18:08:26 JobScheduler 自动重试均 `Connection refused`。18:08:42 启动主机回环服务器、18:08:43 设 adb reverse → **18:08:47 logcat `F300AuditAnchor: post ok host=127.0.0.1 http=200 attempt=1`；18:08:49 服务器收到 POST 200 / 400 B / `exportedAt=1798106888357`**（`X-F300-Audit-Anchor`、`Content-Type` 正确）→ 待发文件消失、任务不再调度；期间未打开应用操作。清理后设备 boot 226、kiosk `1ec61b2f…`、LOCKED、无待发/任务、审计 3056B+189B 链、config 47B、`/health` 200、LED 绿色、无新崩溃。

**结论**：待发队列与自动重试链在真实重启后自动恢复，端点可达即送达并清空，无需用户干预；TLS 上报与 CA 固定已在 R125/R126 单独验证。

**边界**：重启前待发的 `1798106806375` 版本被启动后新锚点覆盖，实际送达的是重启后的 `1798106888357`；Kiosk 自动启动并重新调度同一任务 ID，因此未隔离验证「未被应用重排的持久任务实例独立跨重启触发」；有意正常重启非断电；回环 HTTP。

## 4.7 R128：托管 CI（GitHub Actions host-ci，已上线并验证首次成功）

- 新增 `.github/workflows/host-ci.yml`：`push`（main）/`pull_request`/`workflow_dispatch`；`permissions: contents: read`；job `host-tests` on `ubuntu-latest`（timeout 10min）：
  1. `actions/checkout@v4`；`actions/setup-python@v5`（3.12）；
  2. `python -m unittest discover -s tools/agent-pairing -p 'test_issue_invite.py' -v`（4 项：邀请/FRP TLS pinning）；
  3. `python -m unittest discover -s tools/eval -p 'test_score_counting_asr.py' -v`（6 项：DP 评分器）；
  4. `actions/setup-node@v4`（22）；`node tools/dsh-a2ui-bridge/scripts/bridge-unit.mjs`（22/22）。
- 本地等价复跑：4 tests OK（0.059s）、6 tests OK（0.003s）、bridge 22/22 passed。
- 推送提交 `3ed90e4` 后自动触发 **run 51564912233**（host-ci #1，run_number 1，attempt 1，event push，head `3ed90e4…`）：`created 10:23:33Z → updated 10:23:57Z`，**status=completed, conclusion=success**；job 159368974569「Host unit tests (Python + DSH bridge）」runner GitHub Actions 1000007692，所有 step（checkout、Python setup、invite 测试、scorer 测试、Node setup、bridge 测试、post steps、Complete job）均 `success`。通过 GitHub REST API 公开端点核对（HTTP 200）。
- 结论：主机侧工具链新增托管 CI 自动回归；与本地 `build_release.ps1`/`verify_clean_clone.ps1`/真机 gate 互补。
- 边界：托管 CI 不含 Android 构建/JVM 单测/干净克隆/真机（hosted runner 无 Windows 工具链、Android SDK/NDK、模型资产、物理 F300）；runner 原始日志 ZIP 需仓库 admin（API 403），以公开 run/job/step 结论 + 本地等价输出为证；actions 按主版本 tag 引用未锁 SHA；未配置 branch protection/required check；无产品/APK 改动。

## 4.8 R129：公网 HTTPS 更新运输端到端自检（合同验证，2026-12-24）

**目的**：在 R115（回环清单 + Aliyun HTTPS 资产）基础上，验证**清单本身也由公网 HTTPS 提供**时的完整运输与镜像回退。新增两份发布密钥签名的**非生产自检清单**（`deploy/update/test-manifests/`，提交 `f196d95`；README 说明用途与清理）：`versionCode=39`，目标资产为 `https://mirrors.aliyun.com/ubuntu/dists/noble/Release`（254,968 B，SHA-256 `26758a13…`，公开文本非 APK）；public 的 `apkUrl` 直指该文本；mirror 的 `apkUrl` 指向 jsDelivr 上不存在的 `missing-primary.bin`（主机 curl 404）、`mirrors=[Aliyun Release]`。清单由 `cdn.jsdelivr.net/gh/theBigGavin/F300-AI-PTT@f196d95...` 提供（证书链 Sectigo R46→USERTrust RSA，设备根库受信）。

| 路径 | 设备 UI（R126 kiosk `1ec61b2f…`，boot 226） | 结果 |
|---|---|---|
| 直连公网清单+资产 | `检查更新` → **`发现新版本 v0.4.2-https-public`** + notes → `下载并安装` → **`更新下载未完成` / `更新包不是声谈安装包`** | 清单公网 HTTPS 获取+验签成功；资产 254,968 B 公网 HTTPS 下载、大小/SHA-256 通过；存档校验拒绝非 APK；`updates/` 空、版本仍 38、base SHA 不变 |
| 镜像回退 | 首次检查瞬时失败：`暂时无法检查更新 / 无法连接更新服务器…`；立即重试 → **`发现新版本 v0.4.2-https-mirror`** → 下载 → **`更新包不是声谈安装包（已尝试 2 个更新源）`** | 主地址 jsDelivr 404 → 回退 Aliyun 镜像（公网 HTTPS）；下载+大小/SHA 通过后存档拒绝；`updates/` 空、版本不变 |

**结论**：无需改产品代码，公网 HTTPS 的「清单验签 → 资产下载 → 完整性校验 → 存档拒绝」直连与 `mirrors` 回退两条运输路径均真机端到端通过；主机侧 jsDelivr 两份清单 200、缺失主地址 404。清理后设备恢复原 47 B config、boot 226、kiosk 未变、LOCKED、无新崩溃、隧道 `/health` 200。

**边界**：清单为测试专用、目标为第三方公开文本而非 APK，未触发真实 37→39 安装/DO 会话（已由 R85/R91/R109 单独覆盖）；jsDelivr 是第三方 CDN（GitHub 源、@commit 固定），mirror 清单首次检查遇瞬时失败、重试成功，UI 仅通用连接错误；未验证生产托管源、密钥轮换、多 CDN 对比（`raw.githubusercontent.com` 为 Let's Encrypt YR2/ISRG X1，设备不信任）；测试清单保留在公开仓库（不可安装任何东西），不应配置为生产 `updateUrl`。

## 4.9 R130：host-ci 供应链加固（SHA 固定 + 语法检查 + Dependabot 非主更新，2026-12-24）

- `.github/workflows/host-ci.yml`（`c6df410`）：`actions/checkout@11d5960a…`（v4/4.4.0）、`actions/setup-python@a26af69b…`（v5/5.6.0）、`actions/setup-node@49933ea5…`（v4/4.4.0）改为不可变 commit SHA；checkout `persist-credentials: false`；新增 `python -m compileall -q tools/agent-pairing tools/eval tools/release` 与 `node --check index.js` / `node --check client.js` 步骤；原有 4+6+22 项测试保留。本地：YAML 解析 OK、compileall exit 0、node --check 0。
- `.github/dependabot.yml`：github-actions 周检、limit 5、`ci` 前缀；`eb273e3` 追加 ignore semver-major。Dependabot 启用后立即开出 3 个主版本 PR（checkout 4.4.0→7.0.1、setup-python 5.6.0→7.1.0、setup-node 4.4.0→7.2.0），**均未合并**；其 PR 运行 completed/success，说明 PR CI 生效；主版本升级未评审验证，待仓库管理员处理/关闭。
- 托管验证（API 本轮限流 → 公开 Actions HTML 内嵌数据 + badge）：badge `host-ci - passing`；加固提交 run **51569537501**、Dependabot 微调 run **51570543841** 均 `WORKFLOW_RUN_STATUS_COMPLETED / WORKFLOW_RUN_CONCLUSION_SUCCESS`；Dependabot PR 运行 51569896014、51570034375、51570043165 亦 completed/success。
- 边界：未取 API job/step 明细；固定在较旧主版本线；branch protection 未配置；托管 CI 仍仅主机侧测试/语法检查。无产品/APK 改动。

## 4.10 R131：静默安装进行中状态持久化与跨重建 90 秒超时恢复（产品改动，2026-12-24 19:00–19:15）

**问题**：`silentInstallInProgress`/`silentInstallStartedAt` 原为 `TeSettingsActivity` 字段；安装期间离开设置页或 Activity 被销毁后，90 秒超时与等待状态随 Activity 丢失；若 PackageInstaller 结果迟到或不返回，重新打开设置页没有提示。

**实现**：新增 `UpdateInstallInFlight`（`TIMEOUT_MS=90_000L`、严格 `>`、`remainingMs`、安装/超时节文案）+ `UpdateInstallInFlightStore`（私有 prefs `update_install_inflight`：`startedAtWallMs`、`versionName`、`versionCode`；无秘密）+ `SilentInstallMarker`。`TeSettingsActivity`：启动成功写 marker（墙钟），`onResume` 先消费持久化结果（SUCCEEDED/PENDING/FAILED 任意结果都清 marker），否则 `resumeSilentInstallIfAny()`：超时 → 清 marker 并显示原超时失败文案；未超时 → 恢复 `正在后台安装更新…`、原起始时间、disabled 按钮并继续轮询；`pollSilentInstall` 消费结果/超时均清 marker；`onDestroy` 保留 marker。新增 `UpdateInstallInFlightTest` 5 项；JVM **59 suites / 288 tests**，bridge 22/22，gate 43/43。

**真机故障注入（R131 kiosk `d663d050…`；root 写入私有 prefs，非真实 PackageInstaller 会话）**：

| 注入 | 设置页表现 | 清理 |
|---|---|---|
| 新 marker（`0.4.2-self-test`/BUILD 39）冷启动打开 | `正在后台安装更新…`；详情 `静默安装 v0.4.2-self-test（BUILD 39）…保留本机数据…`；`正在安装…` disabled | marker 保留（进行中） |
| 同会话等待跨过 90 s（host 计时 98.9 s 检查） | `后台安装未完成`；`后台安装等待超时（90 秒）；更新包仍保存在本机，可点右侧按钮重新尝试。`；`再次尝试` enabled | marker 清空为 `<map />` |
| 95 s 前开始的过期 marker 冷启动打开 | 立即显示同一超时提示 | 立即清空 |
| 持久化 `STATUS_PENDING_USER_ACTION(-1)`（`0.4.2-pending-test`/39）+ 新 marker | `需要确认安装`；`系统要求手动确认本次安装（v0.4.2-pending-test / BUILD 39）。请点「重新检查」重新获取更新后再次安装。`；`重新检查` | 结果+marker 均清空 |
| 持久化 `STATUS_SUCCESS(0)` + 新 marker | 正常更新区 `v0.4.1 / BUILD 38` + `检查更新`；无过期提示 | 结果+marker 均清空 |

清理后最终：boot 226、kiosk `d663d050…`、LOCKED、锚点 exportedAt 1798110739509、审计 3056B+189B 链与 47B config 未动、无待发、外部文件仅 `audit-anchor.json`+`updates/`（空）、隧道 `/health` 200、LED 绿色、无新崩溃、host frpc 20888。次晨 08:36 设备同构建/同 boot 在线。

**边界**：故障注入未触发真实 PackageInstaller 会话/真实 APK 安装/真实 PENDING/真实 90 s；超时用墙钟（跨进程/重启可用，但人工改时/NTP 跳变影响窗口）；Settings 关闭期间无通知，重开才呈现；延迟消费 PENDING 结果只给重查引导（无下载文件可自动重开安装器）；marker 清空后空 `<map />` 文件保留（同既有结果 store）。

## 4.11 R132：`verify_clean_clone.ps1` 停摆修复与 CLEAN-CLONE PASS 6/6（2026-12-25）

- 根因（R131 实测）：克隆新启动的 Gradle daemon/worker 继承重定向输出句柄，内联 `& powershell … *> $log` 在构建完成后等待管道 EOF → 额外停滞约 15 分钟，需手动终止克隆进程。
- 修复（`84c7e00`，仅 `tools/release/verify_clean_clone.ps1`）：`Start-Process` + 独立 stdout/stderr 文件重定向并每 500 ms 轮询 `HasExited`；立即 `$null = $buildProc.Handle` 以保留 `ExitCode`；3600 s 预算；非空 stderr 合并进主日志；`Stop-CloneGradle` 仅停止命令行含克隆目录的 `java.exe`，构建后与所有清理分支调用；不再触碰主树 daemon。
- 验证：PowerShell 解析 OK；子进程冒烟返回 exit 7；HEAD `84c7e00`（mainDirty=False）干净克隆：Gradle `BUILD SUCCESSFUL in 8m 36s`、BRIDGE 22/22、gate 43/43、**六项全部 MATCH**、`compared=6 mismatches=0 elapsed=548.9s`、clone 自动清理、**CLEAN-CLONE PASS**；无人工干预、无残留克隆 JVM。wrapper 548.9s vs Gradle 516s，仅 ~33s 额外开销。
- 产物不变：kiosk `d663d050…`（297,284,675 B）等六项哈希与 R131 归一后一致；示例清单 canonical `4a88d7b9…1a135321` 不变。托管 CI 对 `84c7e00` run 51704210901 success。
- 边界：仅本机 Windows/PS5.1；杀进程过滤仅 java.exe+克隆路径；超时 1h；单次 PASS。

## 4.12 R133：审计锚点上报状态文件与详细投递结果（产品改动，2026-12-25 10:00–10:30）

**问题**：R125/R126 后失败原因只在 logcat；运维从外部只能看到 `audit-anchor.json` 与待发/任务状态，无法直接知道最近一次投递结果（HTTP 码/异常/是否固定 CA/第几次后台重试）。

**实现**：新增 `AuditAnchorReportStatus.kt`（纯模型/JSON/清洗）与 `AuditAnchorReportStatusStore.kt`（原子写外部 files 目录 `audit-anchor-report-status.json`；禁用上报时删除）；`AuditAnchorReporter.postDetailed` 返回 `AuditAnchorReportOutcome`，`post` 为其 `.ok` 包装；`MainActivity` 成功/失败写状态，`AuditAnchorRetryJobService` 每次后台尝试写状态（`retryAttempt=1..5`、`pendingRetained=!delivered`、`exportedAt` 取自待发锚点）。状态字段：`schema`、`exportedAt`、`attemptedAt`、`ok`、`httpCode`、`errorClass`、`errorDetail`、`attempts`、`pinnedCa`、`pendingRetained`、`retryAttempt`；**不含 token、PEM、URL、锚点正文**；成功时错误字段为 null；详情换行归一且截断 160、类名 80。新增 `AuditAnchorReportStatusTest` 6 项 + `AuditAnchorReporterTest` 详细结果 1 项；JVM **60 suites / 295 tests**，bridge 22/22，gate 43/43。

**真机（R133 kiosk `36456f05…`，boot 226；本机 TLS 服务 18443 + 测试 CA + token）**：

| 场景 | 外部状态文件（`/sdcard/Android/data/com.f300.aiptt/files/audit-anchor-report-status.json`） | 其他 |
|---|---|---|
| 带 `auditAnchorCaPem`（固定 CA）成功 | `ok=true, httpCode=200, errorClass=null, errorDetail=null, attempts=1, pinnedCa=true, pendingRetained=false, retryAttempt=0, exportedAt=1798164543911`（273 B；与本地锚点/服务器收到的 400 B 一致） | 服务器 2 次 POST tokenOk=true；无待发/无任务 |
| 同 URL/token 去掉 CA，失败立即态（~5 s） | `ok=false, httpCode=null, errorClass=SSLHandshakeException, errorDetail=「java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.」, attempts=2, pinnedCa=false, pendingRetained=true, retryAttempt=0, exportedAt=1798164573107` | 待发 400 B + attempts=0 + 任务 pending；服务器 POST 数保持 2 |
| 同一失败约 14 s（后台重试后） | 同文件：`retryAttempt=1, attemptedAt=1798164579033`（exportedAt/错误不变） | attempts=1、任务仍排下一次；logcat immediate + background 两组错误 |
| 恢复原 47 B config 并重启 | **状态文件被删除**；外部 files 仅 `audit-anchor.json`+`updates/`（空） | 无待发/无任务；锚点 exportedAt 1798164610656；boot 226、kiosk 未变、LOCKED、审计/config 未动、`/health` 200、LED 绿色、无新崩溃 |

**边界**：状态文件与锚点同作用域（外存不可用则写静默跳过）；仅保留最近一次结果（无历史，后台重试覆盖同文件，以 `exportedAt` 关联锚点代次）；无 UI 显示、不上传管理端；错误文案随系统/提供方变化且截断；配置不可读（loadError）时旧状态可能残留；本轮为本机 TLS+测试 CA，真实 APK 安装/PENDING/90 秒/断电仍开放。

## 4.13 R134：更新清单 keyId/v2 签名与发布密钥轮换就绪（产品/发布安全，2026-12-25）

**目标**：在不生成/不登记未来生产私钥的前提下，补上「更新签名密钥轮换」的代码与流程能力（原 P1 仅单把内置钥、无轮换机制）。

**机制**：
- **v1 旧格式**（无 `keyId`）保持不变：`f300-update-v1` + 字段（+mirrors），用内置 `RELEASE_PUBLIC_KEY_PEM` 验签；旧清单（示例、R129 自检）继续可用。
- **v2 新格式**：清单含 `"keyId"`；载荷 `f300-update-v2` + keyId + 原字段（+mirrors）。`UpdateSigning.RELEASE_KEYS`（keyId→公钥 PEM）当前仅 `release-2026` → 现有发布公钥；`verifyWithKeyId` 只用选中钥验签。未知/非法 keyId 明确报错并提示升级，**不回退默认钥、v1↔v2 不可互换**。
- **签名工具**：`sign_update_manifest.py --key-id release-2026 ...` 生成 v2 清单；不带仍为 v1。
- **测试**：`StatusAndUpdateTest` +2（现 10 项）覆盖匹配 keyId、keyId/字段/错钥篡改、v1 签名冒充 v2、去 keyId 降级、未知 id 升级提示、非法 id、生产 keyring 仅 release-2026；JVM 60 suites/297 tests、bridge 22/22、gate 43/43。
- **Runbook**：`docs/release-key-rotation-runbook.md`（离线生成下一把 RSA-2048 → 发含旧+新公钥的版本且仍用旧钥签 → 机队就绪后切 `--key-id` 新钥 → 退役旧钥；回退/泄露处置；当前缺口）。

**真机（R134 kiosk `638e2e5a…`，boot 226；自检清单 `ac71f7d` 经 jsDelivr 公网 HTTPS；目标为非 APK 的 Aliyun 公开文本）**：

| 清单 | 设备结果 |
|---|---|
| `0.4.2-https-keyid.json`（`keyId=release-2026`，v2） | `发现新版本 v0.4.2-https-keyid` + notes；`下载并安装` 可用 → **v2/keyId 验签通过**（未下载安装） |
| `0.4.2-https-badkeyid.json`（`keyId=release-2099`，发布钥签名但 keyring 无此 id） | `暂时无法检查更新`；详情「更新清单使用了当前版本尚未支持的签名密钥（keyId=release-2099）；请先升级到支持该密钥的版本」；按钮 `重新检查` → 未知 id 拒绝且不回退 |
| 旧 `0.4.2-https-public.json`（R129，无 keyId，v1） | `发现新版本 v0.4.2-https-public` → 旧格式向后兼容 |

清理后：恢复 47B config、删除 `/data/local/tmp/r134-*`、杀旧进程重启；最终 boot 226、kiosk `638e2e5a…`、LOCKED、锚点 exportedAt 1798165999102、审计/config 未动、外部文件仅 anchor+updates、隧道 `/health` 200、LED 绿色、无新崩溃。

**边界**：当前构建仍只内置 `release-2026` 一把生产钥；**未生成、未登记下一把生产私钥，轮换未实际执行**（属发布管理与密钥保管决策）；keyring 编译内置，无远程下发/CRL/HSM/机队版本遥测；旧版客户端只懂 v1/当前钥，切新钥前必须先发含新公钥的版本；真机仅验证「发现新版本」，未下载/安装真实 0.4.2 APK。

## 4.14 R135：签名工具与已提交清单的托管回归测试（2026-12-25）

- 新增 `tools/release/test_sign_update_manifest.py`（4 项）：v1 canonical 冻结；v2 keyId 绑定与 mirrors 尾段一致；CLI 用临时 RSA-2048 + openssl 实测 v1/v2 签名、篡改失败、输入 keyId 自动 v2、非法/空 keyId 拒绝；`deploy/update/test-manifests/*.json` 4 份 + `update-manifest-0.4.1.example.json` 共 5 份已提交清单全部对 `UpdateSigning.kt` 内嵌 `RELEASE_PUBLIC_KEY_PEM` 验签通过。
- `host-ci.yml` 新增步骤 `Python unit tests (release manifest signer + committed manifests)`（共 9 步）；本地 `Ran 4 tests in 2.793s OK`。
- 托管：提交 `cb74263` 的 **run 51711687638**（host-ci #21，02:45:23Z→02:45:54Z，约 31 s）`completed/success`（REST run detail 200；jobs/steps 接口限流；新步骤命令已本地验证）。
- 无产品/APK 改动；kiosk `638e2e5a…` 与 R134 干净克隆 PASS（`6988af3`）继续适用；无设备操作。

## 4.15 R136：Agent 侧 frpc 守护模式（`Watch` / `Unwatch`，2026-12-25）

- 现象：主机 frpc 反复在重连后无日志退出（无 crash dump/WER/Application error）；`Start` 无监督，每次需手工重启，期间隧道 `/health` 失败。
- 实现：`tools/agent-pairing/agent_frpc_watchdog.ps1`（WMI 直接启动的分离 PowerShell 循环，按 exe+ConfigPath 识别受管 frpc；缺失时调用 `manager -Action Start`；写 `agent-frpc-watchdog.json` 心跳/restarts 与 `agent-frpc-watchdog.log`）；管理器 `Watch/Unwatch/-WatchIntervalSeconds`、`Get-WatchdogProcess`/`Stop-Watchdog`、`Status` 增 watchdog 行、`Stop` 先停 watchdog、`InstallAutoStart` 模板改 `-Action Watch`（未注册）。
- 实测：解析 `parse_ok`；`Watch -WatchIntervalSeconds 5`（watchdog 5948/frpc 21172）→ 强杀 frpc 21172（10:51:18）→ watchdog 10:51:21 检测、10:51:23 新 frpc **30264** 上线，`restarts=1,lastStartExit=0`，`/health` 200（约 5 s 恢复）；`Unwatch` 只停 watchdog，frpc 30264 仍健康；`Stop` 停 frpc；再次 `Watch`（10 s，watchdog 29864/frpc 13260）→ `Stop` 报 `watchdogStopped=1`、12 s 无重新拉起且 `/health` 失败；最终 `Watch` → watchdog **25308**/frpc **27592**，10:53:27 心跳正常、restarts=0、`/health` 200。无关 frpc 23796 未触碰。
- **长期复核失败（11:01）**：7 分钟观察期间，watchdog 心跳停在 10:56:14Z，受管 frpc 27592 与其同时消失；`agent-dsh-20261225-105226.err.log` 于 10:56:17 记录 `^C`；watchdog 日志无退出行、restarts 仍为 0；11:01 `/health` 失败。历史 err 日志在 12-24 15:28、12-23 18:10 也出现 `^C` → console Ctrl+C/关闭类信号同时终止 WMI 启动的 frpc 与 watchdog。**R136 仅部分有效：强杀可自愈，但长期保活失败**；11:02:24 再次 Watch（watchdog 26540 / frpc 13556），11:02:31 `/health` 200，长期存活待观察。
- 边界：frpc 退出根因未定位；watchdog 与 frpc 共享 console 失效模式，且自身被杀/主机重启且未启用自启时无人监督（未注册自启、未做真实重启验证）；无 console/服务/自启启动方案未实现；崩溃循环会反复重启；仅 Windows PS5.1 手动验证；无产品/APK 改动，设备未变。

## 4.16 R137：设置页显示最近一次审计上报结果（产品改动，2026-12-25 11:20–11:45）

**背景**：R133 已把上报结果写到外部 `audit-anchor-report-status.json`，但只能 adb 拉取；R137 把最近一次结果显示在设置页审计完整性行下方，现场无需 adb。

**实现**：
- `AuditAnchorReportStatus.describe(status, timeZone)`：成功 → `审计上报：成功 · HTTP 200 · MM-dd HH:mm:ss · 固定 CA`（可选 `尝试 N 次`、`后台重试 #N`）；失败 → `审计上报：失败 · <time> · <errorClass>: <detail 前 56 字符>…`（`待补发` 仅在 pendingRetained、`后台重试 #N` 仅在 retryAttempt>0；无错误字段时省略）。绝不含 token/PEM/URL/正文。
- `AuditAnchorReportStatusStore.read(context)` 读取解析状态文件；`TeSettingsActivity.renderAuditIntegrity` 有状态时把该行换行追加到 `auditSub.text`、以 `；` 追加到 `contentDescription`；`auditSub.maxLines` 3→6；无状态文件时保持原样。链完整性颜色逻辑不变。
- 测试：`AuditAnchorReportStatusTest` 6→9（+3）；JVM **60 suites / 300 tests**，bridge 22/22，gate 43/43。

**真机（R137 kiosk `a3c186cb…`，installed 11:25:23，boot 226；本机 TLS 18443 + 测试 CA）**：

| 场景 | 设置页审计文本（实测） | 状态文件/其他 |
|---|---|---|
| 固定 CA 成功 | `审计完整性：正常 · 4 条链式记录，2 条设备 MAC 校验通过 · 链头 f28c1d7d…3b35ba` + 换行 + **`审计上报：成功 · HTTP 200 · 12-25 11:25:55 · 固定 CA`**（contentDescription 同样含该行） | `ok=true,httpCode=200,attempts=1,pinnedCa=true,pendingRetained=false,retryAttempt=0` |
| 去 CA 失败（首次抓取） | `…审计完整性：正常…` + **`审计上报：失败 · 12-25 11:26:44 · SSLHandshakeException: java.security.cert.CertPathValida… · 待补发 · 后台重试 #1`** | 首次后台重试已更新状态文件；详情截断，尾部 `not found.` 不显示 |
| 返回主界面再开设置（onResume 新锚点） | **`审计上报：失败 · 12-25 11:27:09 · SSLHandshakeException: java.security.cert.CertPathValida… · 待补发`**（新锚点立即失败尚无重试序号） | 磁盘随后由后台重试更新：`retryAttempt=1, attemptedAt=1798169235251, exportedAt=1798169229503`，attempts=2、任务 pending、服务器 POST 数仍 2 |
| 恢复原 47B config 并重启 | 仅 `审计完整性：正常 · … · 链头 f28c1d7d…3b35ba`（`has_report_line=False`） | 状态文件已删除；外部 files 仅 `audit-anchor.json`+`updates/`（空）；无待发/任务；boot 226、kiosk 未变、LOCKED、审计/config 未动、`/health` 200、LED 绿色、无新崩溃 |

**边界**：设置页只在 `renderAuditIntegrity()` 触发时（onResume 等）读取，停留在设置页期间后台重试更新不会实时推送（退出重开可更新）；上报失败不改变审计行颜色（颜色仍按链完整性，失败由文字表达）；详情截断 56 字符（完整内容见状态文件）；仅最近一次、无历史；未配置/外存不可用时无上报行；真机用本机 TLS+测试 CA，非公网管理端；真实安装/PENDING/90 秒/断电/生产密钥轮换仍开放。

## 4.17 R138：设置页审计上报行停留页面实时刷新（产品打磨，2026-12-25 11:45–12:05）

**背景**：R137 在设置页审计行显示上报结果，但停留页面期间后台 JobScheduler 重试更新状态文件不会实时反映。R138 仅补上行内实时刷新。

**实现**：`TeSettingsActivity` 增加 `auditBaseText`/`auditBaseDescription` 与 `reportStatusRefresh` Runnable（每 1 s 只读取 `audit-anchor-report-status.json`，重建 `auditSub.text`/`contentDescription` 的上报行）。`onResume` 末尾安排（1 s 后首次）；`onPause`/`onDestroy` 移除。`renderAuditIntegrity` 仍只在 onResume/审计事件时校验链并写锚点，现保存基础链文本后调用 `updateAuditReportLine()`；不重复验链、不重写 `audit-anchor.json`，链颜色逻辑不变。无新增 JVM 测试（生命周期/轮询行为）；JVM 60 suites/300 tests、bridge 22/22、gate 43/43 不变。

**真机（R138 kiosk `0488ce34…`，installed 11:51:05，boot 226；固定 CA 配置指向本机 TLS 18443，初始服务器与 adb reverse 均未启动）**：

| 时刻 | 设置页审计文本（同一屏，不离开） | 状态/服务器 |
|---|---|---|
| 11:51:53（打开设置页） | `审计完整性：正常 · … · 链头 f28c1d7d…3b35ba` + **`审计上报：失败 · 12-25 11:51:52 · ConnectException: Connection refused · 待补发 · 后台重试 #2`** | 待发 attempts=2、JOB pending；无服务器 |
| 11:52:09 / 11:52:11 | （不点击/不滑动）启动 TLS 服务器 pid 26412、设 adb reverse | — |
| 11:52:12 | — | JobScheduler 第 3 次重试成功：服务器收到 POST 400 B、Bearer tokenOk=true、exportedAt=1798170696473 |
| 11:52:16（同屏轮询） | 基础链行不变 + **`审计上报：成功 · HTTP 200 · 12-25 11:52:12 · 固定 CA · 后台重试 #3`** | 状态 `ok=true,httpCode=200,attempts=1,pinnedCa=true,pendingRetained=false,retryAttempt=3,exportedAt=1798170696473,attemptedAt=1798170732788`；待发清除、任务取消 |

清理后：恢复原 47B config、停服务器、移 reverse、删临时、杀旧进程重启；最终 11:53:31 boot 226、kiosk `0488ce34…`、LOCKED、锚点 exportedAt 1798170766496、审计/config 未动、外部仅 `audit-anchor.json`+`updates/`（空）、无待发/任务、`/health` 200、LED 绿色、无新崩溃；受监督 host frpc 13556 + watchdog 26540 仍存活（11:02:27 起 >51 分钟、restarts=0）。

**边界**：1 s 轮询仅在设置页 resumed 时运行；基础链文本仍是上次 render 的结果（不重复验链/不重写锚点）；状态文件被删则下一 tick 上报行消失；外部存储不可用无上报行；失败仍不改变审计行颜色；仅最近一次、无历史；真机为本机 TLS+测试 CA；真实安装/PENDING/90 秒/断电/生产密钥轮换仍开放。

## 4.18 R139：真实 OTA 升级演练（keyId v2 清单 + release 签名 0.4.2/39 测试包 → 恢复官方 38，2026-12-25）

**目的与结论**：关闭 R134「keyId v2 清单只验证了发现新版本」边界，端到端验证当前更新链路（发现→下载→校验→DO 静默安装→应用重启→数据保留），随后把设备恢复为官方 0.4.1/38。

- **测试包**：HEAD `07c04b5` 的临时干净 worktree 仅改版本为 0.4.2/39，`:app:assembleKiosk`；release 证书 `238906f6…` 与官方一致，非 debuggable，297,284,675 B，SHA-256 `6eae9fdd…`；未发布、已删除。
- **清单/源**：`--key-id release-2026` 的 v2 清单（canonical `74a8d3a8…`），`apkUrl=http://127.0.0.1:18080/…`；本机 HTTP 18080 + adb reverse；临时 `updateUrl`（原 47B 备份）。
- **升级（12:10:20→12:12:02，约 79 s）**：设置页 `发现新版本 v0.4.2`（283.5 MB）→ GET APK → 安装完成 `versionCode=39/0.4.2`，`lastUpdateTime=12:12:02`，`UPDATE_INSTALL_RESULT` 广播；`boot_count` 仍 226（无整机重启，应用重启）；base SHA 与测试包一致；`firstInstallTime` 不变；Device Owner/Kiosk/MainActivity t90/进程套件保留；临时 config、审计 mtime 13:36、锚点 seq4/head 保留；`updates/update.apk` 297,284,675 B。
- **恢复波折**：`adb install -r -d` 官方 38 被 Android 7 拒绝（`INSTALL_FAILED_VERSION_DOWNGRADE`；root `pm install -r -d`、现有包非 debuggable 时的 debuggable v38 bridge 也拒；logcat「Downgrade detected: Update version code 38 is older than current 39」）。→ 实验室恢复：release 签名 debuggable v39 等版本 `adb install -r` 成功（12:18:57）→ debuggable v38 bridge `-d` 成功（12:19:58）→ 官方 dist `0488ce34…` 等版本 `adb install -r` 成功（12:20:56，非 debuggable，base SHA 与 dist 一致）。
- **最终恢复态**：`versionCode=38/0.4.1`、base SHA `0488ce34…`、boot 226、main 10265/asr 10286/tts 10299/frpc 10319、MainActivity t99、LOCKED、Device Owner 声谈、原 47B config、审计 log/chain SHA（`def85c96…`/`0d3cdf4f…`）升级前后一致、锚点 exportedAt 1798172457473（seq4/head 同前）、外部仅 `audit-anchor.json`+`updates/`（空）、无待发、`/health` 200、LED 绿色、无新崩溃；watchdog 26540/frpc 13556 存活 >79min；临时服务器/APK/worktree 已清理；dist/示例清单未变（R138）。
- **边界**：测试包非正式发布；更新源为回环 HTTP（公网 HTTPS 分开验证）；仅现有 `release-2026` 钥；**生产回滚仍不支持/未演练——Android 7 降级保护使直接降级失败，本轮恢复是实验室 debuggable bridge 技巧，不是产品能力**；无整机重启/断电；未复检会话正文。

## 4.19 R140：修复成功升级后残留 in-flight 标记误报 + 一次性 lab 密钥轮换演练（2026-12-25）

**A. 真实 bug（R139 真实 38→39 升级暴露）**：12:12:02 升级成功、应用重启到 39 后，`update_install_inflight` 标记（目标 39）因进程被替换未被清理；旧 R138 构建下次打开设置页（12:29）显示假 `后台安装未完成` / `后台安装等待超时（90 秒）；更新包仍保存在本机…` / `再次尝试`，`update_install_result.xml` 为空，标记直到 90 s 超时分支才清。**修复**：`UpdateInstallInFlight.isAlreadyInstalled(markerVersionCode, currentVersionCode)`；`TeSettingsActivity.resumeSilentInstallIfAny` 读到标记后若当前构建已达到/超过目标版本，则静默清标记并返回（不显示等待/超时）；目标 > 当前仍走原等待+90 s 超时；缺失/损坏目标不视为已安装。`UpdateInstallInFlightTest` 5→7（+2）；JVM **60 suites / 302 tests**、bridge 22/22、gate 43/43。

**真机故障注入（R140 kiosk `d6a1656e…`，installed 12:41:18–12:42:03，base SHA 同 dist，非 debuggable，boot 226）**：

| 注入标记 | 预期/实测 |
|---|---|
| `started_at_wall=now`、`version_name=0.4.1`、`version_code=38`（=当前 38，模拟成功升级后重启） | 打开设置页仅正常 `v0.4.1 / BUILD 38` + `检查更新` + 审计行；**无**「正在后台安装更新…/后台安装未完成/等待超时」；标记清空为 `<map />`（65 B） |
| `started_at_wall=now-95 s`、`version_name=0.4.2-self-test`、`version_code=39`（>当前 38，真实未完成/超时） | 仍显示 `后台安装未完成` + `再次尝试` + `后台安装等待超时（90 秒）…`；标记清空；重启后恢复 `检查更新` |

**B. 轮换演练（lab-only）**：临时 worktree（HEAD `b451514`，产品源码同 `07c04b5`）仅在 `UpdateSigning.kt` 加入一次性 `release-2027-lab` 公钥（RSA-2048 公钥 DER SHA-256 `20deb6eb…86d216`；lab 私钥用后删除）；lab kiosk `8be78c8f…`（297,284,675 B，release 证书同官方，非 debuggable）`adb install -r` 覆盖官方 38（12:29:02，DO/Kiosk/config 保留）。本机 HTTP 18081 + reverse 实测：① `release-2027-lab` 私钥签同名清单 → `发现新版本 v0.4.2-nextkey-lab`；② lab 私钥签但声明 `release-2026` → `暂时无法检查更新` + `更新清单签名验证失败：内容可能被篡改或不是声谈官方发布`；③ 旧发布私钥签但声明 `release-2027-lab` → 同样拒绝；④ 无 keyId 旧钥 v1 清单 → `发现新版本 v0.4.2-legacy-oldkey`。lab 服务器/reverse/私钥/APK/worktree 全部清理；官方 R140 kiosk `d6a1656e…` 覆盖 lab 构建（12:42:03，非 debuggable，base SHA 同 dist）。

**最终设备态**（12:44:26–12:46:55）：boot 226、uptime 18:37；kiosk `d6a1656e…`；main 14830/asr 14848/tts 14860/frpc 14890；MainActivity t117；LOCKED；Device Owner 声谈；原 47 B config；in-flight/result prefs 空；无待发；外部仅 `audit-anchor.json`（ok/seq4/head `f28c1d7d…3b35ba`, exportedAt 1798173855710）+ `updates/`（空）；审计 log/chain SHA（`def85c96…`/`0d3cdf4f…`）未变；`/health` 200；LED 绿色；无新崩溃；watchdog 26540/frpc 13556 存活约 1h44m、restarts=0。

**演示就绪（用户 12:44 提出下午带 F300 给投资人、将连另一手机热点）**：已核对主机桥 11435 `/health` 200、隧道 `/health` 200、主机待机超时 AC/DC=0（不休眠）；F300 Agents 页显示 DSH-LOCAL 在线·隧道与 DSH 桥健康；「工作区与会话」经隧道列出 `F300` 工作区（9 个会话）且首项 **「生产就绪度分析继续开发」· 当前会话**；未改会话并返回主界面；电量 100% USB。步骤与热点注意事项见 `docs/demo-readiness-2026-12-25.md`。换热点本身未由我们操作；热点需可上公网、允许出站 TCP 50193；主机保持开机/联网/不休眠。

**边界**：修复用故障注入验证（未再真实升级 39 一次）；手动降级到低于残留标记目标的 lab 场景仍按未来标记超时；轮换仅一次性 lab 钥的发现/验签演练，官方构建仍只含 `release-2026`，生产下一把密钥生成/登记/保管未执行；R140 干净克隆见后续记录。

## 4.20 R141：OTA 回滚/恢复 Runbook + 只读演示自检工具（2026-12-25）

- **回滚 Runbook**（`docs/ota-rollback-and-recovery-runbook.md`）：依据 R139 实测，Android 7 拒绝非 debuggable 包降级（`INSTALL_FAILED_VERSION_DOWNGRADE`，`-d`/root `pm` 均无效）；**生产唯一受支持的恢复路径是 roll-forward**：撤回更新源清单止血 → 从上一良好源码/坏版本+最小修复构建**更高 versionCode** 的修复包 → gate/干净克隆/v2 keyId 签名 → 台架真实旧→新升级核对 → 灰度/放量。文档含 T0 事故流程、发布前回滚演练清单、实验室台架 debuggable bridge 应急恢复（R139 步骤；**非生产能力**）及未关闭 P0（生产回滚未实现、坏版本无法启动无现场恢复、RTO/SLA 未定、尚未真实 N+1 修复包演练）。
- **只读演示/值班自检** `tools/agent-pairing/demo_status.ps1`：检查 watchdog/frpc 心跳、DSH 桥 11435 `/health`、隧道 `/health`、F300 主界面/Kiosk LOCKED/电量/boot，并把 F300 保存的 session id 与 DSH 工作区最近写入的会话文件对比；不启动/停止/安装、不打印 token。13:07:34 实测退出 0、`DEMO READY: all checks passed.`：watchdog 26540/frpc 13556、桥 200、隧道 200、F300 MainActivity/boot 226/100%/LOCKED、活跃会话 `session-c97d40ae…`（13:07:32 更新）与 F300 存储 session 一致。
- **会话列表 UX 坑（待修产品问题）**：活跃会话 `session-c97d40ae…` 在 F300 列表显示旧标题「项目生产就绪度深度分析」与陈旧日期 `12-21 15:03`（第二张卡）；第一张「生产就绪度分析继续开发」是旧会话 `ff41bd68…`，仅因 F300 本地先前选择被标「当前会话」。演示已通过预载入正确会话规避；修复（以 DSH 活跃会话/最近写入时间为准的排序与「当前会话」标记）列入待办。因桥接 `index.js` 被运行中的 DSH profile 以 junction 直接引用，演示期间未改桥/应用代码。
- 无产品/APK 改动：官方基线仍 R140 kiosk `d6a1656e…`，设备状态未动；R140 干净克隆 PASS（`faab551`）继续适用于未变产品源码；本轮 docs/tools-only 无需新干净克隆。

## 4.21 R142：内置 WiFi 连接页 + 统一简单气泡/Markdown/A2UI 徽标 + 用时（2026-12-25）

**A. 内置 WiFi 连接页（解决「进系统 WiFi 设置后回不到声谈」）**
- 现场复现：`com.android.settings/.Settings$WifiSettingsActivity` 在独立 Settings 任务、Kiosk LOCKED；该 ROM 的 WLAN 页在 uiautomator 中只有 `WLAN` 与 `更多选项`，**无可见返回控件**；adb BACK 可退但普通用户被卡。先前系统页 45 s 自动返回方案已回退，改为声谈自己的页面。
- 新增 `TeWifiActivity`：当前连接状态、扫描附近 WiFi、已保存网络列表、点按已保存直接连接、点按加密新网络弹密码框、手动 SSID+密码、返回声谈；`WifiManager` scan/add/update/enableNetwork；WPA/WPA2-PSK 与开放网络；WPA3 专用（SAE 无 PSK）/EAP 明确提示不支持；密码不入日志/prefs；Device Owner 自动授予 FINE/COARSE 定位用于扫描。Manifest 增 `CHANGE_WIFI_STATE`、`ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION` 与非导出 `TeWifiActivity`；`TeSettingsActivity.openWifiSettings` 改启动 `TeWifiActivity`。
- 真机（R142 kiosk `0217cd98…`）：`配置 WiFi` → `TeWifiActivity`、Kiosk LOCKED；显示 `当前已连接：OnePlus Open`（用户手机热点；真实换热点期间隧道保持 200）与 A40、DIRECT-94-HP M405dw LJ、F300-LAB、padnet 等已保存网络；点扫描：权限 `granted=true flags=[POLICY_FIXED]`、logcat `WifiStateMachine startScanNative`、列出 midea_ca_0083/9B/SMO-ClinPlus4/E111R4728786 等（信号+加密）；点 midea_ca_0083 弹出「输入 WiFi 密码/连接「midea_ca_0083」」；取消后 BACK 回设置、再 BACK 回主界面，全程 Kiosk LOCKED。**未做**：实际连上一个新热点（当前唯一热点已连接，需现场用手机热点试连）；忘记网络 UI；WPA3 专用/企业认证不支持。

**B. 统一简单消息气泡 + Markdown + A2UI 可见性 + 用时**
- 气泡统一：`VoiceReply` 不再使用旧花哨麦克风/波形卡，与普通回复共用 `assistantBubble`（简单卡片、Markdown 正文、底部重播/用时/时间）。非 VoiceReply 的 A2UI 交互组件（DraftProposal/ChoicePicker/Button/Row/Column/List）仍原生渲染。
- Markdown：`MarkdownFormatter` 纯 Kotlin 解析 + Android Span；支持标题、粗/斜、行内代码、``` 代码块、删除线、链接样式、无序/有序列表、引用、分隔线；`plainText` 用于重播与无障碍；`MarkdownFormatterTest` 5 项；JVM 61 suites/307 tests、bridge 22/22、gate 43/43。真机历史助手气泡 contentDescription 已核对：标题/粗体标记剥离、无序 `•`、有序 `1.`（修复了首个构建中 `• 1.` 双标记）。
- A2UI 可见性：实时 DSH 回复为 a2ui/1 VoiceReply → 气泡顶部显示 `A2UI · VoiceReply · DSH · provider/model` 徽标 + 点按重播；历史 20 条来自 DSH transcript 是纯文本，故历史气泡只有 Markdown、无 A2UI 徽标；当 Agent 发 DraftProposal/ChoicePicker/Button 等时仍以原生交互组件呈现。
- 用时/等待：`ChatMessage.meta` 持久化 `durationMs/a2ui`；最终助手气泡底部 `用时 X 秒`；等待气泡标题+详情，`sendTicker` 每秒 `updatePendingProgress(seconds)` 显示 `已等待 N 秒 · 可按 B 或点「取消发送」`；`updatePendingProgress(seconds, steps)` 已预留活动行。
- **未完成（重要）**：**思考、工具调用/命令、工具返回过程尚不可见**。桥接 `/v1/chat/completions` 目前只返回最终回复；新增 `/shengtan/progress` 需修改 `tools/dsh-a2ui-bridge/index.js`，而该文件被运行中 DSH profile 以 junction 直接引用，生效需重载/重启 DSH 插件，会打断当前会话与演示，本轮未重启。演示后下一步：桥接轮询 `agent.session.readEvents()`（turn/start、assistant 的 reasoning/tool-call 块、tool/call、tool/result、turn/end），经进度端点供 App 的 `updatePendingProgress` 显示并在最终气泡保留过程摘要。另：实时 VoiceReply 新气泡/A2UI 徽标/用时/等待气泡未在真机经真实 PTT 发送观察（无法可靠合成麦克风输入），需现场一次语音确认；历史气泡/Markdown 已真机核对。

## 4.22 R143：实时进度（思考/工具步骤/用时）与进度轮询器崩溃修复（2026-12-25）

**背景**：R142 只做了「用时/等待秒数」；用户要求思考、执行命令、工具返回过程也能看到。R143 增加桥接进度端点 + App 轮询/步骤/过程摘要。

**桥接**：`GET /shengtan/progress?turnId=…`（Bearer）；仅当聊天请求带 `X-F300-Turn-Id`（8–80 字符）时启动 350 ms 轮询器：读取 `agent.session.readEvents()` 按基线切片，`progressFromEvents` 折叠 `turn/start`、`step/start`、`job/registered`（toolCall 参数/命令摘要）、`tool/call`、`tool/result`、`assistant/message|attempt` 的 reasoning/tool-call 块、`turn/end`；返回 `{status,phase,thinking,toolCalls,steps[],startedAt,finishedAt,elapsedMs}`；完成/取消/错误后保留 5 分钟、最多 32 条。无 `X-F300-Turn-Id` 的旧调用零影响。

**App**：`OpenAiClient` 发送 `X-F300-Turn-Id` 并 `fetchProgress`（旧桥 404 → null）；`TurnProgress` 纯解析/展示；`MainActivity` `progressExecutor` + `progressTicker`（500 ms 非重叠）更新等待气泡 `updatePendingProgress(秒, steps)`；完成时取最终进度，把最多 12 行摘要 + `durationMs` 存入 `ChatMessage.meta`；`assistantBubble` 在正文下方渲染 `过程` 小字块，历史可还原。JVM **62 suites / 310 tests**（新增 `TurnProgressTest` 3 项）、bridge-unit **23/23**（新增进度测试）、gate 43/43。

**崩溃与恢复（重要）**：
- 14:26:13 DSH host 崩溃根因是**本功能的轮询器 bug**：模块级 `startProgressPoller` 引用 `apply()` 闭包里的 `closing` → `ReferenceError: closing is not defined`（timer 回调未捕获）→ host fatal exit。修复：传入 `() => closing`，轮询回调与 `finish()` 全 try/catch/finally；`bridge-unit` 新增回合在途 520 ms 的测试确保 350 ms tick 真正执行（之前瞬间完成的 mock 没跑到 tick，故未发现）。
- 14:23:28 崩溃为无关的 `ds-harness-remote` relay/heartbeat 失败；14:40:41 日志是重启脚本强制停 host（exit 4294967295），非新 bug。
- 重启后桥未监听：DSH 崩溃恢复把 profile `package.json` 的 `dsh.profile.bundles` 重置为仅核心三项，第三方插件（桥/sidebar/remote/design-master）全停用；已恢复 bundles（备份 `r143-package.before-bundles-restore.json`），DSH 热重载后桥 14:54:52 恢复、progress 200、隧道 `/health` 200；预定的 30 s 重启在触发前已取消，DSH pid 23292/host 356 稳定。
- **修复后真实回合实测**（本地桥、新会话、短请求「只回复 OK」、带 `X-F300-Turn-Id`）：运行中 t≈0.7 s 已有 `status 开始处理`、`thinking 思考中…`；t≈1.5 s `status=done, phase=done, elapsedMs=1378, toolCalls=0`；HTTP 200、session `session-c6ff6638…`、最终 a2ui `speak=OK`；4 次快照；DSH 未崩溃、无新 crash 日志。

**边界**：F300 桥默认 `allowHostTools=false`（语音安全，Agent 在 F300 回合不执行 host shell 命令）；`tool_call/tool_result` 提取由 mock 事件覆盖，启用 host tools 或出现工具事件时才显示，本轮未改该安全策略。该快速真实回合未输出 reasoning 文本，故仅显示 `思考中…` 占位（reasoning 摘录提取已实现、mock 覆盖）。F300 真机真实 PTT 的等待步骤/过程摘要未直接观察（无法合成麦克风），以 `TurnProgressTest`、桥真实回合、接线为证。若 DSH 再崩溃且选择停用插件，bundles 可能需再次恢复。R143 干净克隆见后续记录。

## 5. 下一次发布（0.4.1 / 38）建议门槛

1. 版本号与 release notes/manifest 示例/文档一致；构建 + clean clone PASS；设备 37→38 真实 OTA（静默安装、自动重启、会话/草稿/审计/配置保留）。
2. 生产 HTTPS 更新源（Android 7 信任 CA 链）就绪；签名密钥轮换演练；至少一个失败/PENDING/回滚场景真机记录。
3. frp 证书校验落地并真机连通；审计链头外部锚定方案落地。
4. 真人语音 WER/延迟 + Piper/Matcha 听感/OOV 验收；TalkBack/大字体 PIN 验收；soak/热测报告。
5. 发布门禁：gate 43/43、bridge 22/22、JVM 全量、六项 SHA-256 归档；已知问题清单签字。

## 6. 本轮（Round 74/84）动作

- Round 140（R143）：实时进度（桥 `/shengtan/progress` + App 轮询/等待步骤/过程摘要/用时）；桥 `closing` 未定义致 14:26 DSH 崩溃已修复（传回调+try/catch+520 ms 在途测试）；恢复被崩溃恢复重置的 profile bundles；真实短回合实测 running 步骤与 done elapsedMs=1378、无崩溃；kiosk `07a6be33…`；F300 默认 allowHostTools=false（tool 步骤 mock 覆盖）；F300 真机 PTT 步骤 UI 未观察；R143 干净克隆待跑。
- Round 139（R142）：内置 WiFi 连接页 `TeWifiActivity`（替代系统 WiFi 设置；扫描/已保存/密码框/手动连接/返回声谈；真机验证扫描与密码框，未实测连新热点）；统一简单助手气泡 + `MarkdownFormatter`（5 项测试；JVM 61/307）+ 实时 A2UI VoiceReply 徽标 + 用时/等待秒数；`ChatMessage.meta`；新 kiosk `0217cd98…`；思考/工具调用过程待桥接进度端点（需 DSH 重载，演示后做）；R142 干净克隆待跑。
- Round 138（R141）：OTA 回滚/恢复 Runbook（roll-forward 为生产唯一恢复路径；Android 7 降级保护；台架 debuggable bridge 仅实验室）+ 只读自检 `demo_status.ps1`（13:07:34 实测 `DEMO READY: all checks passed.`，F300 已载入的 session c97d40ae 与活跃 DSH 会话一致）；记录会话列表「当前会话」/陈旧元数据 UX 待修问题；无产品/APK 改动，R140 基线 `d6a1656e…` 与干净克隆 PASS `faab551` 不变。
- Round 136（R140）：修复成功升级后残留 in-flight 标记误报（`isAlreadyInstalled`；R140 kiosk `d6a1656e…`；`UpdateInstallInFlightTest` 7 项、JVM 60/302；故障注入 stale 38 静默清、future 39 超时保留）；一次性 lab `release-2027-lab` 密钥轮换演练（新钥接受、交叉错配拒绝、旧钥 v1 兼容；lab 私钥已删；官方仍只 release-2026）；示例清单 canonical `40c62356…62a5d3`；演示就绪核对（桥/隧道/工作区当前会话）；R140 干净克隆待跑。
- Round 135（R139）：真实 OTA 升级演练（纯验证；临时 release 签名 0.4.2/39 测试包 + keyId v2 清单 + 本机 HTTP → 38→39 真实 DO 静默安装成功约 79 s、应用重启、boot 226 不变、DO/Kiosk/审计/锚点保留；恢复时 Android 7 拒绝直接降级，经实验室 debuggable v39/v38 bridge 后等版本装回官方 38 `0488ce34…`；dist/清单未变，临时包已删；生产回滚仍开放）。
- Round 134（R138）：设置页审计上报行停留页面实时刷新（产品打磨；`TeSettingsActivity.reportStatusRefresh` 1 s 仅读状态文件更新上报行；JVM 60/300 不变；真机 R138 kiosk `0488ce34…`：同屏从 `失败 · ConnectException… · 待补发 · 后台重试 #2` 变为 `成功 · HTTP 200 · 固定 CA · 后台重试 #3`，Job 第 3 次重试 400 B 送达；示例清单 canonical `7ecd334e…2e7b9f`；旧 `a3c186cb…` 被取代；R138 干净克隆待跑）。
- Round 133（R137）：设置页审计行显示最近一次审计上报（产品改动；`describe`+`store.read`+`renderAuditIntegrity`；`AuditAnchorReportStatusTest` 9 项、JVM 60/300；真机 R137 kiosk `a3c186cb…`：固定 CA 成功行、去 CA 失败+待补发+后台重试 #1、恢复后无上报行；示例清单 canonical `d73027e1…45d575f`；旧 `638e2e5a…` 被取代；R137 干净克隆待跑）。
- Round 132（R136）：Agent 侧 frpc 守护 `-Action Watch/Unwatch` + `agent_frpc_watchdog.ps1`（主机工具；强杀受管 frpc 后 ~5 s 自动拉起、restarts=1、隧道 `/health` 恢复 200；`Unwatch` 只停 watchdog、`Stop` 在有 watchdog 时 `watchdogStopped=1` 同时停且无重新拉起；但 11:01 复核发现 watchdog 心跳停在 10:56:14Z、frpc 与其同时消失（err 日志 10:56:17 `^C`）、`/health` 失败 → 仅部分有效（强杀自愈），长期保活未解决；11:02:24 再次 Watch（26540/13556）`/health` 200，长期存活待观察；未注册自启；根因未定位；无产品/APK 改动，kiosk `638e2e5a…` 未变）。
- Round 131（R135）：签名工具/已提交清单托管回归（`tools/release/test_sign_update_manifest.py` 4 项；host-ci 新步骤；本地 4 OK；run 51711687638 completed/success；无产品/APK 改动，kiosk `638e2e5a…` 未变）。
- Round 130（R134）：更新清单 keyId 绑定 v2 签名 + 密钥轮换 Runbook（产品/发布安全改动；`UpdateSigning` keyring/`canonicalPayloadV2`/`verifyWithKeyId`，`AppUpdater` keyId 选择/拒绝/无降级，`sign_update_manifest.py --key-id`；StatusAndUpdateTest 10 项、JVM 60/297；真机 R134 kiosk `638e2e5a…`：`0.4.2-https-keyid` → 发现新版本、`release-2099` → 提示升级拒绝、旧 v1 仍接受；示例清单 canonical `8154e516…eb512e86e4`；旧 `36456f05…` 被取代；未来私钥未生成/轮换未执行；R134 干净克隆待跑）。
- Round 129（R133）：审计上报状态文件 `audit-anchor-report-status.json` + `postDetailed`（产品改动；新 `AuditAnchorReportStatus`/`AuditAnchorReportStatusStore`；JVM 60/295；真机 R133 kiosk `36456f05…`：固定 CA 成功状态 `ok=true,httpCode=200,attempts=1,pinnedCa=true`；去 CA 失败状态 `ok=false,SSLHandshakeException,attempts=2,pendingRetained=true`，后台重试后同文件 `retryAttempt=1`、POST 数仍 2；恢复原配置后状态文件清除；示例清单 canonical `d9e81db6…ee867762`；旧 `d663d050…` 被取代；R133 干净克隆待跑）。
- Round 128（R132）：修复 verify_clean_clone 包装器停摆（`84c7e00`；Start-Process 文件重定向+轮询+Handle 缓存+仅停克隆 JVM）；HEAD `84c7e00` 干净克隆 **CLEAN-CLONE PASS 6/6，compared=6 mismatches=0，elapsed 548.9s（构建 8m36s）**，无人工干预；产物/清单不变（kiosk `d663d050…`）；托管 CI run 51704210901 success；无产品/APK 改动）。
- Round 126（R131）：静默安装进行中状态持久化与跨 Settings 重建/进程重启的 90 秒超时恢复（产品改动；`UpdateInstallInFlight`+`UpdateInstallInFlightStore`；`UpdateInstallInFlightTest` 5 项；JVM 59/288；真机故障注入：新 marker 恢复 `正在后台安装更新…`+disabled、同会话跨 90 s → `后台安装等待超时（90 秒）…`+`再次尝试` 且 marker 清空、过期 marker 立即超时、PENDING 结果 → `需要确认安装`+重查引导并清空、SUCCESS 结果 → 正常更新区并清空；新 kiosk `d663d050…` 297,284,675 B 已安装；示例清单重签 canonical `4a88d7b9…1a135321`；旧 `1ec61b2f…` 被取代；真实安装会话仍未触发）。
- Round 125（R130）：host-ci 供应链加固（Actions 锁定 commit SHA、persist-credentials:false、Python compileall + Node --check 步骤、Dependabot 仅非主更新；commit c6df410/eb273e3；run 51569537501/51570543841 completed/success，badge passing；Dependabot 3 个主版本 PR 未合并；无产品/APK 改动）。
- Round 124（R129）：公网 HTTPS 更新运输端到端自检（纯验证；发布密钥签名的非生产自检清单 `f196d95` 经 jsDelivr 公网 HTTPS 提供：直连 → `发现 v0.4.2-https-public` → `更新包不是声谈安装包`；镜像回退 → `发现 v0.4.2-https-mirror` → `更新包不是声谈安装包（已尝试 2 个更新源）`；两次 updates 空、版本 38/base SHA 不变；清理后 boot 226、kiosk 未变、LOCKED、无新崩溃；无产品/APK 改动）。
- Round 123（R128）：托管 CI GitHub Actions `host-ci.yml` 上线并验证首次运行成功（commit `3ed90e4`，run 51564912233，completed/success，约 24s；Python invite 4 项 + scorer 6 项 + bridge 22/22）；无产品/APK 改动，kiosk `1ec61b2f…` 未变）。
- Round 122（R127）：审计锚点待发队列跨真实重启自动补发演练（纯验证；`adb reboot` 225→226；重启后端点不可达时新锚点 exportedAt 1798106888357 覆盖待发、JobScheduler 自动重试；服务器+reverse 就绪后 18:08:49 收到 400 B 同 exportedAt 锚点并清空待发/任务；清理后 boot 226、kiosk `1ec61b2f…` 未变、审计/config 未动）。
- Round 121（R126）：审计锚点上报可选 CA 固定（`auditAnchorCaPem`）+ 失败诊断日志（产品改动；`AuditAnchorTlsPinnedTest` 5 项真实 TLS 单测；JVM 58/283；真机 kiosk `1ec61b2f…` 本机 TLS 服务下两次 POST 400 B 送达、Bearer/头/正文/exportedAt 核对、无待发；去 CA 后 TLS 失败 `Trust anchor…` 且待发+重试保留；新最终 kiosk `1ec61b2f…` 297,284,675 B 已安装；示例清单重签 canonical `3454bcdb…f9672059`；旧 `bccfd8ce…` 被取代）。
- Round 120（R125）：审计锚点真实公网 HTTPS 上报验证（纯验证；`echo.zuplo.io/post` 经 GTS R4→GlobalSign Root CA 两次成功清空 outbox/取消任务；`ntfy.sh`、`httpbin.org/post` 为 LE 新链→Root YE→ISRG X2，设备 148 根无 ISRG/GTS 而 TLS 失败，待发 400 B + 重试任务保留；结论：生产管理端须用 Android 7.1 兼容链或应用 CA 固定；无 APK 改动，kiosk `bccfd8ce…` 未变）。
- Round 118–119（R124）：长语音有界预览分段（`StreamingSegmentPolicy`：预览 >4.5 s 在真实停顿提交 ≤3.5 s 段，final 保持 10 s 规则；真机同音频配对 A/B：预览 decode 最高 8414/3888 ms → 1742/1959 ms、最大间隔 8430/3923 → 1767/1991 ms、均值约 1.0 s；最终判分 连读 27 vs 28（弱 TTS「七」clip）、暂停 26 vs 26、oneShot 均 28/30；提交边界全落静音窗；JVM 57/278；`tools/eval/score_counting_asr.py` DP 评分器 + 6 项测试；新最终 kiosk `bccfd8ce…` 297,284,675 B 已安装并核对 SHA；恢复脚本卸测试包清 benchmark；示例清单重签 canonical `c995e3e9…d677dae`）。
- Round 112–113（R122）：Agent 侧 frpc 管理器 + 产品化缺口评估（误删主机 frpc 后从回收站恢复并重启代理；新增 `agent_frpc_manager.ps1`：固定哈希安装/分离启动/Stop/Restart/Status/可选自启 .cmd；篡改/假二进制拒绝、沙箱与生产实例验证、隧道 200/UI 在线；**Defender 将官方 frp 0.72.1 Windows zip 判为威胁**；production-readiness 新增 §4.1 产品化缺口，R100 行更新为 R105 已关闭）；纯主机工具/文档，无 APK 改动；最终构建仍 `b3972946…`、R121 干净克隆 PASS（`2ccc6d4`）适用。
- Round 110–111（R121）：FRP 隧道可选 TLS 证书固定（`frpTlsCa`/`frpTlsServerName` 配对 URI + Agent 侧 frpc 配置；F300 校验/持久化/`trustedCaFile`+`serverName`/私有 CA 文件；旧配对不变；JVM 55/260、Python 4 项；真机 frpc 0.72.1 `verify` 接受 pinned 配置、假 TLS frps 矩阵：pinned-ok 握手成功+登录前导、badca/badname 被 x509 拒绝、legacy 仍握手（风险证实）；新最终 kiosk `b3972946…` 297,268,291 B 已装设备；示例清单重签 canonical `eaba72b2…867195`；旧 `bb1d6c23…` 被取代；新构建干净克隆待跑）。
- Round 109（R120）：审计锚点定时巡检/告警脚本（`audit_anchor_watch.ps1`；真机 3 周期 FIRST_SEEN→UNCHANGED_OK×2 无告警 exit 0；合成 fork/rollback/ok=false exit 3 各 1 条告警、fork 后健康仍 exit 3、不可用 2 周期 exit 2 无告警；未注册计划任务；纯工具无产品改动；干净克隆沿用 R119 `1ea465b0` PASS）。
- Round 108（R119）：审计锚点持久待发 + JobScheduler 指数退避补发（`AuditAnchorOutbox` + `AuditAnchorRetryJobService`；真机待发 400 B + PERSISTED 任务，启动服务器后 10.4s/20.5s/40.4s 三次退避、第 4 次成功送达同一 exportedAt 锚点并清空待发；JVM 55/255；gate 43/43；新最终 kiosk `bb1d6c23…` 297,268,291 B 已装设备；示例清单重签 canonical `2b6c95bb…3da83da`；旧 `db2c592b…` 被取代；新构建干净克隆待跑）。
- Round 107（R118）：审计锚点上报单次瞬时失败重试（5xx/408/429/I/O 300ms 后重试一次，其他 4xx 不重试；真机回环首次 500→同 exportedAt 200 重试成功→新 exportedAt 200；JVM 54/252；gate 43/43；新最终 kiosk `db2c592b…` 已装设备；示例清单重签 canonical `49a0ba7e…938b2af8`；旧 `10a81cc6…` 被取代；新构建干净克隆待跑）。
- Round 106（R117）：审计锚点远程上报支持 Bearer 令牌（`auditAnchorToken`；真机回环要求令牌服务器 2 次 POST accepted、正文不含令牌；JVM 54/250；gate 43/43；新最终 kiosk `10a81cc6…` 已装设备；示例清单重签 canonical `4f9a1a4c…a5f7d0`；旧 `d191bdbc…` 被取代；新构建干净克隆待跑）。
- Round 105（R116）：审计链篡改异常路径真机演练（仅改链头 → 锚点 ok=false/head=null + 收集器 VERIFICATION_FAILED exit3；备份字节恢复 → ok=true/UNCHANGED_OK；log/chain SHA 与备份一致、mtime 13:36；设备 final main 9582/asr 9600/tts 9611/frpc 9634、t72、LOCKED、health ok、LED 绿色、空草稿、boot 225）；无产品改动；干净克隆沿用 R114 `b86732d` PASS。
- Round 104（R115）：真实公网 HTTPS + 预置分片续传演练（`mirrors.aliyun.com` 公开 254,968 B 文本；预置 65,536 B `.part`+meta；设备约 4.6s 后归档校验拒绝「更新包不是声谈安装包」；updates 清空、包保持 38/0.4.1、boot 225、无新崩溃；HTTPS 阳性，Range 设备头为推断；清理后 main 9208/asr 9226/tts 9235/frpc 9260、t70、LOCKED、审计/config/health/LED 正常）；无产品改动；干净克隆沿用 R114 `b86732d` PASS。
- Round 103（R114）：带分隔符号码整号识别（`matchFormattedPhone` 7–12 位组形白名单；dash `138-0013-8000`/400-830-9418 真机 small.en 完整识别；space/landline 正常；日期/尾段 ASR 仍不稳但展开未改；JVM 54/250；gate 43/43；新最终 kiosk `d191bdbc…` 已装设备；示例清单重签 canonical `90f33134…87ab920`；旧 `a0f97358…` 被取代；新构建干净克隆待跑）。
- Round 102（R113）：审计锚点可选 HTTPS 远程上报（`auditAnchorUrl` + `AuditAnchorReporter`；真机回环实测 2 次 POST 各 400 B，正文与锚点一致；JVM 54/248；gate 43/43；新最终 kiosk `a0f97358…` 已装设备；示例清单重签 canonical `4c914315…92ab03`；旧 `8085c566…` 被取代；新构建干净克隆待跑）。
- Round 101（R112）：审计锚点在应用启动/恢复时自动刷新（`MainActivity.onResume` 校验后写 `audit-anchor.json`；真机安装后未开设置页 exportedAt 自动更新 1797999355196→1798000483587，seq/head 不变、审计链/config 未动、收集器 `UNCHANGED_OK`；JVM 53/245；gate 43/43；新最终 kiosk `8085c566…` 已装设备；示例清单重签 canonical `0b5f773a…c919a9d`；旧 `52d6cc35…` 被取代；新构建干净克隆待跑）。
- Round 100（R111）：审计锚点外部保管/对账工具（`collect_audit_anchor.ps1`：拉取→校验→离机台账→回滚/分叉/异常检测；真机 FIRST_SEEN→UNCHANGED_OK；合成回滚/分叉/异常/无效 exit 3/3/3/4）；纯工具、无产品改动；kiosk `52d6cc35…` 未变、R110 干净克隆 PASS（`d5d9e04`）仍适用。
- Round 99（R110）：审计锚点 JSON 导出（`KioskAuditAnchor.exportJson/writeExport`；设置页校验后写 `audit-anchor.json`；真机 400 B 内容与 head `f28c1d7d…3b35ba` 核对通过、审计链/config 未动；JVM 53/245；gate 43/43；新最终 kiosk `52d6cc35…` 已装设备验证；示例清单重签 canonical `3aa9a539…a6b733`；旧 `6afe8ad0…` 被取代；新构建干净克隆待跑）。
- Round 98（R109）：真实设备重启中断后续传演练（限速下载 29,163,520 B → `adb reboot` boot_count 224→225 → `.part` 持久化 56,754,176 B + meta → Range 206 续传 243,348,475 B → 通过大小/SHA-256 后被安装前校验拒绝；updates 清空、包保持 38/0.4.1；无新增崩溃；清理后 boot_count 225、单实例 main 3432/asr 3450/tts 3462/frpc 3486、LOCKED、审计/config/health/LED 正常）；无产品改动；干净克隆沿用 R108 `60b59af` PASS。
- Round 97（R108）：长号码播报三次修复——号码前引导停顿（`expandPhoneNumbers` 对 ASCII 字母/数字后补 `. `）；原始句 small.en「…call 138-001-38000.」（首组 138 正确、第二组漏一个 3；R107 为 13-00-13-8000）；JVM 53/243；gate 43/43；新最终 kiosk `6afe8ad0…` 已装设备并复测；测试后清理；示例清单重签 canonical `a7445e5f…c1cc2`；旧 `58cb11c8…` 被取代；新构建干净克隆待跑。
- Round 96（R107）：长号码播报二次修复（`expandPhoneNumbers` 逐位+句号分组；纯号码 Whisper small.en 完整 11 位；整句仅首组漏 1 个 8；JVM 53/242；gate 43/43；新最终 kiosk `58cb11c8…` 已装设备并复测；测试后清理；示例清单重签 canonical `972b5c74…edf506`；旧 `4173df21…` 被取代；新构建干净克隆待跑）。
- Round 95（R106）：生产英文 OOV 实测 + 长号码播报修复（`PiperEnglishTokenizer` 长数字逐位+逗号分组；JVM 53/238；gate 43/43；新最终 kiosk `4173df21…` 已装设备并复测；`13800138000` 由基数乱读变为 small.en「…call 138.」/ base.en「…1-3-8.」，后组仍待人工/大模型确认）；测试后清理；示例清单重签 canonical `96bbb069…24bfdf`；旧 `2fae64a5…` 被取代；新构建干净克隆待跑。
- Round 94（R105）：F300 物理重启恢复；清理测试残留；方案 C ROM 修复部署并真机验证通过（`TtsQualityInstrumentedTest` OK 57.774s、无新增 system_server_crash、boot_count 224 未变；模块保留）。
- Round 92：TTS 英文听感更大模型复核（small.en；生产英文 offline 仍被听成 flying，base/tiny/small 三模型一致；Matcha 探针仍差）；静态确认 Piper 前端 offline/ai/agent/wifi 词典与 tokenizer 正常，非缺词 bug；新增可复现脚本 `tools/release/whisper_tts_screen.py`；设备仍 ADB/USB 不可达（连续第 2 轮，最终状态未核验）；无产品改动；干净克隆沿用 R91 `542b1f1` PASS。
- Round 91：设备 instrumentation 事故响应（事件记录 + `recover_after_instrumentation.ps1` 恢复/清理脚本 + README/tools 警告）；设备仍 ADB/USB 不可达（04:36:27 起），最终状态未核验，待物理恢复；无产品改动；干净克隆沿用 R91 `542b1f1` PASS。
- Round 90：TTS 客观听感/OOV 初测（生产路由中文 TTS→ASR 3/3 准确；生产英文句 offline 被 Whisper 误听为 Flying/AirFline；原始 Matcha 英文短词探针差）；**第二次 instrumentation 触发 DOSMONO InstrumentationWatcher/system_server 崩溃，设备 04:36:27 后 ADB/USB 失联且 >10 分钟未恢复，当前设备不可达、最终状态未核验，需物理断电/重新插拔；测试包 com.f300.aiptt.test 与 WAV 待恢复后清理**；无产品代码改动；干净克隆沿用 R91 `542b1f1` PASS（设备恢复前无法做真机复验）。
- Round 89：单次连续 75 轮声学长稳（03:56:44→04:25:23，28 分 39 秒；PSS 44.4–52.6 MB 锯齿无上升趋势；温度 zone0 +7.85°C、zone1 +8.04°C；电池 100%/20.0°C；PID 稳定；`F300AsrPerf` 179 行 final=true 5，0 FATAL/0 ANR；草稿累积 186 字后 63 次撤销清空；审计/配置/健康未变）；无产品代码/APK 改动；干净克隆沿用 R91 `542b1f1` PASS。
- Round 88：模型/数据集许可复核（新增 `docs/model-license-review-0.4.1.md`；Piper lessac MODEL_CARD 指向 Blizzard 2013 许可、未复核，潜在商业 blocker；ASR/标点/Matcha/Vocos 无随包许可文本；`THIRD_PARTY_NOTICES.txt` 记录）；尝试用 app_process AudioRecord 采集 TTS 外放做 Whisper 听感评估，root/uid10092 均 segfault 未成功，助手与临时文件已删，未形成听感结论；无产品代码/APK 改动；干净克隆沿用 R91 `542b1f1` PASS。
- Round 87：第三轮声学压力采样（30 轮约 11.5 分钟，累计 60 轮约 26.5 分钟；PSS 45,700→峰值 52,357→末次 49,911 KB，平台期后回落；温度 zone0 +5.50°C、zone1 +5.63°C；PID 稳定、0 FATAL/0 ANR；`F300AsrPerf` 169 行；草稿累积 85 字后 27 次撤销清空；审计/配置/健康未变）+ 许可清单更新（THIRD_PARTY_NOTICES 实际 INT8 资产/哈希/本地 ORT+kaldi 修改；新增 ORT MIT 与 kaldi-native-fbank Apache-2.0 许可证文本）；无产品代码/APK 改动；干净克隆沿用 R91 `542b1f1` PASS。
- Round 86：扩展声学压力采样（20 轮约 9.5 分钟，累计 30 轮约 15 分钟；PSS 40,493→峰值 50,104→回落 44,508→末次 47,593 KB；温度 zone0 +4.71°C、zone1 +4.82°C；PID 稳定、0 FATAL/0 ANR；`F300AsrPerf` 155 行；草稿累积后手动 6 次撤销清空；审计/配置/健康未变）；无产品改动；干净克隆沿用 R91 `542b1f1` PASS。
- Round 85：短时声学压力/稳定性演练（10 轮 TTS 试听→真实 F9 5s→离线 ASR→撤销，约 5 分钟；187 行 F300AsrPerf，0 FATAL/0 ANR/0 崩溃，PID 稳定；温度 zone0 30.76→33.12°C、zone1 32.56→33.37°C；Native/Dalvik/Java heap 增长，末次 PSS 40,537 KB，未采基线总 PSS；审计/配置/主界面正常）；清理 helper；无产品改动；干净克隆沿用 R91 `542b1f1` PASS。
- Round 84：GitHub Release 直连真机尝试（阴性：1856 B 公共资产两次约 30s/23s 网络超时，设备保持 38/0.4.1；未进入 SHA/归档校验）；清理并恢复最终态；无产品改动；干净克隆沿用 R91 `542b1f1` PASS。
- Round 83：取消+强停+重启后 Range 续传演练通过（`.part/.meta` 持久化，104,988,672 B→195,113,979 B 206 续传）。
- Round 82：大字体（应用 FontScale `xlarge`）退出 Kiosk PIN 弹窗实拍/布局验证（标题/说明/输入框/取消/确认退出均在 480×800 屏内无截断；Back 取消不改审计与 guard；临时 PBKDF2 PIN 哈希配置不产生 pin_migrated 事件；恢复原 config 后审计 3056B+189B 链、guard 65B 未动）；无产品改动；干净克隆沿用 R91 `542b1f1` PASS。
- Round 81：真实 PackageInstaller 失败演练（临时缺失 uses-library v39 → status 7 INSTALL_FAILED_MISSING_SHARED_LIBRARY；系统重启 HOME）+ 修复重开设置页不显示持久失败结果（`UpdateInstallNotice`，JVM 52/233、gate 43/43、重建 `2fae64a5…`、真机遗留 status=7 记录显示成功并清空 prefs）；清理并恢复最终态；**干净克隆 HEAD `542b1f1` 首次 PASS 6/6（4m43s、elapsed 312.9s、exit 0）**；推送待恢复。（临时缺失 uses-library v39 → status 7 INSTALL_FAILED_MISSING_SHARED_LIBRARY；系统重启 HOME）+ 修复重开设置页不显示持久失败结果（`UpdateInstallNotice`，JVM 52/233、gate 43/43、重建 `2fae64a5…`、真机遗留 status=7 记录显示成功并清空 prefs）；清理并恢复最终态；推送/干净克隆见提交后补记。
- Round 80：弱网组合演练（主源断连→同源 Range 503→备用源 Range 206 续传成功；临时目标随后被安装前校验拒绝，设备保持 38/0.4.1）；无产品改动；清理并恢复最终态；干净克隆沿用 R89 `297fcf3` PASS。
- Round 79：审计链头外部锚定显示（`KioskAuditAnchor` + 设置页，JVM 52/233、gate 43/43、重建 `2fae64a5…`、真机显示 `链头 f28c1d7d…3b35ba` + contentDescription 完整链头/MAC 起始序号，审计文件未动）；清理并恢复最终态；**干净克隆 HEAD `297fcf3` 首次 PASS 6/6（4m38s、elapsed 307.8s、exit 0）**；GitHub 推送仍待恢复。
- Round 78：实现 Range 断点续传 + 磁盘空间预检（`UpdateDownloadPlan` + `AppUpdater`，JVM 50/226、gate 43/43、重建 `ad1fdf1d…`、`adb install -r` 后自定义服务器断连→Range 206 续传演练成功）；干净克隆 HEAD `e809a1f` 首次 PASS 6/6（4m41s、elapsed 310.5s、exit 0）。
- Round 77：实现签名备用更新源 `mirrors` + `AppUpdater` 回退（JVM 52/233、gate 43/43、重建 `2fae64a5…`、`adb install -r` 后回环演练主源关闭→备用源下载成功）；清理并恢复最终态；GitHub 推送仍因 SSL 不可达待补。
- Round 76：OTA 失败分支真机演练（minSdk 不兼容包被安装前校验拒绝；debug 签名包触发 DO 拒绝）→ 修复签名拒绝时的误导性回退 UI；重建 0.4.1/38 最终构建（kiosk `2fae64a5…`）并 `adb install -r` 安装；52 suites/233 tests；gate 43/43；`adb install -r` 覆盖旧 38 后数据/审计/Keystore 保留；清理并恢复最终态。
- Round 75：版本升级 **0.4.1 / BUILD 38**（release notes、脚本/gate/clean-clone 期望、示例清单更新）；全量构建 + gate 43/43 + debug 归一；**真实 37→38 OTA 成功**（证据 `round85-*`）；设备最终 `0.4.1/38`，配置还原、Kiosk LOCKED、DO 保留、审计绿色、`/health` ok/v1.2.0、LED 绿色待机。
- 更新后的未关闭项见 §4；下一次发布 0.4.2/39 门槛见 §5（其中 1 已部分完成）。

## 设备阻塞（R93 复核：设备仍不可达）

> 方案 C 进展（2026-12-23 10:20–10:27，**已恢复并验证**）：用户物理重启后设备恢复（boot_count 223）；清理测试包/WAV；安装 `f300_services_instrumentation_fix` 并重启（boot_count 224，+1；overlay `services.jar` sha `e9cd5b2e…` 生效，原 `services.odex` 未改）。基线 dropbox `system_server_crash` 48 条；`WavListeningInstrumentedTest -e play 0` OK 4.093s；**当初崩溃的 `TtsQualityInstrumentedTest` 重跑 OK 57.774s，设备在线、boot_count 224 未变、dropbox 仍 48 条无新增**；app/Kiosk 正常，随后清理测试包/WAV，模块保留。残留：仅两次验证、其他 ROM 路径未穷尽、重刷 system 后需重装模块。详见 `docs/rom-instrumentation-fix-plan.md` §8、`round105-rom-fix-verified.json`。

- 04:54:31 `adb devices -l` 仍为空、USB PnP 无 DOSMONO、`adb shell` 无设备；自 04:36:27 事故起已连续 R91/R92/R93 三轮无法恢复。
- Goal 按策略标记 blocked：具体条件为 DOSMONO T2 物理离线，需人工物理断电/重新插拔；恢复后先运行 `tools/release/recover_after_instrumentation.ps1 -Apply` 清理测试包/WAV 并核验最终状态，再继续设备侧遗留验证。
- 主机侧成果与证据见 `docs/incident-2026-12-23-instrumentation-crash.md`、`round100-*`、`round102-*`、`round103-device-blocked.json`。

- **R106 干净克隆**：HEAD `1efbe74`（mainDirty=False）BUILD SUCCESSFUL 7m12s、bridge 22/22、gate 43/43、compared=6；首次仅 debug/debugTest/releaseTest 因主树增量输出残留临时探针类不一致（production 3 项一致），删除探针源并强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks` 后重建 dist，六项与克隆全部一致（kiosk `4173df21…`、release `4990a186…`、standalone `af1a060e…`、debug `32541f9b…`、debugTest `756242b0…`、releaseTest `95a24a98…`）。

- **R107 干净克隆**：HEAD `126a02f`（mainDirty=False）**首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 5m17s、bridge 22/22、gate 43/43（0.4.1/38）、compared=6 mismatches=0、elapsed 347s；六项 APK 逐字节一致（kiosk `58cb11c8…`、standalone `368834ff…`、release `bce58388…`、debug `23a4ba22…`、debugTest `756242b0…`、releaseTest `95a24a98…`）。

- **R108 干净克隆**：HEAD `60b59af`（mainDirty=False）**首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 5m33s、bridge 22/22、gate 43/43（0.4.1/38）、compared=6 mismatches=0、elapsed 363.5s；六项 APK 逐字节一致（kiosk `6afe8ad0…`、standalone `c99bde43…`、release `aa50dcff…`、debug `a0ed7eae…`、debugTest `756242b0…`、releaseTest `95a24a98…`）。

- **R110 干净克隆**：HEAD `d5d9e04`（mainDirty=False）BUILD SUCCESSFUL 5m1s、bridge 22/22、gate 43/43、compared=6、elapsed 334.1s；克隆输出 kiosk `52d6cc35…`、release `023bcb7b…`、standalone `c78fc1c5…`、debug `45f9fe3b…`、debugTest `756242b0…`、releaseTest `95a24a98…`；首次仅 debug APK 因主树增量输出不一致（`ff5475aa…`），`:app:packageDebug --rerun-tasks`（39 tasks）+ 重建 dist 后六项与克隆全部一致。

- **R112 干净克隆**：HEAD `bcd90af`（mainDirty=False）BUILD SUCCESSFUL 5m9s、bridge 22/22、gate 43/43、compared=6、elapsed 337.7s；克隆输出 kiosk `8085c566…`、release `d0c2f054…`、standalone `75a96e67…`、debug `b8eaa89e…`、debugTest `756242b0…`、releaseTest `95a24a98…`；首次仅 debug APK 因主树增量输出不一致，`:app:packageDebug --rerun-tasks` + 重建 dist 后六项与克隆全部一致。

- **R113 干净克隆**：HEAD `b6dba61`（mainDirty=False）BUILD SUCCESSFUL 4m55s、bridge 22/22、gate 43/43、compared=6、elapsed 333.9s；克隆输出 kiosk `a0f97358…`、release `bc387045…`、standalone `73f245cd…`、debug `91b195d5…`、debugTest `2a3cf1fa…`、releaseTest `42414886…`；production 3 项首次一致，debug/test 经 `--rerun-tasks` 归一后六项与克隆全部一致。

- **R114 干净克隆**：HEAD `b86732d`（mainDirty=False）**首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 4m53s、bridge 22/22、gate 43/43（0.4.1/38）、compared=6 mismatches=0、elapsed 318.7s；六项 APK 逐字节一致（kiosk `d191bdbc…`、standalone `2adf9d60…`、release `65b4d3fa…`、debug `5ad323a6…`、debugTest `2a3cf1fa…`、releaseTest `42414886…`）。

- **R117 干净克隆**：HEAD `2891ac8`（mainDirty=False）BUILD SUCCESSFUL 5m10s、bridge 22/22、gate 43/43、compared=6、elapsed 339.2s；克隆输出 kiosk `10a81cc6…`、release `af623a4d…`、standalone `c89c0ed4…`、debug `5aa6df99…`、debugTest `2ce35dbd…`、releaseTest `ec3efa62…`；production 3 项首次一致，debug/test 经 `--rerun-tasks` 归一后六项与克隆全部一致。

- **R118 干净克隆**：HEAD `d9a7c87`（mainDirty=False）BUILD SUCCESSFUL 5m58s、bridge 22/22、gate 43/43、compared=6、elapsed 389s；克隆输出 kiosk `db2c592b…`、release `92e44c7a…`、standalone `85dfd411…`、debug `9806a5da…`、debugTest `2ce35dbd…`、releaseTest `ec3efa62…`；首次仅 debug APK 因主树增量输出不一致（`3c4cdaa1…`），`:app:packageDebug --rerun-tasks` + 重建 dist 后六项与克隆全部一致。

- **R119 干净克隆**：HEAD `1ea465b0`（mainDirty=False）BUILD SUCCESSFUL 4m31s、bridge 22/22、gate 43/43、compared=6、elapsed 295.9s；克隆输出 kiosk `bb1d6c23…`（297,268,291 B）、release `8cc1b85c…`、standalone `672b6b6c…`、debug `bfe866f7…`（447,745,929 B）、debugTest `2ce35dbd…`、releaseTest `ec3efa62…`；首次仅 debug APK 因主树增量输出不一致（`2684a3e0…`），`:app:packageDebug --rerun-tasks` + 重建 dist 后六项与克隆全部一致。

- **R121 干净克隆**：HEAD `2ccc6d4`（mainDirty=False）BUILD SUCCESSFUL 6m36s、bridge 22/22、gate 43/43、compared=6、elapsed 427s；克隆输出 kiosk `b3972946…`、release `42968130…`、standalone `1ab8c543…`、debug `3294075e…`（447,745,929 B）、debugTest `91ec4cb7…`（820,291 B）、releaseTest `fb035875…`（826,819 B）；production 3 项首次一致，debug/test 经 `--rerun-tasks` 归一后六项与克隆全部一致。

- **R124 干净克隆**：HEAD `83e8e62`（mainDirty=False）BUILD SUCCESSFUL 8m4s、bridge 22/22、gate 43/43、compared=6、elapsed 561.8s；克隆输出 kiosk `bccfd8ce…`、release `5df5d267…`、standalone `8fca5bf0…`、debug `dcc65694…`（447,745,929 B）、debugTest `9debcf43…`（823,855 B）、releaseTest `8c329c35…`（830,915 B）；production 3 项首次一致，debug/test 经 `--rerun-tasks` 归一后六项与克隆全部一致。

- **R126 干净克隆**：HEAD `8086063`（mainDirty=False）BUILD SUCCESSFUL 5m44s、bridge 22/22、gate 43/43、compared=6、elapsed 371.9s；克隆输出 kiosk `1ec61b2f…`、release `1c6eb4ea…`、standalone `efd6ac9d…`、debug `1aefc4c8…`（447,762,313 B）、debugTest `8af23e54…`（823,847 B）、releaseTest `6b432e57…`（830,915 B）；production 3 项首次一致，debug/test 经 `--rerun-tasks` 归一后六项与克隆全部一致。

- **R131 干净克隆**：HEAD `d079ce1`（mainDirty=False）克隆 Gradle 构建 12m19s、bridge 22/22、gate 43/43、compared=6；克隆输出 kiosk `d663d050…`、release `c99ab8d8…`、standalone `41f2f53d…`、debug `803b0f9b…`（447,762,313 B）、debugTest `8af23e54…`（823,847 B）、releaseTest `6b432e57…`（830,915 B）；五项首次一致，仅 debug 增量输出 `481e5ad3…` 经 `:app:packageDebug --rerun-tasks`（39 tasks，3m20s）+ `build_release` 归一后六项全部匹配。verify 包装器因新克隆 Gradle daemon（9560）/worker（23408）持有重定向输出句柄在构建完成后停滞，手动终止后完成比较（wrapper elapsed 1727s 含约 15 分钟停滞）。

- **R133 干净克隆**：HEAD `3d27fed`（mainDirty=False）克隆 Gradle 构建 5m10s、bridge 22/22、gate 43/43、compared=6、elapsed=336.1s；克隆输出 kiosk `36456f05…`、release `2e135214…`、standalone `d917da98…`、debug `2b3ee1fa…`（447,762,313 B）、debugTest `8af23e54…`（823,847 B）、releaseTest `6b432e57…`（830,915 B）；五项首次一致，仅 debug 增量 `9695df29…` 经 `:app:packageDebug --rerun-tasks`（39 tasks，44s）+ `build_release` 归一后六项全部匹配。R132 包装器修复生效：无停摆、无人工干预、clone 目录自动清理。

- **R134 干净克隆**：HEAD `6988af3`（mainDirty=False）克隆 Gradle 构建 4m35s、bridge 22/22、gate 43/43、compared=6、elapsed=301.3s；克隆输出 kiosk `638e2e5a…`、release `e6b27a0b…`、standalone `6ac9c192…`、debug `239de29d…`（447,762,313 B）、debugTest `8af23e54…`（823,847 B）、releaseTest `6b432e57…`（830,915 B）；五项首次一致，仅 debug 增量 `45c615bf…` 经 `:app:packageDebug --rerun-tasks`（39 tasks，44s）+ `build_release` 归一后六项全部匹配。R132 包装器修复生效：无停摆、无人工干预。

- **R137 干净克隆**：HEAD `46bb2a2`（mainDirty=False）克隆 Gradle 构建 5m47s、bridge 22/22、gate 43/43、compared=6、elapsed=379.5s；克隆输出 kiosk `a3c186cb…`、release `cef38bb5…`、standalone `752f3bd8…`、debug `8c358e43…`（447,762,313 B）、debugTest `8af23e54…`（823,847 B）、releaseTest `6b432e57…`（830,915 B）；五项首次一致，仅 debug 增量 `f7665222…` 经 `:app:packageDebug --rerun-tasks`（39 tasks，48s）+ `build_release` 归一后六项全部匹配。R132 包装器修复生效：无停摆、无人工干预。

- **R138 干净克隆**：HEAD `07c04b5`（mainDirty=False）克隆 Gradle 构建 5m30s、bridge 22/22、gate 43/43、compared=6、elapsed=358.6s；克隆输出 kiosk `0488ce34…`、release `7f2c2be2…`、standalone `e692c38e…`、debug `bc2e4847…`（447,762,313 B）、debugTest `8af23e54…`（823,847 B）、releaseTest `6b432e57…`（830,915 B）；五项首次一致，仅 debug 增量 `f1b3eaca…` 经 `:app:packageDebug --rerun-tasks`（39 tasks，47s）+ `build_release` 归一后六项全部匹配。R132 包装器修复生效：无停摆、无人工干预。

- **R140 干净克隆**：HEAD `faab551`（mainDirty=False）克隆 Gradle 构建 6m52s、bridge 22/22、gate 43/43、compared=6、elapsed=442.4s；克隆输出 kiosk `d6a1656e…`、release `d01561e8…`、standalone `75118825…`、debug `eda5a8d5…`（447,762,313 B）、debugTest `8af23e54…`（823,847 B）、releaseTest `6b432e57…`（830,915 B）；五项首次一致，仅 debug 增量 `07239da7…` 经 `:app:packageDebug --rerun-tasks`（39 tasks，61s）+ `build_release` 归一后六项全部匹配。R132 包装器修复生效：无停摆、无人工干预。

- **R142 干净克隆**：HEAD `153e0b75`（mainDirty=False）克隆 Gradle 构建 4m39s、bridge 22/22、gate 43/43、compared=6、elapsed 307s；克隆输出 kiosk `0217cd98…`、release `8a12e102…`、standalone `af258a32…`、debug `b134a987…`（447,795,209 B）、debugTest `9a0d8808…`（823,819 B）、releaseTest `ab5a34fd…`（830,915 B）；三项生产产物首次一致，debug 与两个测试 APK 经 `--rerun-tasks` 归一后六项全部匹配（新测试 APK 更小且确定）。R132 包装器修复生效：无停摆、无人工干预。

- **R143 干净克隆**：HEAD `13a37f1`（mainDirty=False）克隆 Gradle 构建 11m11s（同时安装/尝试 ARM 模拟器镜像争用 CPU）、bridge 23/23（含新进度测试）、gate 43/43、compared=6、elapsed 699.9s；克隆输出 kiosk `07a6be33…`、release `bed4796e…`、standalone `ad6be8a5…`、debug `03122dfe…`（447,795,209 B）、debugTest `9a0d8808…`（823,819 B）、releaseTest `ab5a34fd…`（830,915 B）；五项首次一致，仅 debug 增量 `b7b05d8d…` 经 `:app:packageDebug --rerun-tasks`（39 tasks，163s）+ `build_release` 归一后六项全部匹配；无停摆、无人工干预。
- **本机 AVD（未完成）**：emulator 37.3.10 + API24 ARMv7/ARM64 镜像与 AVD 已创建，但 Windows x64 上 emulator 拒绝 ARM guest；APK 仅 armeabi-v7a 原生库，x86_64 镜像无法跑原生语音引擎。后续做 x86_64 UI-only debug 变体或旧版 ARM-capable emulator；见 `docs/local-avd-notes-2026-12-25.md`。

## 4.23 R144–R146：Goal 语音/点按控制 + 收起目标条 + 声谈自绘对话框 + 更新检查可用（2026-12-25）

- 版本仍 `0.4.1/38`；最终 kiosk **`e026dec4619e8092f451889477a63ae555b5ae2149a6f4edc2c9f69f24466e45`**（297,333,943 B，installed 16:05:09；替代 R143 `07a6be33…`）。JVM 63 suites/314 tests、bridge 24/24、gate 43/43。
- Goal：bridge `GET/POST /shengtan/goal` + App `GoalControl` 语音指令与目标条；仅实时 live 会话可控（当前桌面会话；F300 新会话需保留 live agent 才能启动持久 goal）。目标条默认单行 40px chip，点按展开，操作后/完成/清空自动收起；真机验证收起/展开。
- 自绘 UI：`TeDialog`/`TeToast`/`TeUiKit.input` 替换全部 App 系统 AlertDialog/Toast/EditText（仅 WiFi 密码对话框保留）；真机切换会话弹窗节点全为 `package=aiptt`。
- 更新：设备 config 加 `updateUrl=http://127.0.0.1:18080/update-manifest.json`（115 B/0600）；主机签名更新源 `r146-update-www`（pid 26652）+ `adb reverse tcp:18080 tcp:18080`；真机检查更新显示「已是最新版本 v0.4.1（38）」。回环源依赖 USB/主机服务，生产须 HTTPS。
- 路线图：`docs/dsh-voice-first-roadmap-2026-12-25.md`（消息排队/编辑/删除/插话、模型选择、权限、智能团队协作、压缩上下文、附件处理、存储管理；均待实现）。证据 `round144-146-goal-dialogs-update*`。
- **R146 干净克隆**：HEAD `48a91eb`（mainDirty=False）克隆 Gradle 5m12s、bridge 24/24、gate 43/43、elapsed 340.8s；五项首次一致，仅 debug 增量 `c78357a9…` 经 `:app:packageDebug --rerun-tasks`（39 tasks，52s）+ `build_release` 归一为 `d0bb2533…`（447,827,977 B），六项全部匹配；无停摆/人工干预；设备仍为 kiosk `e026dec4…`。

## 4.24 R147：指令改为声谈 toast 菜单、目标收起为图标按钮（2026-12-26）

- 最终 kiosk **`f5d900a3f7e26b2a11849d88e7774dca71af414bf5922353162cc1d58c918fd9`**（297,333,943 B，installed 00:30:34；替代 R146 `e026dec4…`）；JVM 63/314、bridge 24/24、gate 43/43。
- 按用户校正：移除语音指令拦截与 TTS 控制确认；目标操作改由 agent 行 48dp 目标图标打开 `TeMenu` 声谈 toast 菜单（暂停/继续/完成/清除/新建目标/刷新），反馈 TeToast + 图标颜色。
- 目标收起后只占一个图标按钮，不占整行/不显示文字 chip；真机 R147 验证 agent 行仅 新建 [78,123][139,184]、目标图标 [146,123][207,184]、Agent 药丸 [239,123][458,184]，无 `◎ 目标` 节点；点图标→菜单→继续目标→bridge active/armed rev34。
- 演示更新源换签 R147 清单（canonical `be2dbf01…`，示例 canonical `10d67e37…`）；回环依赖不变。
- 完整 DSH 功能（队列/编辑/删除/插话/模型/权限/团队/压缩/附件/存储）仍仅路线图设计。证据 `round147-goal-icon-toast-menu*`。
- **R147 干净克隆**：HEAD `a6a7379`（mainDirty=False）；克隆 Gradle 6m24s、bridge 24/24、gate 43/43、elapsed 415s；五项首次一致，仅 debug 增量 `08155117…`（448,328,185 B）经 `:app:packageDebug --rerun-tasks`（39 tasks，55s）+ `build_release` 归一为 `4616eead…`（447,827,977 B），六项全部匹配；无停摆/人工干预；设备 kiosk 仍 `f5d900a3…`，目标 active/armed 142/256 rev34，隧道 200。

## 4.25 R148：存储管理第一版（2026-12-26）

- 最终 kiosk **`7da9a3aaaf0a0a70ca0db101af52f6f02f29ee9e1e16991a403da81ec052694b`**（297,350,379 B，installed 00:52:15）；StorageManagerTest 2/2、gate 43/43；debug `684da394…`（447,844,401 B）。
- 设置→存储管理→打开：声谈自绘总览/分类/清理确认/TeToast；真机 47.0 KB 总占用；推入 256 KB dummy 更新缓存→刷新→清理→0 B、文件删除、受保护分类不变。
- 会话附件目录为未来 DSH 附件下载副本预留（当前 0 B）；主机 DSH 附件库不由 F300 删除；附件卡片/下载与其余 DSH 功能仍待实现。证据 `round148-storage-management*`。
- **R148 干净克隆**：HEAD `4738c38`（mainDirty=False）；克隆 Gradle 4m9s、bridge 24/24、gate 43/43、elapsed 273.8s；五项首次一致，仅 debug 增量 `a619b297…`（448,339,172 B）经 `:app:packageDebug --rerun-tasks`（39 tasks，45s）+ `build_release` 归一为 `684da394…`（447,844,401 B），六项全部匹配；无停摆/人工干预；设备 kiosk 仍 `7da9a3aa…`。

## 4.26 R149：语音消息排队 + 立即插话（2026-12-26）

- 最终 kiosk **`3df9cebfc0954a5dafc5db23d097a4523979bcfd3ec25c419d815c41bd55080a`**（297,350,379 B，installed 01:09:40）；gate 43/43；debug `f3c2138e…`（447,844,401 B）。
- 发送中可继续按住 PTT 口述，B 入队；排队条点按打开 toast 队列菜单（立即插话并发送首条/清空队列）；操作行新增橙色「立即插话」（打断当前回复并优先发草稿/队首）；回复完成自动发送下一条。
- 真机仅验证空闲界面不受影响与 goal active/armed 144/256；真实 PTT 的排队/插话运行态未实测（无合成麦克风），需人工语音确认。
- 其余 DSH 功能（编辑/删除、模型、权限、团队、压缩、附件下载/卡片）仍仅路线图设计。证据 `round149-voice-queue-interject*`。
- **R149 干净克隆**：HEAD `415ca5c`（mainDirty=False）；克隆构建 4m9s、bridge 24/24、gate 43/43、elapsed 274.3s；五项首次一致，仅 debug 增量 `48c1bc7e…`（448,359,789 B）经 `:app:packageDebug --rerun-tasks`+`build_release` 归一为 `f3c2138e…`（447,844,401 B），六项全部匹配；无停摆/人工干预。设备 kiosk 仍 `3df9cebf…`，但队列/插话真实 PTT 运行态仍未实测。

## R150 验证轮（2026-12-26，goal round 145）

- 全量 JVM **64 suites / 316 tests / 0 failures**；bridge **24/24**；F300 检查更新在 R149 清单下显示「已是最新版本 v0.4.1（38）」，源 sha `3df9cebf…`；MainActivity t147、LOCKED；goal active/armed 145/256 rev34。
- 无产品代码改动；R149 干净克隆记录保持。R149 队列/插话真实 PTT 运行态及剩余 DSH 功能仍待完成。证据 `round150-verification*`。

## R151 只读就绪核对（2026-12-26 01:21，goal round 146）

- `demo_status.ps1` → **DEMO READY: all checks passed**；会话 `session-c97d40ae…` 最新活跃且已载入；MainActivity t147、LOCKED、boot 226、电量 100%、WiFi A40；更新源 200 / sha `3df9cebf…`；goal active/armed 146/256 rev34；watchdog restarts=0；无新崩溃。
- 无产品代码改动；R149 仍为最终 kiosk；真实 PTT 队列/插话与剩余 DSH 功能仍待完成。证据 `round151-demo-readiness*`。

## R152 桥接只读主机附件统计（2026-12-26 01:35，goal round 147）

- 新增 `GET /shengtan/storage`（Bearer）：只读统计 `~/.dsh/attachments/v1/{objects,tmp}`；bridge-unit **25/25**；热重载后实测 objects 97 文件 / 14,365,963 B、tmp 0，桥/隧道/DSH 稳定。
- App/kiosk 未改（仍 R149 `3df9cebf…`）；F300 存储页接入待下轮；主机附件不删除。证据 `round152-host-storage-api*`。

## R153 存储管理接入主机附件只读卡（2026-12-26 01:28，goal round 148）

- F300 存储管理显示「DSH 主机附件（只读）：13.70 MB · 97 个对象；临时文件 0 个 · 0 B；由主机 DSH 管理，不在此删除」。kiosk `db8b6a58…`（297,350,379 B，installed 01:28:22）；gate 43/43。
- 待补：R153 干净克隆/debug 归一、R153 清单换签、全量 JVM/bridge 重跑；R149 队列/插话真实 PTT 与其余 DSH 功能仍待完成。证据 `round153-storage-host-card*`。
- **R153 干净克隆与清单**：HEAD `ffeb4c4`（R153 代码；后续提交仅文档）；克隆构建 **?**、bridge **25/25**、gate 43/43、elapsed 264.4s；kiosk `db8b6a58…`、release `b73ac799…`、standalone `4c793708…`、debugTest `9a0d8808…`、releaseTest `ab5a34fd…` 首次一致，仅 debug 主树增量 `a333a670…` 与克隆 `565abb81…` 不一致，`:app:packageDebug --rerun-tasks`+`build_release` 归一为 **`565abb81d43d933b5558201f95ee404e4b7cbbf6f9fcac2cd325a2e59d32bd41`（447,844,401 B）**，六项全部匹配；示例/演示清单已换签 R153 kiosk 并更新本地更新源 APK（`adb reverse tcp:18080` 已恢复）；R153 后全量 JVM 未重跑（上次全量 R150 64/316）。

## R154 R153 后回归（2026-12-26，goal round 152/153）

- 全量 JVM `:app:testDebugUnitTest`：**64 suites / 316 tests / 0 failures / 0 errors / 0 skipped**（R153 代码）；bridge 25/25（R153 干净克隆）；更新源 200 / sha `db8b6a58…`；主机附件只读统计 97 对象 / 14,365,963 B、tmp 0；goal active/armed 152/256 rev34；F300 MainActivity t150、R153 kiosk。
- 无产品代码改动；R149 队列/插话真实 PTT 运行态与剩余 DSH 功能（编辑/删除、模型、权限、团队、压缩、附件下载/卡片）仍待完成。证据 `round154-r153-regression*`。

## R157 增量（2026-12-26）

声谈已可在 F300 原生设置「DSH 助手 → 模型选择」通过声谈自绘 toast 菜单查看并切换 DSH 默认模型，真机 tokvault↔eyuai 往返成功；桥接 29/29、JVM 65 suites/320 tests、gate 43/43；kiosk `8294894f…`（297,366,763 B）已安装、base SHA 一致。该能力仍是内部受控试用增量，不改变上文正式发布 Go/No-Go 与生产 HTTPS 源、密钥轮换、法务等未关闭项；当前切换的是 DSH 全局默认（后续新 Agent），不含按会话模型、权限/审批、团队协作、上下文压缩与附件下载。证据 `verification/audit-2026-12-21/round157-model-selection*`。

## R158 增量（2026-12-26，goal round 1）

F300 设置 → DSH 助手新增可点按的「智能团队协作」开关，真机成功关闭并恢复开启实时根会话的 DSH Agent Teams 模式，桥接读回与 UI/Toast 一致；仅点按原生控件，无输入法/语音命令。JVM 66 suites/323 tests、bridge 31/31、gate 43/43；新 kiosk `ad4377fb…`（297,366,763 B）已装且 base SHA 一致。正式发布 Go/No-Go 与生产 HTTPS 源、密钥轮换、法务等风险不变；不表示已验证实际多代理任务运行。

## R159 增量（2026-12-26，goal round 2）

F300 设置 → DSH 助手新增「上下文压缩」：显示实时占用（实测 47.8 万 / 100 万 tokens、707 节点）与声谈原生 toast 菜单，菜单提供确认压缩/刷新/关闭；模型压缩调用路径、等待计时、错误映射与前后统计已实现并经 JVM 67 suites/327 tests、bridge 34/34、gate 43/43 验证；最终 kiosk `51a1ca16…` 已安装、base SHA 一致。真实主机仅执行只读占用与 F300 刷新，**未在活跃 47.8 万 tokens 会话上实际压缩**；用户点按前不得宣称真实压缩已完成或真实缩减。正式发布 Go/No-Go 与生产 HTTPS 源、密钥轮换、法务等风险不变。

## R160 增量（2026-12-26，goal round 3）

F300 设置 → DSH 助手新增「权限设置」：显示当前实时会话的 DSH 权限预设及沙箱/审批策略，高风险完全访问用危险色；点按自绘菜单选预设，再经声谈自绘二次确认（切到完全访问为危险样式），桥接调用官方 DSH `setPreset` 并读回。真机已验证：取消不写入、从危险默认临时收紧到只读再恢复原 `danger-full-access`，Toast/行/桥接读回一致。JVM 68 suites/330 tests、bridge 36/36、gate 43/43；kiosk `cf4242e1…` 已安装且 base SHA 一致。边界：只实现权限预设，不含交互式工具审批 UI；正式发布 Go/No-Go、生产 HTTPS 源、密钥轮换、法务等风险不变。

## R161 增量（2026-12-26，goal round 4）

F300 存储管理新增 DSH 主机图片附件库浏览器（最近8个真实对象，元数据/尺寸/摘要前缀），点按「保存」下载到应用私有会话附件，客户端强制 SHA-256 与内容 ID 一致后才原子落盘；本地占用即时更新，清理仅删本地副本并恢复可保存，主机库保持97对象/14,365,963 B。真实保存2个PNG→241.0 KB/2文件→清理回0 B/0文件；最终kiosk `491e76c5…`（297,399,531 B）已装且base SHA一致；JVM 69 suites/334 tests、bridge 38/38、gate 43/43。边界：仅原始图片对象浏览/保存/清理，不含聊天附件卡片、通用文件引用或预览/分享。正式发布Go/No-Go、生产HTTPS源、密钥轮换、法务等风险不变。

## R162 增量（2026-12-26，goal round 5）

存储管理的主机DSH图片附件新增声谈自绘屏内预览：未保存对象仅以已验证下载到内存解码预览、不自动落盘；已保存对象直接预览F300私有副本；等比适配屏幕，关闭/BACK/点外退出，无外部查看器。真实F300两次预览UI节点与截图像素统计确认内容实际渲染；随后清理本机副本回0 B/0文件，主机仍97对象/14,365,963 B。最终kiosk `d5933961…`（297,399,531 B）已安装且base SHA一致；全量JVM 69 suites/334 tests、bridge38/38、gate43/43。边界：仅等比预览，无缩放/旋转/分享/外部打开/通用文件预览；正式发布Go/No-Go、生产HTTPS源、密钥轮换、法务等风险不变。

## R163 增量（2026-12-26，goal round 6）

DSH助手新增独立的「当前会话模型」设置行/声谈自绘TeMenu，经官方Agent `model.current/select`只为绑定实时桌面会话选择模型并读回确认，全局默认仍单独管理。真实主机+F300：会话 eyuai→tokvault.stream时全局保持eyuai；恢复会话eyuai后桥接session/global均eyuai，原有效选择恢复，权限/团队/health稳定。桥接新增GET/POST `/shengtan/session-model`，bridge39/39、JVM70 suites/337 tests、gate43/43；最终kiosk`fd62fd46…`（297,415,915B）已装base SHA一致。边界：仅绑定实时桌面会话；F300自建纯语音会话仍是回合式/全局路由；未强制旧会话下一次推理，真实模型无推理档位（子菜单/错误状态仅mock覆盖）。正式发布Go/No-Go、生产HTTPS源、密钥轮换、法务风险不变。

## R164 增量（2026-12-26，goal round 7）

附件声谈内预览从仅等比适配升级为可交互缩放/拖动/旋转/还原：纯有界状态与MATRIX图片视图，四按钮48dp+状态行「缩放N%·旋转D°」，最大6倍、90°步进，偏移限界；仍应用私有、无外部分享/查看器。真实F300未保存PNG：100%→125%（截图40.3%像素变化）→单指拖动（36.2%）→旋转90°（61.9%）→还原100%/0°整帧与初始完全一致且边界禁用恢复；本地/主机附件均未改，DSH稳定。全量JVM71 suites/341 tests、bridge39/39、gate43/43；最终kiosk`2434e605…`（297,415,915B）已装base SHA一致。边界：双指/双击真机未独立注入，仅纯状态单测；仅PNG真机；无GIF动画/EXIF/裁剪/分享/外部打开/通用文件预览。这属于附件体验打磨，审批卡/消息编辑删除/聊天附件卡仍未做；正式发布Go/No-Go、生产HTTPS源、密钥轮换、法务风险不变。

## R165 增量（2026-12-26，goal round 8）

F300设置→DSH助手新增「主机会话记录」只读页面：经既有Bearer转录接口显示绑定桌面实时会话最近40条净化用户/助手纯文本（每条≤4000字），响应新增total/returned供截断页脚；不含系统/思考/工具，正文仅内存显示不落盘。真实主机total448/returned40；F300实际显示最近40更早408未加载，上滑见用户标签/时间/正文节点，刷新完成回底部，点击仅返回/刷新，无编辑/删除/导出或输入法。首版遗漏Manifest声明在真机触发崩溃，补声明重建重装后最终kiosk`aabcb3c3…`（297,432,339B）base SHA一致、DSH稳定。全量JVM72 suites/345 tests、bridge39/39、gate43/43。边界：只读文本窗口，不是消息编辑、删除或批准功能；无搜索/导出/Markdown/转录内附件。审批、长期live句柄、R149真PTT、真实压缩与正式发布Go/No-Go仍待；生产HTTPS源/密钥/法务风险不变。

## R166 增量（2026-12-26，goal round 9）

主机会话记录只读查看新增按需向前分页：桥接现有Bearer GET支持before排他游标/limit≤40并返回start/end/hasOlder/hasNewer，默认最近40不变；单测45条全遍历无重叠、真实主机页范围408→368→328连续。F300列表顶部及底部均有48dp「加载更早消息（还有N条）」，加载时互斥禁用，成功前置并保持底部阅读位置、渐进页脚/按钮，失败TeToast保原列表。真实F300初始最近40/更早408、尾部正文节点3454字；点按见加载中禁用态，约7秒后最近80/更早368、按钮递减且同位置尾部节点仍3454字。仅真机加载一页，全加载/空最旧页由单测覆盖。全量JVM fresh72 suites/346 tests、bridge39/39、gate43/43；最终kiosk`289ba37a…`（297,432,339B）已装base SHA一致。边界：只读按需分页，仍无编辑删除撤回/搜索导出/Markdown/附件/审批；R149真PTT、真实压缩、长期live句柄、正式Go/No-Go仍待；生产HTTPS源/密钥/法务风险不变。

## R167 增量（2026-12-26，goal round 10）

主机会话记录只读查看新增固定可点的角色范围「全部消息 / 只看我 / 只看 DSH」：桥接在已净化文字集合上先过滤角色再分页，真实主机全部448/用户276/助手172且返回role一致；加载时筛选与刷新互斥。F300实测全部初始最近40/更早408尾正文3454→只看DSH 最近40/更早132→只看我最近40/更早236→只看我加载旧页最近80/更早196且尾部长度892保持→恢复全部。无输入法/系统控件/落盘，私密正文不入报告。全量JVM fresh72 suites/346 tests、bridge39/39、gate43/43；最终kiosk`adb8db64…`（297,432,339B）已装base SHA一致，DSH稳定。边界：仅只读角色筛选，无关键词搜索/导出复制/Markdown/附件；编辑删除撤回重试、审批应答、长期live句柄仍未做。R149真PTT、真实压缩、正式Go/No-Go和生产HTTPS/密钥/法务风险不变。

## R168 增量（2026-12-26，goal round 11）

主机会话记录只读查看新增底部独立48dp「连续加载全部（还有N条）」动作：一次显式点按后后台按同角色/相邻游标连续取更早页，安全进度文本实时更新，只有严格相邻/计数/filter/total校验通过的页才进入最终内存列表；全部完成后隐藏加载动作、footer「已加载全部448条消息。」并保持底部阅读位置，中途失败保留连续前缀/离开丢弃内存。真实F300从40/408单击一次，经80→120→…→440→448约100秒全量完成11旧页，尾部正文长度3454保持，最终可点击仅返回/刷新/角色筛选；返回MainActivity t195/LOCKED/100%，health200，附件97对象，DSH稳定。HostTranscriptTest6项（全量JVM fresh72 suites/347 tests）、bridge未改39/39、gate43/43；最终kiosk`8dfbf5f4…`（297,432,339B）已装base SHA一致。边界：只读纯文本，无消息编辑删除撤回重试/审批/搜索导出/Markdown/附件；真机全量仅默认全部范围，过滤范围连续/失败由模型与代码覆盖；不持久缓存。R149真PTT、真实压缩、正式Go/No-Go、生产HTTPS/密钥/法务风险不变。

## R169 增量（2026-12-26，goal round 12）

主机会话记录只读查看新增固定底部两枚46dp声谈导航「跳到最早已加载」「回到最新消息」，加载/分页期间与筛选/刷新一起禁用。真实F300 t198：初始读取中两键disabled；加载40条底部footer最近40/更早408，两导航enabled，尾正文3454。点最早已加载立即到已加载范围顶部（header、顶部加载按钮、角色用户2助手1/时间3、正文长度22/75/4000）；顶部单页再加载一页时加载中导航disabled，完成后锚定原顶内容；点最早已加载到新最早（顶部按钮还有368、可见仅用户1/时间1/正文580）；点回到最新回底部footer最近80/更早368、尾正文3454。返回MainActivity t198/LOCKED/100%，health200，附件97对象，DSH稳定。全量JVM fresh72 suites/347 tests、bridge未改39/39、gate43/43；最终kiosk`8c0df323…`（297,432,339B）已装base SHA一致。边界：这是只读历史导航体验收尾，不是编辑/删除/审批/搜索导出/Markdown/附件；真机验证40与80条，全量448后的导航组合未重复；无持久缓存。R149真PTT、真实压缩、长期live句柄及正式发布Go/No-Go仍未完成；生产HTTPS源/密钥/法务风险不变。

## R170 增量（2026-12-26，goal round 13）

主机会话记录连续加载新增加载中可点「停止连续加载（已加载X/总）」，停止后按钮变「正在停止连续加载…」并禁用、TeToast说明保留已校验页；worker不再发下一页，在途有效页返回后保留，最终一次提交并恢复单页/连续/筛选/刷新/导航与底部位置。真实F300 t201：初始40条footer40/408；点连续开始进度40→80，t8点停止即时捕获禁用/停止态与TeToast；在途页返回后最终120条/更早328，操作全部恢复enabled，尾正文3454。返回MainActivity t201/LOCKED/100%，health200，主机附件97对象，DSH稳定。全量JVM fresh72 suites/347 tests、bridge未改39/39、gate43/43；最终kiosk`3411ae79…`（297,432,339B）已装base SHA一致。边界：协作停止非立即HTTP abort，在途有效页可多保留一页80→120且不回滚已提交；仅只读内存历史UX，仍无消息编辑删除撤回审批/搜索导出/Markdown/附件，无持久缓存。R149真PTT、真实压缩、长期live句柄、正式Go/No-Go和生产HTTPS/密钥/法务风险不变。

## R171 增量（2026-12-26，goal round 14）

主机会话记录只读消息卡新增显式点按复制：点单条消息打开声谈自绘TeMenu，标题标明消息角色与正文字符数，明示仅点按后复制该条正文、不含角色/时间/其他消息，并警告写入系统剪贴板后其他应用粘贴可能可见、请留意隐私；关闭不写。选择复制才调用Android ClipboardManager.setPrimaryClip，成功TeToast反馈角色/字符数（不包含正文），失败友好提示；不自动复制、不记录正文、不落盘、不读取/清空剪贴板，无输入法/TTS/编辑删除审批。真实F300 t204点可见DSH回复卡（3454字符）捕获完整自绘菜单与TeToast「已复制DSH 回复正文（3454 字符）到剪贴板」；adb环境不能独立读取剪贴板字节，只证明setPrimaryClip正常返回与自绘成功反馈。返回MainActivity t204/LOCKED/100%，health200，附件97对象，DSH稳定。全量JVM fresh72 suites/347 tests、bridge未改39/39、gate43/43；最终kiosk`4cc41333…`（297,432,339B）已装base SHA一致。边界：剪贴板是应用外数据共享，内容可能持续到覆盖/清空，由用户负责；仅单条显式复制，不是批量导出/搜索/消息编辑删除/审批；R165–R171多为只读历史体验，不表示核心写操作或整体生产Go/No-Go完成。R149真PTT、真实压缩、长期live句柄、生产HTTPS/密钥/法务风险不变。

## R172 增量：交互审批真实链路

R172 让 F300 真正处理 DSH 交互式工具审批；桥接不抢瀑布 answerer，而以 owner peer 接入官方 typertGateway `$events` 共享通道。桌面与 F300 都是客户端，官方网关首个 `$events/result` 结算并广播 cancel，其他端撤卡；事件以唯一 eventId 标识，提交只一次、非 pending 或不确定不自动重试。F300 设置新增「工具审批」：仅读取当前绑定会话待办，展示工具名/理由；「允许一次」必须二次确认，「拒绝」也确认。真实 F300 t207：账号当前会话出现真实 pwsh 越界写审批，F300 显示「待处理1项」→自绘菜单→确认「允许一次工具调用？」→点允许→TeToast「已提交『允许一次』，由 DSH 网关结算；其他客户端将自动收卡。」，待办归零，主机实际生成探针文件并完成回合；随后恢复 danger-full-access、删除探针文件/临时测试入口。桥接单测 **40/40**（新增真实 fanout 模型：session隔离、一次提交同peer、迟到409、桌面已答不冒领），全量 JVM fresh **73 suites/350 tests**（新增审批模型/文案/MockWebServer3项），gate仍43/43，最终kiosk `97a65dbd…`（297,448,723B）已安装base SHA一致。边界：真实设备只点允许一次；拒绝/并发桌面点击/超时/不确定结果由 mock/代码路径覆盖；审批帧只有工具名/callId/reason无完整参数，不能当完整风险审阅；消息编辑删除/搜索等仍未实现。

## R176 增量：真实模型上下文压缩已执行

R176 真实模型驱动上下文压缩已在用户明确授权的当前绑定会话 `…dcaf` 首次实际执行：F300 R175 设置自绘「上下文压缩」实时显示 **48.2 万 tokens / 100 万（48.2%）· 732 个上下文节点**；点「压缩」→声谈菜单「上下文 · 已用48.2%」→点「立即压缩上下文（较早历史替换为摘要，保留近期内容；原始日志保留）」。DSH真实引擎完成，F300自绘Toast「上下文已压缩：**370,171 tokens** 的较早历史已替换为摘要，用时 **50.8 秒**。」，设置行更新为 **11.6 万 tokens /100万（11.6%）· 3 个上下文节点**。主机 `/shengtan/context` 前后：可用/实时/canCompact均true，实测 `surfaceTokens 482224→115606`（减少366,618）、`nodes 732→3`；`pressureTokens`字段仍482215（不同指标，未声称该字段下降）。原始只读记录主机条数456→457（新增压缩摘要材料），未丢失原始历史用于只读查看。本轮无代码/APK改动，仍沿R175最终产物。边界：已验证真实模型/引擎返回完成且活跃上下文显著缩小；未额外发起压缩后新模型回合评估摘要语义保真，也未推广到其他会话或模型。R159从「仅菜单/桥接验证，实际压缩未执行」更新为「已授权真实会话执行成功」。

## R178 语音主链路恢复缺陷修复

R178 合成语音验收发现并修复真实生产崩溃：真实本机合成语音经F300 PTT进入离线ASR，经硬件B发送给真实DSH Agent后返回了结构化 `A2UI · VoiceReply`；卡片渲染/恢复时重复 `addView`，导致「声谈屡次停止运行」崩溃循环（日志：`The specified child already has a parent`, `TeMainScreen.renderSurfaces -> MainActivity.restoreConversation`）。修复：`assistantBubble(attach=true)`封装自身挂载，`voiceReplySimpleBubble(attach=false)`把挂载交给`renderSurfaces`，不再重复挂到thread。全量JVM fresh73 suites/350 tests通过。新kiosk `ef09b176…`（297,448,723B）真机覆盖安装于崩溃现场数据，t225正常恢复并展示持久化的结构化回复、草稿为空，无新FATAL，证明不是靠清数据恢复。release`71473ca2…`、standalone`7a6705a7…`、debug主树`64968f38…`（448,596,095B待克隆归一）；桥接41/41、gate43/43；清单重签发布，临时私钥删除。边界：本轮修复恢复崩溃并证实真实合成声发送到模型/结构化回复落盘；完整排队/插话流程尚未完成，留后续；R178克隆待收尾。

## R183 增量：立即插话客户端确定性通过

R183 按用户授权B在F300完成确定性慢后端立即插话真机instrumentation：`VoiceInterjectInstrumentedTest`取消@Ignore，临时安装releaseTest APK、force-stop并隔离直连loopback；备份加密会话/配置/UI偏好并在finally恢复。loopback首答故意延迟6.5秒，第二答180ms；测试通过（**OK (1 test)，12.64s**）：首稿发送在途→第二稿进入到队列（可见排队中1条、草稿清空、仅1个HTTP请求）；调用真实可见可点的声谈自绘「立即插话」后同步退出旧发送态、显示「已打断上一轮」；队列短句成为替代请求并只持久化一次 `NEW_INTERJECT_REPLY_OK`；超过原6.5秒延迟后旧 `OLD_STALLED_REPLY_MUST_NOT_BE_SAVED` 从未入库，HTTP总尝试恰2次无重试。修复了测试自身3个问题：ActivityScenario主线程常驻ticker等待超时→手动启动；HTTP Content-Length按UTF8字符读取中文body挂起→ISO-8859-1按字节；误把第二请求历史中的首轮prompt当重试→精确核对两次请求顶层正文。恢复：卸载测试APK、复位键并重启，MainActivity t246/LOCKED/100%，生产旧会话及DSH-LOCAL绑定保留、无隔离测试串写入，ASR/TTS IDLE草稿空，主机health200。全量JVM fresh73 suites/350 tests、桥接41/41、gate43/43；kiosk仍`26fda93d…`，仅测试APK更新。**验证边界**：确定性证明了F300侧立即插话按钮/客户端取消/旧回调抑制/队列替换/新回复落库；不证明真实远端DSH模型断开后立即停止内部计算（桥接onClose会abort AbortController并协作调用agent.cancel），R181真实主机表现仍提示服务端取消/并发回合语义需单独核对。R182/R183克隆归一待后续。

## R184 增量：断连取消传播单测

R184 新增桥接真实HTTP客户端断开单测：真实本地桥接+受控停滞Agent，客户端fetch在followup在途后由AbortController断开，客户端收到AbortError；桥接恰好一次调用`agent.cancel({kind:"hook",reason:"a2ui-bridge client_closed"})`、恰好一次dispose句柄，之后`/health`仍200，无超时强杀、无重复取消。桥接单测 **42/42通过**，release管线Gradle3秒/总27秒、BRIDGE42/42、gate43/43；仅测试与证据变化，六项APK哈希与R183归一结果完全相同。结合R183，现在确定性证据覆盖两端契约：F300客户端立即插话会取消旧HTTP并抑制旧回调，桥接检测真实断连后传播一次协作取消并释放句柄。**边界仍是远端DSH真实模型内部计算的停止速度/回合并发隔离**：mock的cancel同步完成，不能量化真实模型何时停止消耗或是否仍产生后台输出；R181真实主机两用户回合迹象仍需单独集成核对。无新生产代码/APK，R184测试文件变更未单跑克隆（二进制未变）。

## R185 修复：已被桌面打开的会话的语音接续

R185 修复「F300已切到当前桌面会话，语音却落到声谈工作区新会话」：只读证据显示c97仍457条、今天没有新消息；最新默认声谈工作区会话`9bf28531…`今天11:20:55出现3条本次新对话。根因是c97由桌面打开已经live，DSH只允许每个id一个live实例，桥接旧逻辑只调用`ctx.agents.resume(c97)`失败后静默新建默认声谈会话；响应已有`X-F300-Session-Reset:1`但F300解析后未提示且覆盖保存新id，所以用户看到“切过去了”，实际下一句越聊越到新会话。修复：桥接对请求的sessionId先查`ctx.agents.get`活实例，存在则直接向同一桌面Agent `followup`仅新用户句、等待原turn完成、按baseline截取本轮结果并返回同一id且不发重置头；不dispose/不拥有借用的桌面Agent。非live持久化仍走resume；真正无法恢复时才沿用fallback，F300现在明确TeToast「原会话无法继续，主机已新建会话…」不再静默漂移。验证：桥接43/43（新增live attach单测：resume0/create0/不dispose/不取消/同id/仅新句）、全量JVM fresh73 suites/350 tests、gate43/43。R185 kiosk`76a4ea30…`（297,448,723B）已安装实拉SHA一致并重签发布清单；主桥已热载。注意用户旧版本已把保存指针覆盖为新建会话，升级后需在F300工作区/会话列表再选一次当前桌面会话；本轮没有向正在执行本任务的c97硬塞真实语音消息，真实下一句续聊增长待你点按确认。R185克隆待收尾。

## R186 增量：已打开会话正忙时的排队与桥接更新排空风险

R186 修复R185后继并发问题：当F300语音发到已被桌面打开且正忙的会话，旧逻辑立即followup入DSH队列，但桥接按first idle采样可能早于队列新turn开始，导致回复丢失/缺turn。现在借用的live Agent先等`whenIdle`真正空闲，再记录baseline并followup；等待期间entry.agent未设置，所以F300取消/超时不会误取消桌面进行中的回合；配置了timeout也会覆盖等待，空闲后同id送新句。桥接新增单测（忙桌面前90ms followup0/create0/resume0，释放后200同id无reset、followup恰1、新回复返回、桌面cancel0/dispose0）并全部 **44/44通过**；release管线Gradle16s/BRIDGE44/44/gate43/43，六项APK哈希与R185归一完全一致，无应用/桥接产物二进制变化。真实主机r67已加载，健康200；用户13:54:48从F300重发已进入当前会话（total124新user len17），路由正常。运维事故记录：此前r67热重载时有F300在途请求，旧桥停服返回503 The DSH A2UI bridge is stopping，F300显示未收到但本地保留消息；这是我在用户测试时重载维护造成，不是自动取消或新会话bug。今后测试期间不热重载；生产部署必须做排空/蓝绿或先通知停发，不能把热更新当零中断。
