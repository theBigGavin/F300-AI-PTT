# 声谈 F300 0.4.1 / BUILD 38 发布说明（2026-12-22）

> 0.4.0 / BUILD 37 的完整历史见 `docs/release-notes-0.4.0.md`；生产就绪度评估与已知问题见 `docs/production-readiness-0.4.1.md`。本版本是 0.4.0 之后的第一次正式升级，也是首次在当前 OTA 代码上做 **37→38 真机 OTA** 的载体。

## 主要变更（相对 0.4.0 / 37）

- **ASR 实时性优化（R79）**：离线 Paraformer 预览调度改为需求驱动（300ms 首解、180ms 新音频增长、16ms yield；去掉 `max(1600ms, 上次解码耗时)` 空闲）；每次预览/修订即时刷新覆盖层并从采集前草稿快照重放暂定草稿（短/改写假设替换旧文字，不进撤销栈）；松手时若最新预览之后的尾段为静音（能量门控 ≤6s）则复用预览文本仅跑标点（实测松手→草稿 0.25–1.45s，旧 4.97s）；尾段仍有持续语音则回退全量解码。首字 2.97s→约 0.66–1.44s；`AsrPreviewPacingTest` 3 项 + `AsrFinalReuseTest` 6 项。
- **Kiosk 审计设备绑定 HMAC + 应用内完整性校验（R80）**：链式行增加 `|mac=HMAC-SHA256(Keystore 不可导出密钥, f300-kiosk-audit-v1|seq|chain)`；链头 `mac`/`macFromSeq`；`verify` 常量时间校验并拒绝缺失/降级/链头不一致；设置页新增「审计完整性」绿色/红色状态行。真机验证 root 重算整链/剥离 MAC 均被检测；离线 `verify_kiosk_audit.py` 支持 MAC 结构与 `--require-mac`（离线无密钥不能验 HMAC）。
- **ARMv7 NEON LayerNorm/RMSNorm（R82）**：ORT 1.28.2 源码补丁新增 `onnxruntime/core/mlas/lib/layernorm.cpp` ARMv7 NEON 实现（补丁 11 文件 / 46,792 B）；生产 `libonnxruntime.so` 重建为 `0cc155f9…`；per-op LayerNorm 118.2→61.4 ms/run（−48%），生产 sherpa 受控 A/B 中位 1816.5→1760 ms（约 −3%），识别文本不变。
- **OTA 健壮性（R73/74/75/78）**：非回环 HTTP 更新地址在联网前给出中文 HTTPS 提示；网络错误中文化（连接拒绝/DNS/超时/TLS/HTTP 非 2xx）；下载失败后主按钮「重新检查」可原地恢复；真实公网 HTTPS 签名清单/下载校验/HTTP 500 已真机验证；明确 Android 7 不信任 Let's Encrypt YE2 链，生产 HTTPS 更新源须使用设备信任的 CA 链（Amazon/DigiCert/SSL.com 等，见 `docs/ota-deployment.md` §8）。
- **原生调研/工具（R81/R83）**：新增 `tools/native/asr_{fbank_dump,stage_profiler,sherpa_runner}.*`、`tools/native/mlas/{layernorm_bench,qgemm_bench}.cpp` 与真机 per-op 画像；逐元素/Where NEON 快速路径经受控 A/B 证明无收益，已回退（不进入本版本）。
- **OTA 失败分支修复（R86）**：真机演练发现，Device Owner 静默安装因签名不符拒绝更新包时，旧逻辑回退到系统安装器并显示误导性的「系统安装未完成 / 厂商白名单」；现改为直接提示「更新包无法安装 / 已拒绝安装：更新包签名与当前应用不一致…」并提供「重新检查」，不再回退。新增 `UpdateStartFailureTest` 2 项；49 suites / 220 tests。
- **签名备用更新源（mirrors）与下载回退（R87）**：清单新增可选 `mirrors` 数组（1–8 个 HTTPS/回环 URL，解析相对清单地址、去重/去主源）；非空时以 `mirrors` 标记行追加到 v1 canonical payload，全部备用 URL 由离线发布密钥签名绑定，旧清单（无 mirrors/空数组）保持原 v1 签名不变。`AppUpdater` 按「主源→备用源」顺序下载；连接失败/超时/TLS/HTTP 非 2xx/大小或 SHA-256 不符/包名或版本不符均丢弃半成品并尝试下一源；全部失败提示「已尝试 N 个更新源」。`sign_update_manifest.py` 支持 mirrors；示例清单含占位主源+备用源并已重新签名。新增 2 项 JVM 测试（**52 suites / 233 tests**）。真机回环演练：主源 18081 关闭、备用源 18080 成功下载 300 MB v39 包，服务器日志见 GET，随后被安装前校验拒绝并显示「更新包不是声谈安装包（已尝试 2 个更新源）」。**未实际接 GitHub**（本轮 GitHub HTTPS 不可达）；真实 HTTPS/GitHub Release 镜像仍需真机验证。
- **断点续传（Range）与空间预检（R88）**：下载前检查可用空间（APK 大小 + 8 MB 余量），不足时中文提示不发起下载；`.part` 半成品与 `.part.meta`（按 `sha256:size` 绑定清单，换版本自动丢弃）配合 HTTP `Range: bytes=<已下载>-` 续传：仅当 206 的 `Content-Range` 与签名大小/偏移严格匹配时追加并先对已有字节重建 SHA-256；服务器忽略 Range 返回 200 或范围不符则从零重下；中途断开保留半成品并**同源重试一次**（随后可切 mirrors 并继续续传）；校验失败/包不符的完整文件丢弃不续传；416 重置。新增 `UpdateDownloadPlanTest` 4 项（JVM **52 suites / 233 tests**）。真机回环演练：自定义服务器首次 200 发送 8,388,608 字节后断连 → 1 秒后 App 发 `Range: bytes=8388608-` 收到 206 续传剩余 291,714,043 字节 → 完整下载通过大小/SHA-256 后被安装前校验拒绝（「更新包不是声谈安装包」），设备保持 38/0.4.1。**真实 GitHub/HTTPS CDN 的 Range 行为仍待真机实测**。
- **审计链头外部锚定显示（R89）**：设置页审计完整性行在正常时追加短链头指纹（如 `链头 f28c1d7d…3b35ba`，8+6 hex），操作员可抄录到工单/保管日志/管理端做外部锚定；无障碍 contentDescription 暴露完整 64-hex 链头与 `MAC 起始序号 3` 供精确比对。异常结果不显示链头；无链头/仅哈希链保持原提示。新增 `KioskAuditAnchor.kt` + `KioskAuditAnchorTest` 3 项（JVM **52 suites / 233 tests**）。真机验证：设置页显示「审计完整性：正常 · 4 条链式记录，2 条设备 MAC 校验通过 · 链头 f28c1d7d…3b35ba」，与 `kiosk_audit.chain` 的 head/macFromSeq 一致；审计文件 43 行/3056B + 189B 链未改动。自动上报/与 OTA 对账的外部锚定仍为后续。
- **弱网组合演练（R90，纯验证）**：主源 18081 发送 8,388,608 B 后断连 → 同源 Range 重试返回 503 → 自动切备用源 18080 并 `Range: bytes=8388608-` 收到 206 续传剩余 291,714,043 B → 完整下载通过大小/SHA-256 后（临时 minSdk 29 目标）被安装前校验拒绝，UI「更新包不是声谈安装包（已尝试 2 个更新源）」；设备保持 38/0.4.1。验证了「断连同源重试→镜像回退→镜像续传」组合；真实 GitHub/HTTPS CDN 仍待实测。
- **真实 PackageInstaller 失败与持久化提示（R91）**：用临时 release 签名 v39 `0.4.2-ota-missinglib`（声明不存在的必需 `uses-library`，非交付）触发真机静默安装失败：`02:03:21 silent session created id=1460809233` → `02:03:45 committed` → 系统重启 HOME → `02:03:57 session result status=7 phase=FAILED message=INSTALL_FAILED_MISSING_SHARED_LIBRARY...`，`UpdateInstallReceiver` 写入结果 prefs，设备保持 38/0.4.1。**发现并修复**：失败安装会重启应用 HOME，原 Settings 轮询随进程销毁，重开设置页看不到已持久化的失败结果；新增 `UpdateInstallNotice.forPersisted` + `TeSettingsActivity.showPersistedInstallNoticeIfAny()`，重开设置页一次性显示「后台安装未完成 / 更新包与当前系统不兼容：INSTALL_FAILED_MISSING_SHARED_LIBRARY… / 重新检查」，显示后清空 prefs 不重复；`pollSilentInstall` 消费后也清空。新增 `UpdateInstallNoticeTest` 4 项（JVM **52 suites / 233 tests**）。真机用上一步真实遗留的 status=7 记录验证：重开设置页显示完整失败提示与审计绿色链头，prefs 变为 `<map />`。
- **大字体退出 PIN 弹窗验证（R92，纯验证）**：应用字体 `xlarge` 下设置页「退出 Kiosk」弹窗：标题/三行说明/输入框/「取消」「确认退出」全部位于 480×800 屏幕内无截断（按钮 82×61、106×61，底部约 554）；Back 取消不产生审计事件、不改 `kiosk_guard.xml`；恢复原 config 后审计 43 行/3056B + 189B 链与 guard 未变。TalkBack 仍因设备无包未测。
- **取消/重启后续传演练（R93，纯验证）**：限速下载至 104,988,672 B → 点「取消下载」→ 强停应用 → 重启后重新检查/下载 → 服务器日志 `GET Range=bytes=104988672- -> 206 ... (195,113,979 bytes)` → 续传完成通过大小/SHA-256 后被安装前校验拒绝（「更新包不是声谈安装包」）；证明 `.part`/`.part.meta` 跨进程持久化与重启后 Range 续传。另尝试真实 GitHub Release 传输验证，但主机访问 GitHub 不稳定（下载中断/后续 TLS 失败），未完成、不作结论。
- **GitHub Release 直连真机尝试（R94，纯验证，阴性）**：临时签名清单 v39 `0.4.2-github-transport`，`apkUrl` 直指公开 GitHub Release 资产 `cli/cli v2.62.0` 的 `gh_2.62.0_checksums.txt`（1856 B，sha `89dc6f52…`；主机可 HTTP 200 获取）。设备设置页发现该版本；两次点下载均在约 30s/23s 后失败：UI「更新下载未完成 / 网络超时，请检查 WiFi 后重试」，updates 目录为空，设备保持 38/0.4.1；未进入 SHA/归档校验。证明**当前设备 Wi-Fi 直连 GitHub 连 1.8 KB 资产都超时**，不适合作为直连/唯一生产更新路径；自有 HTTPS/CDN + 签名 mirrors 仍为推荐方案。
- **短时声学压力/稳定性演练（R95，纯验证）**：10 轮连续「设置页试听 TTS → 真实麦克风 F9 按住 5s → 离线 ASR 草稿 → 撤销」，每轮约 27–28s、共约 5 分钟；ASR 日志 187 行（final=true 5、预览 decode 61、partialUi 45），**0 FATAL / 0 E AndroidRuntime / 0 ANR / 0 F300Ota**；进程 PID 稳定（main 15600/asr 15619/tts 15631/frpc 15663）。温度 zone0 30.76→33.12°C、zone1 32.56→33.37°C，电池 20.0°C/100%；Native Heap 7035→12725 KB、Dalvik 1761→6476 KB、Java 2504→7328 KB（末次总 PSS 40,537 KB；未采基线总 PSS，堆增长可能含 JIT/缓存，需更长 soak 复核）。审计 43 行/3056B + 189B 链未动、config 原样、/health ok、Kiosk LOCKED、主界面恢复空草稿与撤销提示。
- **文档**：`docs/asr-native-optimization-2026-12-22.md`、`docs/production-readiness-0.4.1.md`、`docs/ota-deployment.md` §8、README 更新。

## 兼容性与升级

- 包名 `com.f300.aiptt`，`versionCode 38`，`versionName 0.4.1`；release 签名证书不变（SHA-256 `238906f6273af1e90763fdc1e87a3be6811b5289d4e6c08b1f8b136319c252ed`）。
- 支持 Android 7.1（API 24）F300/DOSMONO T2；Device Owner Kiosk 环境可由内置 OTA 静默升级（37→38 已真机验证）；非 Device Owner 的 standalone/release 仍受 OEM 安装白名单限制（见 `docs/ota-deployment.md`）。
- 升级保留应用数据（会话、草稿、config、agents、审计日志/链头、Keystore 密钥）；不可降级（versionCode 38 > 37；非调试包不可回退）。
- 旧 `0.4.0` 的 release notes、证据与 dist 目录保留作历史归档。

## 构建与产物

- 构建（R89 最终重建，含 R86 拒绝提示修复 + R87 mirrors + R88 Range 续传/空间预检 + R89 审计链头显示）：`build_release.ps1` 2m7s，JVM 52 suites/233 tests、bridge 22/22、release gate 43/43；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks` 59s 归一 debug `f77a71c9…`（447,729,489 B）、debugTest `756242b0…`；刷新 3s、gate 43/43。历史：R88 构建 2m7s（50/226）、R87 2m8s（49/222）、R86 3m12s（49/220）、R85 首次 3m26s（48/218）。干净克隆：R85 `aafdd6e`（旧 38 `eb1e203d…`）6/6、R86 `a110736`（`cede6831…`）6/6、R87 `9fffd6f`（`0d94630b…`）6/6、R88 `e809a1f`（`ad1fdf1d…`）6/6；R89 `297fcf3`（`686b2fee…`）6/6；**R91 最终构建（HEAD `542b1f1`，mainDirty=False）首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 4m43s、bridge 22/22、gate 43/43（0.4.1/38）、compared=6 mismatches=0、elapsed 312.9s、exit 0；克隆内 JVM 52 suites/233 tests 通过；六项最终 APK 逐字节一致（kiosk `2fae64a5…`、standalone `ecd2431a…`、release `146e4bc0…`、debug `f77a71c9…`、debugTest `756242b0…`、releaseTest `95a24a98…`）。**R89 最终构建（HEAD `297fcf3`，mainDirty=False）首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 4m38s、bridge 22/22、gate 43/43（0.4.1/38）、compared=6 mismatches=0、elapsed 307.8s、exit 0；六项最终 APK 逐字节一致（kiosk `2fae64a5…`、standalone `ecd2431a…`、release `146e4bc0…`、debug `f77a71c9…`、debugTest `756242b0…`、releaseTest `95a24a98…`）；克隆内 JVM 52 suites/233 tests 通过。
- 产物（`dist/F300-ShengTan-0.4.1/`，SHA-256 以 `SHA256SUMS.txt` 为准）：

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `F300-ShengTan-0.4.1-kiosk.apk` | 283.50 MB（297,268,231 B） | `2fae64a50e0298312327fae6dbde0b45b5bf4efccf3bd5306bd3334795b2cb5d` |
| `F300-ShengTan-0.4.1-standalone.apk` | 283.50 MB（297,268,211 B） | `ecd2431a46c02b8c8f9036b8907abfd6b0705dea8df3c2f7c6f4092eaebe2af7` |
| `F300-ShengTan-0.4.1-release.apk` | 283.50 MB（297,268,211 B） | `146e4bc027a6708bd9d82d8b2e9c7cb5689da71a0fe1ffc6674ab53418d2b100` |
| `F300-ShengTan-0.4.1-debug.apk` | 426.99 MB（447,729,489 B） | `f77a71c9264005405bc4935cf18d309b65b59251658ffd732986f1d9edbabfae` |
| `F300-ShengTan-0.4.1-debug-androidTest.apk` | 0.78 MB（820,243 B） | `756242b00dbd99fe38c4efedf809b4f99ad59c3044f0a33a99b265fcc269001b` |
| `F300-ShengTan-0.4.1-release-androidTest.apk` | 0.79 MB（826,819 B） | `95a24a988e7344110c64671a2dd744d198b7cedb5e3d227e1ca6530514829c0e` |

## 验证摘要（详见 `docs/production-readiness-0.4.1.md`）

- JVM 全量测试、bridge 22/22、release gate 43/43、干净克隆 6/6 逐字节一致。
- 真机：**37→38 OTA 真实成功**（在旧 38 构建 `eb1e203d…` 上验证：回环 HTTP+adb reverse，清单验签→发现 v0.4.1/38→下载/校验→Device Owner 静默会话 `id=166403558`，`silent session created` 23:36:49 → `committed` 23:37:13 → 系统换包/自动拉起，82s 内 `versionCode=38/0.4.1`，`lastUpdateTime=2026-12-22 23:37:24`，`firstInstallTime` 仍 `2026-12-21 16:46:50` 原位升级；无 `PackageInstallerActivity`/`hyst` 白名单拦截）。**最终构建 `2fae64a5…`** 仅增加 R86 拒绝提示修复与测试，通过 `adb install -r` 覆盖旧 38（`lastUpdateTime=2026-12-23 00:04:58`，数据/审计/Keystore 保留），未再走一遍 37→38 OTA。升级后自动启动：main 3724+asr 3745+tts 3751+frpc 3809、MainActivity resumed t190、Kiosk LOCKED、Device Owner 保留；会话/草稿/`agents.xml`/`conversation.xml`/审计 43 行 3056B + 189B 链/Keystore 三个密钥全部保留；设置页 `v0.4.1 / BUILD 38` + 审计绿色；visitor `/health` ok/v1.2.0、LED 绿色待机。还原原 config 并重启后：main 4074+asr 4108+tts 4113+frpc 4146、resumed t191、LOCKED、`/health` ok、草稿空、3 轮 A2UI 对话+17:34、boot 221、时钟 23:39:45。
- 已知未关闭项：OTA 失败/PENDING/超时/回滚场景、生产 HTTPS 更新源/密钥轮换、frp 服务器证书校验、审计外部锚定、真人语音 WER/Piper 听感、TalkBack/大字体 PIN、长稳/热测/托管 CI/许可等（P0–P3 见 readiness 文档）。
