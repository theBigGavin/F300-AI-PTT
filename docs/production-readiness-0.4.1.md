# 生产就绪度评估与发布检查清单（0.4.1 / BUILD 38，2026-12-22，Round 75/85 汇总）

> 目的：把 84 轮（goal round）以来的验证证据、仍未关闭的风险与下一次正式发布（建议 0.4.1 / 38）的门槛集中到一页，供发布决策与后续轮次排期。详细逐轮记录见 `verification/audit-2026-12-21/REMEDIATION-STATUS.md` 与 `docs/release-notes-0.4.0.md`。

## 1. 当前基线

- 版本：**`0.4.1` / `versionCode 38`**；官方 kiosk `6afe8ad00e8ec49eb79c90ca2ebb3e725fdf78caeee67ac448919ccd69ba6efe`（R108 新最终构建，297,268,231 B；旧 R107 `58cb11c8…`/R106 `4173df21…`/R91 `2fae64a5…` 已被取代）（297,268,231 B / 283.50 MB）；standalone `ecd2431a…d228708`、release `146e4bc0…1eadd`、debug `f77a71c9…18560f1`（426.99 MB）、debugTest `756242b0…fcc269001b`、releaseTest `95a24a98…514829c0e`。
- 设备当前安装：kiosk `2fae64a5…`，`lastUpdateTime=2026-12-23 02:12:55`，拉回 SHA-256 与 dist 一致；`versionCode=38 / versionName 0.4.1`，`firstInstallTime=2026-12-21 16:46:50`（37→38 原位 OTA）。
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
| 离线 ASR | 真实 PTT→麦克风→离线 Paraformer→草稿/发送；部分结果/修订/最终回写；声学回环（TTS 外放→麦克风）多次成功；F9/F10/F11 真实按键 | `round79-asr-streaming-latency-live-corrections.json`、`round76-*`、`round82-acoustic-*` |
| ASR 性能（应用层） | 首字 2.97s→约 0.66–1.44s；修订随解码即时刷新并同步暂定草稿；尾静音复用松手→草稿 0.25–1.45s；松手仍在说话时回退全量解码（约 2.5–4.7s） | `round79-*`、`round82-operator-profile-comparison.txt` |
| ASR 原生算子 | ARMv7 NEON LayerNorm/RMSNorm（ORT 源码补丁，11 文件）；单线程微基准 4–5.8×；per-op 118.2→61.4 ms/run（−48%）；生产 sherpa A/B：1760 vs 1816.5 ms 中位（约 −3%）；文本不变 | `round82-armv7-neon-layernorm.json`、`round73-production-ab-layernorm.*` |
| 原生调研 | 真机 per-op 画像：DQMM 1032 ms/run（42.9%）为最大热点；QGEMM 单线程基线 3.06–3.27 GFLOP/s；逐元素 NEON 快速路径阴性（已回退） | `round81-*`、`round83-*`、`tools/native/mlas/{qgemm_bench,layernorm_bench}.cpp` |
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
| **P1** | 更新源单点/备用镜像/弱网下载 | **R109 真实重启续传**：限速下载临时目标 29,163,520 B → `adb reboot`（boot_count 224→225）→ `.part` 持久化 56,754,176 B + `.meta` → 重启后检查/下载 → `Range=bytes=56754176-` 206 续传 243,348,475 B → 完整通过大小/SHA-256 后被安装前校验拒绝；`updates/` 清空、包保持 38/0.4.1。R87 mirrors、R88 Range、R90/R93 取消重启、R109 真实重启均通过；真实 GitHub/HTTPS CDN 仍不可测（R94 设备直连 GitHub 阴性）。 | 继续找稳定窗口验证真实 HTTPS 源；真实弱网/满盘/多区域 CDN |
| **P1** | 更新源单点/备用镜像/弱网下载（旧行） | **R94 真机直连 GitHub 阴性**：公开 Release 资产仅 1856 B（主机可 200 获取），设备两次下载约 30s/23s 均「网络超时，请检查 WiFi 后重试」，保持 38/0.4.1；当前设备 Wi-Fi 直连 GitHub 连 1.8 KB 都不可用，不宜作直连/唯一更新源。R87 签名 mirrors 回退、R88 Range 续传、R90/R93 回环弱网/取消重启演练均通过；自有 HTTPS/CDN + mirrors 仍为推荐。 | 若仍要用 GitHub，需经稳定代理/镜像或换网络实测；优先自有 HTTPS 主源+备用镜像；真实弱网/满盘/多区域 CDN | R93 已验：取消下载并强停应用后重启，`.part/.part.meta` 持久化，重新下载用 `Range=bytes=<partial>-` 206 续传成功（104,988,672 B → 195,113,979 B），随后完整通过大小/SHA-256 校验。 | 真实 GitHub/HTTPS CDN 传输仍因主机网络不稳未完成实测（本轮下载中断/后续 TLS 失败，结论不成立）；继续找稳定网络窗口验证；真实弱网/满盘/多区域 CDN |
| **P1** | 更新源单点/备用镜像/弱网下载（旧行） | R87 已支持签名 `mirrors` 回退；R88 已支持 Range 断点续传（`.part` 按 `sha256:size` 绑定、严格校验 206 Content-Range、同源重试一次、可切 mirrors 续传）与磁盘空间预检，本机回环断连演练通过；但**真实 GitHub/HTTPS CDN 镜像未实测**（API24 证书链/302/速度/Azure Range 行为），未在真实弱网/满盘下演练。 | 在 Android 7.1 真机实测 GitHub Release/其他 HTTPS 镜像；真实弱网/满盘演练；多区域 CDN；生产仍以自有 HTTPS 主源 + 备用镜像为方案 |
| **P1** | frp 隧道服务器证书校验 | `frpc` 配置 `transport.tls.enable=true` 但未校验证书（自签/无 SAN 的 frps 证书），存在 MITM 风险；Agent/内置 frpc 均如此 | 为 frps 配置带 SAN 的受控证书，frpc 设 `trustedCaFile`/`serverName`，把 CA 纳入 pairing invite/config 并真机验证 |
| **P1** | Kiosk 审计回滚/整份删除 | HMAC 阻止重算/降级；R89 起设置页正常时显示短链头指纹（如 `f28c1d7d…3b35ba`）供操作员外部记录，contentDescription 提供完整 64-hex 链头 + MAC 起始序号，真机与链文件一致；但 root 清空审计+Keystore 密钥、回滚旧快照仍不能本地防，且**尚无自动定期上报/管理端或 OTA 对账**。 | 管理端/OTA 对账或定期自动上报锚点；操作员流程写入运维手册；真机触发 64KiB 轮转；`pin_migrated` 签名路径真机验证 |
| **P1** | 设备可用性/恢复（R100 事故） | **OPEN**：Round 100 第二次 app instrumentation 触发 ROM InstrumentationWatcher/system_server 崩溃，设备自 04:36:27 起 ADB/USB 失联，至 04:48+ 未恢复；最终 app/审计状态未核验；测试包 `com.f300.aiptt.test` 与测试 WAV 残留。已写事件记录 `docs/incident-2026-12-23-instrumentation-crash.md` 与恢复脚本 `tools/release/recover_after_instrumentation.ps1`（无设备时 exit 2 已验证）；README/tools README 已加禁止 instrumentation 警告。 | 物理断电/重新插拔 → 运行恢复脚本 -Apply 清理并核验 0.4.1/38 `2fae64a5…`、Kiosk、审计/配置/health/LED；回填最终状态；后续禁止在该设备跑 app instrumentation |
| **P1** | 真人语音与 TTS 听感 | **R108 号码前引导停顿**：`expandPhoneNumbers` 在 ASCII 字母/数字后的号码前补 `. `；原始句「We need 3 or 4 agents online, or call 13800138000.」→ small.en「…or call 138-001-38000.」（首组 138 正确；第二组漏一个 3；R107 为 13-00-13-8000）；带句号 `call. one three eight…` → 完整「138-0013-8000」；中文夹号码时 small.en 可识别数字 13800138000，中文部分 tiny 仅部分识别（混合语言 ASR 限制）。JVM 53/243。仍需人工听感/更大模型确认；仅一个号码模式声学验证。 | 人工听感确认整句与混合句；更大模型复测；其他号码模式声学抽检 |
| **P1** | 真人语音与 TTS 听感（R107 旧行） | **R107 长号码二次修复**：新增 `expandPhoneNumbers` 将 ≥7 位/前导零数字展开为英文逐位词组并用句号分组（3-4-4 等），先展开再分段；纯号码 `13800138000` 经生产 TTS→Whisper small.en **完整「1 3 8 0 0 1 3 8 0 0 0」**（修复前「balingling」）；整句「…call 13800138000.」→「…call 13-00-13-8000.」（仅首组漏一个 8）；JVM 53/242。仍需人工听感确认整句/其他号码模式；仅小模型筛选。 | 人工听感确认；更大模型复测；其他号码长度/中文夹杂号码的声学抽检 |
| **P1** | 真人语音与 TTS 听感（R106 旧行） | **R106 生产英文 OOV 实测**：临时生产路由探针（8 条）Whisper small.en 对 AI/hello/Agent WiFi/not AI content/F300/offline/45%/WiFi/email/3 or 4 agents 基本可辨；发现长号码 13800138000 被读成巨大基数（「13-duh-uh…」/「call 13.」）。已修 `PiperEnglishTokenizer` 长数字逐位+逗号分组（11 位 3-4-4），5 项 JVM 测试；真机复测 08 由乱读变为「…call 138.」（small.en）/「…1-3-8.」（base.en）：不再乱读、首组可辨，但后两组仍未被 Whisper 完整转写，**需人工听感/更大模型确认**；其他 OOV 仅单次小模型筛选。中文 TTS→ASR 仍 3/3（R100）。 | 人工听感确认长号码完整可懂度；必要时调整分组/语速或改用其他读法；更大模型复测；真人 WER |
| **P1** | 真人语音与 TTS 听感（旧行） | **R102 复核**：Whisper small.en 与 base.en/tiny 一致把生产英文句的 offline 听成 flying（品牌/句式可辨）；Matcha 原始英文探针 small.en 仍差（AI→Oh, you saw that.；Agent WiFi→거치 와와 等）。静态：Piper 前端 `english_lexicon.tsv` 已含 offline `ˈɔflaɪn`/ai/agent/wifi，tokenizer 正常查表 → 非缺词/拼读 bug，疑为 Piper lessac-low 声学音质或 Whisper 偏差；**需人工听感/更大模型确认**。生产英文仅测一句，AI/Agent WiFi/not AI content 未在生产路由下测。可复现脚本 `tools/release/whisper_tts_screen.py`。设备仍不可达（连续第 2 轮）。 | 设备恢复后清理并复核；人工听感确认 offline/AI 等 OOV；若确为 Piper 音质问题，考虑换声/升级英文引擎/词典补充；真人 WER | **R100 客观初测**（本机 Whisper base.en/tiny）：生产路由中文 TTS→生产 ASR **3/3 准确**；生产英文句品牌/句式可辨，但「offline」被两模型误听为 Flying/AirFline（需人工/更大模型确认）；原始 Matcha 英文 OOV 探针（AI、hello、Agent WiFi、not AI content、F300/offline）转写差（非生产 Piper 路由，但提示 Matcha 英文弱）。小模型局限存在，仍需真人听感/更大模型验收。**设备事故**：R100 第二次 app instrumentation 触发已知 ROM InstrumentationWatcher/system_server 崩溃，设备 04:36:27 后 ADB/USB 失联、>10min 未恢复；当前设备不可达，最终状态未核验，需物理断电/重新插拔；测试包 com.f300.aiptt.test 与测试 WAV 待恢复后清理；后续避免在该 ROM 运行 instrumentation。 | 设备恢复后清理测试包/WAV 并复核 app/审计/健康；TTS 听感用人工或更大模型确认 offline/AI 等 OOV，必要时修词典/替换英文声音；真人语音 WER | ASR 仅用声学回环（TTS 外放→麦克风，内容/准确率非真人）与一条 test_zh 基准；Piper/Matcha 真机听感/OOV 未人工验收；R82 仅测一条语音+一次声学 PTT | 组织真人安静/嘈杂环境 WER 与延迟测试；Piper/Matcha 听感与 OOV 词表抽检；保留测试音频/脚本 |
| **P1** | 无障碍（TalkBack/大字体 PIN） | **大字体 PIN 弹窗已验（R92）**：应用字体 `xlarge` 下退出 PIN 弹窗标题/三行说明/输入框/「取消」「确认退出」均在 480×800 屏内无截断（按钮 82×61、106×61）；Back 取消不改审计/guard；恢复原 config 后审计/guard 未变。设备仍无 TalkBack 包，未人工听读/未测候选卡 xlarge 与对比度。 | 安装 TalkBack 或人工逐页听读；补候选卡 xlarge 与对比度修复；错误/锁定/正确 PIN 流程已由 JVM+历史真机覆盖，本轮未重做以免改审计 |
| **P1** | 稳定性/热/长稳/CI/许可 | **R99 单次连续 75 轮（28 分 39 秒）**：PSS 44.4–52.6 MB 锯齿波动（峰值第40轮 52,591、末次 52,173，无单调上升）；温度 zone0 29.98→37.83°C（+7.85°C）、zone1 30.96→39.00°C（+8.04°C）；电池 100%/20.0°C；PID 全程稳定；`F300AsrPerf` 179 行（final=true 5），**0 FATAL/0 ANR/0 崩溃**；草稿累积 186 字后 63 次撤销清空；审计/配置/健康未变。累计 R95+R96+R97+R99 = 135 轮约 55 分钟。许可（R98）：Piper lessac 指向未复核 Blizzard 2013 条款（潜在商业 blocker）；ASR/标点/Matcha/Vocos 无随包许可文本；内部试点可带风险继续，公开/商业分发许可未通过。仍无 60 分钟长稳、OTA/审计事件风暴/重启/弱网混合、托管 CI。 | 法务复核模型条款/必要时替换英文声音；可选 60 分钟 soak；托管 CI | R95+R96+R97 累计 60 轮约 26.5 分钟，0 FATAL/0 ANR，PID 稳定；R97 PSS 平台期后回落。**许可（R98）**：`THIRD_PARTY_NOTICES.txt` 已按实际 INT8 资产更正并补 ORT MIT / kaldi-native-fbank Apache-2.0 文本；新增 `docs/model-license-review-0.4.1.md`：**Piper en_US-lessac-low 的 MODEL_CARD 指向 Blizzard 2013 lessac 数据许可（未复核，潜在商业 blocker）**；ASR/标点/Matcha/Vocos 无随包许可文本。**内部试点可带风险继续；公开/商业分发许可未通过。** 仍无单次连续 30–60 分钟长稳、OTA/审计事件风暴、重启/弱网混合、托管 CI。 | 法务复核 Piper lessac / 上游模型条款，必要时替换英文声音；单次 30–60 分钟 soak；托管 CI | R95 10 轮 + R96 20 轮 + **R97 30 轮（累计 60 轮约 26.5 分钟；R97 单独 30 轮约 11.5 分钟）**：0 FATAL/0 ANR/0 崩溃，PID 全程稳定；R97 PSS 45,700→峰值 52,357（第20轮）→49,911 KB（平台期后回落，非单调增长）；温度 zone0 30.76→36.26°C、zone1 31.76→37.39°C；电池 100%/20.0°C。许可：`THIRD_PARTY_NOTICES.txt` 已按实际 INT8 TTS 资产更正并补全模型 SHA-256、本地修改的 ORT(MIT)/kaldi-native-fbank(Apache-2.0) 说明，新增两份上游许可证文本；**模型再分发条款仍未独立确认**。仍无单次连续 30–60 分钟长稳、OTA/审计事件风暴、重启/弱网混合、托管 CI。 | 设计单次 30–60 分钟 soak（周期采 PSS/温度/电量、含 OTA/审计事件/重启）；建立托管 CI；推进模型许可/上游条款复核 | R95 10 轮（~5min）+ **R96 20 轮（~9.5min，累计 30 轮 ~15min）**：0 FATAL/0 ANR/0 崩溃，PID 全程稳定；R96 PSS 40,493→峰值 50,104（第12轮）→44,508（第14轮）→47,593 KB（非单调增长，GC/释放迹象）；温度 zone0 31.55→36.26°C、zone1 32.56→37.39°C；电池 100%/20.0°C；R96 逐轮草稿抓取失败、草稿累积后手动 6 次撤销清空，审计/配置未变。仍无 30–60 分钟长稳、OTA/审计事件风暴、重启/弱网混合、托管 CI、许可清单复核。 | 设计 30–60 分钟 soak（周期采 PSS/温度/电量、含 OTA/审计事件/重启），建立托管 CI 与 license/NOTICE 复核 | **R95 短时声学压力**：10 轮 TTS 试听→真实 F9 5s→离线 ASR→撤销（约 5 分钟），0 FATAL/0 ANR/0 崩溃，PID 稳定；温度 zone0 30.76→33.12°C、zone1 32.56→33.37°C；Native Heap 7035→12725 KB、Dalvik 1761→6476 KB、Java 2504→7328 KB（末次总 PSS 40,537 KB；未采基线总 PSS，需更长 soak 复核）；审计/配置未变。仍无 30–60 分钟长稳、OTA/审计事件风暴、重启/弱网混合、托管 CI、许可清单。 | 设计 30–60 分钟 soak（周期采 PSS/温度/电量、含 OTA/审计事件/重启），建立托管 CI 与 license/NOTICE | 无 30–60 分钟连续 PTT/TTS 热测与内存/温度曲线；无托管 CI（仅同机 clean clone）；第三方模型/库许可证清单未完成 | 设计 soak（连续 PTT/TTS/OTA/审计事件）记录温度/内存/PSS；建立托管 CI；整理 license/NOTICE |
| **P2** | ASR 最坏松手延迟 / QGEMM | 松手时仍在说话最坏约 2.5–4.7s（在途预览不可取消 + 全量解码）；DQMM/ARMv7 QGEMM 占 42.9%，尚未有更快的自研内核 | 在 `qgemm_bench` 基础上实验自定义/特化内核或图融合；用生产 sherpa A/B 验证；评估双 recognizer/可取消推理 |
| **P2** | A2UI 真实模型/发送/多轮 | 真实 DSH 会话与 A2UI 卡片已通，但真实大模型 DraftProposal/多轮边界/异常回复覆盖仍有限 | 补充真实模型长对话/异常/取消/重试回归 |
| **P2** | 其他 | Kiosk 4 位 PIN 熵有限、无应用内改 PIN UI、无递增惩罚；内置 frpc 监督整进程被杀；TTS filler 对比；扫码确认三态/超时；旧 VoiceUi 等 | 按产品优先级排期 |
| **P3** | 文档/证据本地化 | `verification/audit-2026-12-21/` 被 gitignore（仅本地）；干净克隆复用本机 `.toolchain`/密钥/Gradle 缓存，非托管 CI | 发布时归档证据包；逐步把关键证据/脚本纳入可复现流水线 |

## 5. 下一次发布（0.4.1 / 38）建议门槛

1. 版本号与 release notes/manifest 示例/文档一致；构建 + clean clone PASS；设备 37→38 真实 OTA（静默安装、自动重启、会话/草稿/审计/配置保留）。
2. 生产 HTTPS 更新源（Android 7 信任 CA 链）就绪；签名密钥轮换演练；至少一个失败/PENDING/回滚场景真机记录。
3. frp 证书校验落地并真机连通；审计链头外部锚定方案落地。
4. 真人语音 WER/延迟 + Piper/Matcha 听感/OOV 验收；TalkBack/大字体 PIN 验收；soak/热测报告。
5. 发布门禁：gate 43/43、bridge 22/22、JVM 全量、六项 SHA-256 归档；已知问题清单签字。

## 6. 本轮（Round 74/84）动作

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
