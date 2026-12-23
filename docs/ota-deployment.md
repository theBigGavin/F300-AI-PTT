# OTA 更新部署与设备端安装手册（0.4.1 / build 38 起；历史 0.4.0/37）

本文覆盖 F300 声谈的签名更新清单、更新源、设备端安装链路、升级/降级约束，以及 2026-12-22 在 DOSMONO T2（HYST）测试机上的两阶段结果：**系统安装器 Activity 被厂商白名单拦截（Round 38/39）**，以及 **Device Owner 静默会话安装绕过该 Activity 并完成真实在线升级（Round 58）**。应用侧实现见 `AppUpdater.kt`、`UpdateSigning.kt`、`DeviceOwnerInstaller.kt`、`UpdateInstallReceiver.kt`、`UpdateInstallResult.kt`、`UpdateInstallResultStore.kt`、`TeSettingsActivity.kt`、`OtaInstallGuidance.kt`、`tools/release/sign_update_manifest.py`。

## 1. 版本号规则（重要）

- 当前官方版本：**versionName `0.4.1` / versionCode `38`**（Round 85 起；此前官方为 0.4.0/37）。
- 任何更新清单的 `versionCode` 必须 **大于设备当前已安装的 versionCode**；否则应用显示“已是最新版本”，不会下载。
- 厂商 PackageManager 对非调试包**拒绝降级**（`INSTALL_FAILED_VERSION_DOWNGRADE`）。因此：
  - 一旦在设备上安装了更高 versionCode 的测试/预发布包，就必须用更高版本号发布正式包，不能回退到旧号；
  - Round 38 的 `0.4.1-test / 33` 不交付，仅用于验证；官方重建升为 34；
  - Round 58 在测试机依次安装了 `0.4.1-ota-base / 35` 与 `0.4.2-ota-target / 36` 两个临时测试包，因此官方重建升为 **37**；35/36 不交付；
  - Round 85 在测试机由官方 37 **真实 OTA 到 0.4.1/38**（回环 HTTP+adb reverse，Device Owner 静默安装成功、自动重启、数据保留）；官方版本升为 **38**。
  - 仓库内 `deploy/update/update-manifest-0.4.1.example.json` 是 0.4.1/38 的签名格式示例（占位主机 `updates.example.invalid`，**不可用于真实更新**）；`verification/audit-2026-12-21/round85-ota-signed-update-manifest.json` 是本次回环 OTA 清单（相对 `apkUrl`，仅测试机回环使用），也不可用于生产。
- 卸载重装会删除应用 Keystore 的 vault 加密密钥、Device Owner/Kiosk 授权与用户数据；不要用卸载解决版本回退。

## 2. 构建更新包与签名清单

1. 从要发布的提交构建官方 APK（`tools/release/build_release.ps1` 会更新 dist 与 `SHA256SUMS.txt`），并核对门禁 `PASS 43/43`。
2. 在离线环境用维护者工具签名清单：
   ```powershell
   python tools\release\sign_update_manifest.py --manifest unsigned.json --key <offline-release-private-key.pem> `
     --out update-manifest.json --public-key C:\path\release-pub.pem
   ```
   `signature` = base64(RSA PKCS#1 v1.5 / SHA-256 of canonical payload)，应用内置发布公钥验签。清单字段：`versionCode`、`versionName`、`apkUrl`（HTTPS 或相对清单 URL 的路径）、`sha256`（64 hex）、`size`（字节）、`notes`（≤300 字符）、`signature`。
3. 更新签名密钥与 APK 签名密钥同属发布 keystore（`CN=F300 ShengTan Release`，证书 SHA-256 `238906f6…c252ed`，即 `UpdateSigning.RELEASE_PUBLIC_KEY_PEM` 的 RSA 公钥）。私钥平时只应离线保存；Round 58 测试时从发布 keystore 临时导出到 `.cache`，签名后已立即删除 PEM。不要把私钥、keystore 密码写入命令历史/日志或提交。
4. 示例（仅格式）见 `deploy/update/update-manifest-0.4.1.example.json`；其 `apkUrl` 为占位域名，不是可用更新源。

## 3. 更新源与设备配置

- 生产：把 `update-manifest.json` 与对应 APK 放在 **HTTPS** 静态源（应用拒绝非回环 HTTP，并要求清单与 `apkUrl` 均为 HTTPS 或回环 HTTP）。建议清单短缓存、APK 长期缓存；`sha256`/`size` 与文件严格一致。
- 设备：在私有 `config.json` 配置 `"updateUrl": "https://<host>/<path>/update-manifest.json"`（0600，UTF-8 无 BOM；备份/恢复注意见 `docs/kiosk-pin-recovery.md` 第 6 节），应用每次检查更新时重新读取配置。
- 环回测试：主机 `python -m http.server 18080 --bind 127.0.0.1 --directory <www>` + `adb reverse tcp:18080 tcp:18080`，`updateUrl` 可为 `http://127.0.0.1:18080/update-manifest.json`（`UpdateSigning.isSecureHttpUrl` 仅对回环放行 HTTP）。测试完停止服务、移除 reverse、还原配置、清理设备 `/sdcard/Android/data/com.f300.aiptt/files/updates`。
- 下载缓存：`/sdcard/Android/data/com.f300.aiptt/files/updates/update.apk`（先写 `.part`，校验通过后替换）；应用已做大小上限/精确大小/SHA-256/包名/versionCode 校验；目前无断点续传、空间预检、差分更新。Round 58 实测 283.5 MB 包经 adb reverse 约 29 s 完成下载。

## 4. 设备端安装链路

流程：检查更新（验签清单）→ 发现新版本 → 下载 → 校验大小、SHA-256、包名、versionCode → 安装。安装分两条路径：

### 4.1 Device Owner 静默会话安装（Kiosk / DO 构建，Round 58 新增并真机验证）

- 当 `DeviceOwnerInstaller.isDeviceOwner(context)` 为 true（测试机为 `com.f300.aiptt/.KioskDeviceAdminReceiver`）时，`TeSettingsActivity.openSystemInstaller()` 先走静默路径：
  1. 清除旧的安装结果缓存（`UpdateInstallResultStore.clear`，必须在 commit 之前，避免竞态覆盖快速返回的结果）；
  2. `DeviceOwnerInstaller.start()` 再校验更新 APK 的签名与当前已安装应用一致；创建 `PackageInstaller.SessionParams(MODE_FULL_INSTALL)`（`setAppPackageName`/`setSize`），`openSession` → `openWrite` 写入 APK → `fsync` → `commit(PendingIntent → UpdateInstallReceiver)`；失败时 `abandonSession`；
  3. UI 显示「正在后台安装更新…」/按钮「正在安装…」禁用，每 650 ms 轮询结果，90 s 超时；
  4. 成功：系统替换包并自动启动 HOME `MainActivity`（实测 t120、Kiosk `LOCKED`、服务/frpc 自动恢复）；失败：显示「后台安装未完成」+ 原因 +「再次尝试」；`PENDING_USER_ACTION`：回退到系统安装界面；无法启动 session：同样回退到系统安装界面并沿用原有提示。
- **Android 7.0（API 24）说明**：实测 `SessionParams` 没有公开的 `setRequiresUserAction(boolean)`/`setRequireUserAction(int)` 方法（反射均找不到），使用默认参数以 Device Owner 身份 commit 即可被系统静默处理；更高 Android 版本可能需要对应 API（API 35 公共 `setRequireUserAction(USER_ACTION_NOT_REQUIRED)`），如返回待用户确认则走回退。
- **Round 58 真机 E2E**（`verification/audit-2026-12-21/round58-ota-silent-install.json`）：base `0.4.1-ota-base/35` → target `0.4.2-ota-target/36`，回环 HTTP + adb reverse。
  - 设置 → 软件更新 → 重新检查：`发现新版本 v0.4.2-ota-target`（版本代码 36，283.5 MB）；点「下载并安装」；
  - 下载约 29 s 后：`F300Ota: silent session created id=1349547134 apkBytes=297219031 target=0.4.2-ota-target/36 deviceOwner=true`；UI 显示「正在后台安装更新… / 正在安装…」；
  - `10:16:04.404 silent session committed`；约 84.8 s 时 `dumpsys package` 已为 `versionCode=36 / versionName=0.4.2-ota-target / lastUpdateTime=2026-12-22 10:16:13`；
  - **没有** `PackageInstallerActivity` 启动，**没有** `hyst app not in white list` 日志；包由系统直接替换；
  - 新版本进程自动拉起：主进程 14634 + asr 14654 + tts 14665 + 内置 frpc 14696；MainActivity resumed（t120）、Kiosk `LOCKED`、Device Owner 仍为 `KioskDeviceAdminReceiver`、visitor `/health` ok/v1.2.0；
  - `firstInstallTime` 保持 `2026-12-21 16:46:50`（原位升级）；config（测试用 updateUrl 已还原）、kiosk_audit 2,241 B、agents.xml 809 B、conversation.xml 11,660 B、kiosk_guard.xml `<map />`、Keystore vault 与 DO 全部保留；
  - 成功结果广播与换包清理存在竞态：logcat 显示系统为 `UpdateInstallReceiver` 启动进程后立即因 pkg removed 强制停止，`receivers:(0)`，结果 prefs 仍为 `<map />`；成功路径不依赖该广播（系统自动重启 HOME）。失败/待确认时包不会被替换，接收器保持存活写入结果；该分支目前由纯映射单测与代码审查覆盖，未在真机故障 session 上端到端演练。

### 4.2 系统安装器 ACTION_VIEW 回退（非 Device Owner 构建 / 静默不可用）

- 非 DO（`standalone`/`release` 普通安装）或静默启动失败时，仍通过 `UpdateFileProvider`（`<package>.updates/update.apk`，只读、非导出、临时 URI 授权）以 `ACTION_VIEW` 交给系统安装器；Kiosk 模式会短暂允许系统安装器显示；返回后用 `OtaInstallGuidance` 显示“系统安装未完成”及原因。
- **DOSMONO T2（HYST）白名单阻断（Round 38/39 实测，对非 DO 路径仍成立）**：系统 `com.android.packageinstaller/.PackageInstallerActivity` 约 30 s 后 logcat 输出 `W PackageInstaller: hyst app not in white list,not allow install!!!!!!` 并退出。系统资源 `array/hyst_allow_install_apps` 仅 `com.dosmono.moui`、`com.dosmono.upgrade`、`com.ucloudlink.uservice`，`bool/hyst_install_app_white_list_enable=true`。非 DO 目标仍需 OEM 把 `com.f300.aiptt` 加入白名单、关闭白名单或提供受支持升级通道。

### 4.3 测试机 Device Owner 探针（Round 58，临时）

- 为确认“静默 session 是否绕过白名单”，临时构建 release 签名的 instrumentation 探针，以 Device Owner 身份安装最小测试包 `com.f300.aiptt.otaprobe`（带 `classes.dex`，release 签名）。
- 首次探针因 APK 无 code 返回 `status=4 INSTALL_FAILED_INVALID_APK code is missing`（未出现白名单拦截、未开安装界面）；补 `classes.dex` 后第二次探针：`status=0 INSTALL_SUCCEEDED`，`firstInstallTime=2026-12-22 10:04:13`，无 `PackageInstallerActivity`/白名单日志。探针包与测试 APK 已卸载，未进入交付。
- **ROM 已知问题**：两次 instrumentation 运行结束时触发 DOSMONO Android 7 `InstrumentationWatcher` 空指针（dropbox `system_server_crash`，`InstrumentationInfo.targetPackage on a null object reference`），导致 system_server 软重启（`boot_count` 216→218），应用/Kiosk 每次自动恢复；这是测试 ROM 的 instrumentation 缺陷，与 PackageInstaller 会话无关。后续避免在该 ROM 上常规跑 instrumentation。

## 5. 升级验证记录与数据保留

- Round 38：`adb install -r` 安装 `0.4.1-test/33` 覆盖官方 32 → Success；数据/Kiosk/DO 保留；随后 `adb install -r` 官方 `0.4.0/34` 覆盖 33 → Success（完成后升 34）。
- Round 58：`adb install -r` 安装 `0.4.1-ota-base/35` 覆盖官方 34 → Success（10:11:22，数据保留）；设置页在线升级到 `0.4.2-ota-target/36` → **Device Owner 静默安装成功**（10:16:13，自动重启/Kiosk/数据/DO 保留）；`adb install -r` 安装最终官方 `0.4.0/37` 覆盖测试 36 → Success（10:25:57，数据保留，拉回 SHA-256 `b748fcf4…` 与 dist 一致）。
- **Round 85（0.4.1/38 正式发布）**：设备官方 0.4.0/37 → 临时 config `updateUrl=http://127.0.0.1:18080/update-manifest.json`（回环 HTTP + `adb reverse tcp:18080 tcp:18080`）→ 设置页检查发现「新版本 v0.4.1 / 版本代码 38 / 283.5 MB」→ 下载并安装：23:36:49 `silent session created id=166403558 apkBytes=297268231 target=0.4.1/38 deviceOwner=true` → 23:37:13 `silent session committed` → 23:37:24 系统换包/自动拉起，**82s 内 `versionCode=38 / versionName 0.4.1`**，`lastUpdateTime=2026-12-22 23:37:24`，`firstInstallTime=2026-12-21 16:46:50` 不变；无 `PackageInstallerActivity`/`hyst` 白名单。升级后 main 3724+asr 3745+tts 3751+frpc 3809、resumed t190、Kiosk LOCKED、DO 保留、`/health` ok/v1.2.0、LED 绿色；会话/草稿/`agents.xml`/`conversation.xml`/审计 43 行 3056B+189B 链/Keystore 三密钥全部保留；设置页 `v0.4.1 / BUILD 38` + 审计绿色。还原原 config（47B）并重启后最终态：main 4074+asr 4108+tts 4113+frpc 4146、resumed t191、LOCKED、`/health` ok、草稿空、3 轮 A2UI 对话+17:34、boot 221、时钟 23:39:45；updates 缓存 0 文件、HTTP 服务停止、adb reverse 移除、临时私钥删除。证据 `round85-ota-*`、`round85-settings-audit-38.*`、`round85-final-main.*`。 干净克隆 HEAD `aafdd6e` 首次 **CLEAN-CLONE PASS 6/6**（4m37s、gate 43/43、elapsed 306.5s、exit 0），六项 0.4.1 APK 与 dist 逐字节一致。
- **Round 86（0.4.1/38 失败分支演练与修复）**：① 临时 release 签名 `0.4.2-ota-fail/39`（minSdk 29，非交付）→ 设备发现 v0.4.2-ota-fail/39（286.2 MB）→ 下载后**安装前**被校验拒绝：「更新下载未完成 / 更新包不是声谈安装包」+「重新检查」，设备保持 38，未尝试安装；② 临时 debug 签名 `0.4.2-ota-badsig/39`（非交付）→ 发现/下载成功 → `F300Ota: silent install refused: update APK signer does not match installed app` → 设备保持 38。**修复前** UI 误回退系统安装器，显示「系统安装未完成」+ DOSMONO 白名单指引；**修复后**（`TeSettingsActivity.openSystemInstaller` 在 DO 拒绝时不再回退；新增 `UpdateStartFailure`）UI 显示「更新包无法安装 / 已拒绝安装：更新包签名与当前应用不一致。请从官方更新源重新检查更新，或联系管理员确认更新包签名与来源。」+「重新检查」，点击可重新检查。最终 0.4.1/38 构建 `2fae64a5…` 已 `adb install -r` 覆盖旧 38（`lastUpdateTime=2026-12-23 00:04:58`，数据/审计/Keystore 保留）。仍未演练：真实 PackageInstaller commit 失败（能通过应用校验的包）、PENDING_USER_ACTION、90s 超时、断电/回滚。证据 `round86-*`。最终构建 HEAD `a110736` 干净克隆首次 **CLEAN-CLONE PASS 6/6**（4m42s、gate 43/43、elapsed 312.1s、exit 0），六项最终 APK 与 dist 逐字节一致。
- **Round 87（签名备用更新源 mirrors）**：清单新增可选 `mirrors`（1–8 个 HTTPS/回环 URL，相对清单解析；非空时在 v1 canonical payload 追加 `mirrors` 行并逐个绑定，旧清单/空数组保持原 v1）。`AppUpdater` 按主源→备用源顺序尝试，任一失败（连接/超时/TLS/HTTP 非 2xx/大小/SHA/包名/版本）丢弃半成品并切下一源；全部失败显示「…（已尝试 N 个更新源）」。示例清单 `deploy/update/update-manifest-0.4.1.example.json` 已含占位主源+备用源并签名。真机回环演练：主源 18081 关闭、备用源 18080 成功下载 300 MB v39 测试包（服务器日志 GET），随后被安装前校验拒绝并显示「更新包不是声谈安装包（已尝试 2 个更新源）」。**未实测 GitHub Release/真实 HTTPS 镜像**（本轮 GitHub 不可达；真机需验证证书链/302/速度；无断点续传，切源从头下载）。证据 `round87-*`。最终构建 HEAD `9fffd6f` 干净克隆首次 **CLEAN-CLONE PASS 6/6**（4m38s、gate 43/43、elapsed 307.3s、exit 0），六项最终 APK 逐字节一致。
- **Round 88（Range 断点续传 + 空间预检）**：下载前检查可用空间（APK+8 MB 余量）；`.part` + `.part.meta`（`sha256:size`）配合 `Range: bytes=<existing>-`：仅 206 且 `Content-Range` 与签名大小/偏移严格匹配时追加并先对已有字节重建 SHA-256；200/范围不符从零；中途断连同源重试一次，可切 mirrors 继续续传；校验/包不符的完整文件丢弃；416 重置。新增 `UpdateDownloadPlanTest` 4 项（JVM 52/233）。真机回环演练：自定义服务器首次 200 发送 8,388,608 B 后断连（01:03:45）→ 01:03:46 App `Range: bytes=8388608-` → 206 续传 291,714,043 B → 完整下载通过大小/SHA-256 后被安装前校验拒绝（「更新包不是声谈安装包」），设备保持 38/0.4.1。**真实 GitHub/CDN 的 Range/证书链/302/速度待真机实测**；未在真实满盘/弱网下演练。证据 `round88-*`。 最终构建 HEAD `e809a1f` 干净克隆首次 **CLEAN-CLONE PASS 6/6**（4m41s、gate 43/43、elapsed 310.5s、exit 0），六项最终 APK 逐字节一致。
- **R100（TTS 客观听感/OOV 初测 + 设备事故，纯验证）**：用现有 instrumentation 生成 WAV 后本机 Whisper 转写：生产路由中文 3 句→生产 ASR **3/3 准确**；生产英文 quality-en_hello（Hello, welcome to ShengTan. This is an offline English test.）→ base.en「Hello, welcome to SHENGTAN, this is our Flying English Test.」、tiny「Hello, welcome to S-H-E-N-G-T-A-N. This is AirFline English Test.」——品牌/句式可辨、offline 误听为 Flying/AirFline；原始 Matcha 英文探针（AI/hello/Agent WiFi/not AI content/F300-offline）转写差（非生产 Piper 路由）。**事故**：第二次 instrumentation（TtsQuality）结束后触发已知 DOSMONO InstrumentationWatcher/system_server 崩溃，04:36:27 后设备从 ADB/USB 消失，adb 重启/fastboot/USB 枚举均未恢复（>10min）；当前设备不可达、最终 app/审计状态未核验，需物理断电/重新插拔；测试包 com.f300.aiptt.test 与测试 WAV 仍在设备，恢复后清理；后续避免在该 ROM 上跑 app instrumentation。证据 `round100-*`。
- **R115（真实公网 HTTPS + 预置分片续传演练，纯验证）**：临时签名清单 v39 `0.4.2-https-transport`（canonical `321d8159…`）`apkUrl=https://mirrors.aliyun.com/ubuntu/dists/noble/Release`（公开 254,968 B 文本，sha `26758a13…`；主机 HTTPS 200、Range 206）。临时 config updateUrl 回环；预置 `updates/update.apk.part`=前 65,536 B、`.meta`=`26758a13…:254968`（71 B）。重启应用后设置页发现 v0.4.2-https-transport；点下载约 4.6s → UI「更新下载未完成 / 更新包不是声谈安装包」+「重新检查」；updates 清空、包保持 38/0.4.1 lastUpdateTime 13:18:28、boot_count 225、无新 system_server_crash。→ 真实公网 HTTPS（Android 7.1 系统 CA）下载+大小/SHA-256/归档校验通过；仅 65,536 B 分片无法通过 254,968 B/哈希校验，故剩余字节确由公网 HTTPS 获取；Range 续传与 R88 逻辑/主机 206 一致，但阿里云无服务端日志，设备 Range 头为推断（被忽略时从零下载仍可通过；回环 R93/R109 直接观测 206）。清理：恢复 config 47B、停清单服务器 pid 23920、移除 reverse、kill 旧进程重启；最终 main 9208/asr 9226/tts 9235/frpc 9260、MainActivity t70、LOCKED、审计 3056B+189B 链、`/health` ok/v1.2.0、LED 绿色、空草稿、时钟 13:34:43；kiosk `d191bdbc…` 未变。证据 `round115-*`。
- **R109（真实重启中断后续传演练，纯验证）**：限速服务器 18080；临时配置 updateUrl 回环；临时目标 `0.4.2-ota-fail`（300,102,651 B，minSdk29，不入交付）。12:00:12 无 Range 慢流开始；约 12:00:20 `.part` 29,163,520 B + meta 74 B；**12:00:31 `adb reboot`** → 12:01:24 boot_completed，boot_count 224→225，Kiosk 自动恢复；重启后 `.part` 持久化 **56,754,176 B** + meta（关机前短暂继续写入）；12:02:06 重开设置检查更新 manifest 200；12:02:24 点下载 → 服务器 `GET Range=bytes=56754176- -> 206 bytes 56754176-300102650/300102651 (243,348,475 bytes), fast` → 续传完成、通过大小/SHA-256 后被安装前校验拒绝（UI「更新下载未完成 / 更新包不是声谈安装包」+「重新检查」）；updates 清空、包保持 38/0.4.1 lastUpdateTime 11:42:15。清理：还原 config 47B、停服务器 26224、移除 reverse、kill 旧进程重启；最终 boot_count 225、main 3432/asr 3450/tts 3462/frpc 3486、MainActivity t50、LOCKED、审计 3056B+189B 链、`/health` ok/v1.2.0、LED 绿色、空草稿、时钟 12:04:03；无新增 system_server_crash（最后仍 04:36:27）。注：约 11:57–11:58 与 11:19–11:20 两次瞬时 ADB no-devices，设备未重启、uptime 连续、无崩溃记录；重试继续。证据 `round109-*`。
- **R99（单次连续 75 轮声学长稳，纯验证）**：03:56:44→04:25:23 连续 28 分 39 秒、75 轮；每 5 轮采样：PSS 44,410–52,591 KB 锯齿波动（峰值第40轮 52,591、末次 52,173、start 46,419；无单调上升）；Native 13,705→15,321（峰 17,633）、Dalvik 8,507→12,583、Java 9,360→13,440 KB；zone0 29.98→37.83°C（+7.85°C）、zone1 30.96→39.00°C（+8.04°C）；电池 100%/20.0°C；PID 稳定；`F300AsrPerf` 179 行（final=true 5、预览 54、partialUi 51），0 FATAL/0 ANR/0 崩溃；草稿累积 186 字后 63 次撤销清空；审计 3056B+189B 链未动、config 原样、`/health` ok、Kiosk LOCKED、boot 221。累计 135 轮约 55 分钟。证据 `round99-*`。
- **R98（模型/数据集许可复核，文档）**：新增 `docs/model-license-review-0.4.1.md` 并更新 `THIRD_PARTY_NOTICES.txt`：Piper `en_US-lessac-low` 随包 MODEL_CARD 指向 Blizzard 2013 lessac 数据许可（未复核；潜在商业使用 blocker）；ASR/标点/Matcha/Vocos 无随包许可文本；软件组件许可（ORT MIT、kaldi-native-fbank Apache-2.0）文本已补齐。内部试点可带风险继续；公开/商业分发许可未通过。另尝试 AudioRecord app_process 采集 TTS 外放做 Whisper 听感评估，root 与 uid10092 均 segfault，未取得音频、已清理，无结论。证据 `round98-license-review` 相关文档与 `THIRD_PARTY_*`。
- **R96（扩展声学压力采样，纯验证）**：再 20 轮（约 9.5 分钟；累计 R95+R96 30 轮约 15 分钟）；每 2 轮采 PSS/堆/温度/电量/PID：PSS 40,493→峰值 50,104（第12轮）→44,508（第14轮）→47,593 KB（末次）；Native 12,761→15,339、Dalvik 4,048→7,359、Java 4,900→8,212 KB；zone0 31.55→36.26°C（+4.71°C）、zone1 32.56→37.39°C（+4.82°C）；电池 100%/20.0°C；PID 全程稳定；`F300AsrPerf` 155 行（final=true 5、预览 50、partialUi 36），0 FATAL/0 ANR/0 崩溃。逐轮 XML 草稿抓取失败、撤销点未命中，草稿累积「嗯嗯。没的。嗯。嗯。嗯。」，结束后手动 6 次撤销清空；审计 3056B+189B 链未动、config 原样、`/health` ok、主界面空草稿+撤销提示。证据 `round96-*`。
- **R95（短时声学压力/稳定性演练，纯验证）**：10 轮 TTS 试听→真实 F9 5s→离线 ASR→撤销（约 5 分钟）；ASR 日志 187 行（final=true 5、预览 decode 61、partialUi 45），0 FATAL/0 E AndroidRuntime/0 ANR；PID 稳定；温度 zone0 30.76→33.12°C、zone1 32.56→33.37°C，电池 20.0°C/100%；Native Heap 7035→12725 KB、Dalvik 1761→6476 KB、Java 2504→7328 KB，末次总 PSS 40,537 KB（未采基线总 PSS）；审计 3056B+189B 链未动、config 原样、/health ok、主界面恢复空草稿。仅短时压力，非长稳。证据 `round95-*`。
- **R94（GitHub Release 直连真机尝试，阴性）**：临时签名清单 v39 `0.4.2-github-transport`，`apkUrl=https://github.com/cli/cli/releases/download/v2.62.0/gh_2.62.0_checksums.txt`（公开资产 1856 B，sha `89dc6f52…`，主机 curl HTTP 200 可获取；大 zip 13,139,194 B 主机 HEAD 302→release-assets、Accept-Ranges: bytes，但主机下载 1,077,504 B 中断）。设备发现 v0.4.2-github-transport/39；两次点下载分别约 30s/23s 后 UI「更新下载未完成 / 网络超时，请检查 WiFi 后重试」，updates 目录为空，设备保持 38/0.4.1，未进入 SHA/归档校验；本机 18080 清单服务两次 GET 200。结论：当前设备 Wi-Fi 直连 GitHub 连 1.8 KB 资产都超时，不宜作直连/唯一更新源；GitHub 可考虑作经稳定代理/网络的备用镜像，生产主源仍推荐自有 HTTPS/CDN + 签名 mirrors。证据 `round94-*`。
- **R93（取消/重启后续传演练）**：限速服务器（约 3.2 MB/s）下载 `0.4.2-ota-fail` 到 104,988,672 B → 点取消（UI「已取消下载 / 重新下载」，保留 `.part` 104,988,672 B + `.part.meta` 74 B `sha:size`）→ `am force-stop` → 重启 → 重开设置页/检查更新 → 重新下载：服务器 `02:42:50 GET Range=bytes=104988672- -> 206 bytes 104988672-300102650/300102651 (195113979 bytes)`；App 续传完成、通过大小/SHA-256 后被安装前校验拒绝（「更新包不是声谈安装包」），设备保持 38/0.4.1，updates 缓存清空。另尝试真实 GitHub Release 传输（cli/cli v2.62.0 asset，HEAD 显示 302→release-assets、Accept-Ranges: bytes），但主机 curl 下载在 1,077,504 B 中断（missing close_notify），后续 checksums 下载 TLS 失败；未在设备上执行 GitHub 清单下载，**GitHub 真机传输仍待验证**。证据 `round93-*`。
- **R90（弱网组合演练）**：双服务器回环演练——主源 18081 首次 200 发送 8,388,608 B 后断连（01:51:47）→ 同源 `Range: bytes=8388608-` 重试返回 503（01:51:48）→ 自动切备用源 18080 `Range: bytes=8388608-` 返回 206 续传剩余 291,714,043 B → 完整下载通过大小/SHA-256 后（临时 minSdk 29 目标）被安装前校验拒绝，UI「更新包不是声谈安装包（已尝试 2 个更新源）」；设备保持 38/0.4.1。注：首轮因只 reverse 了 18080，主源不可达而直接走镜像全量；补 `adb reverse tcp:18081` 后得到上述组合结果。证据 `round90-*`。
- **R89（审计链头显示）**：设置页正常审计行追加 `· 链头 f28c1d7d…3b35ba`（短指纹供外部记录）；contentDescription 含完整 64-hex 链头与 `MAC 起始序号 3`；异常不显示；真机与 `kiosk_audit.chain` 一致，审计文件未动。自动上报/对账仍待后续。 最终构建 HEAD `297fcf3` 干净克隆首次 **CLEAN-CLONE PASS 6/6**（4m38s、gate 43/43、elapsed 307.8s、exit 0），六项最终 APK 逐字节一致。
- **Round 91（真实 PackageInstaller 失败 + 持久失败提示）**：临时 release 签名 v39 `0.4.2-ota-missinglib`（AndroidManifest 临时加不存在的必需 `uses-library`，非交付；297,268,279 B，sha `6bd1f2a5…`；清单 canonical `708cc0b7…`）→ 设置页发现/下载/安装 → `02:03:21 silent session created id=1460809233` → `02:03:45 committed` → 系统重启 HOME（旧进程 10879 `Invalid task, not in foreground`）→ `02:03:57.217 session result status=7 phase=FAILED message=INSTALL_FAILED_MISSING_SHARED_LIBRARY: ... requires unavailable shared library com.f300.ota.missinglib.drill` → `UpdateInstallReceiver` 写入 `update_install_result.xml`（status=7/原始消息/0.4.2-ota-missinglib/39）；设备保持 38/0.4.1。**发现**：失败安装重启 HOME 使原 Settings 轮询随进程销毁，重开设置页看不到已持久化结果。**修复**：`UpdateInstallNotice.forPersisted` + `TeSettingsActivity.showPersistedInstallNoticeIfAny()`：重开设置页一次性显示「后台安装未完成 / 更新包与当前系统不兼容：INSTALL_FAILED_MISSING_SHARED_LIBRARY… / 更新包仍保存在本机；可点「重新检查」…」+「重新检查」，显示后清空 prefs；`pollSilentInstall` 消费后也清空。真机安装新 kiosk 后重开设置页：显示上述提示（原始详情按 180 字符截断）且审计绿色链头仍在；prefs 变为 `<map />`。JVM 52 suites/233 tests。仍未演练 PENDING/90s 超时/断电/回滚。证据 `round91-*`。 最终构建 HEAD `542b1f1` 干净克隆首次 **CLEAN-CLONE PASS 6/6**（4m43s、gate 43/43、elapsed 312.9s、exit 0），六项最终 APK 逐字节一致。
- 尚未验证：真实 HTTPS/CDN/移动网络下载；Android 8+ 非 DO/DO 行为；非 DO 设备上的安装成功；跨大版本（0.3.x→0.4.x）OTA；失败/PENDING/超时分支真机演练；断电/升级中重启恢复。0.4.1/38 的成功路径（37→38）已由 Round 85 验证。

## 6. 发布前 OTA 检查清单

- [ ] 新 APK `versionCode` 严格大于目标设备当前版本，且大于所有已发出的测试/预发布包（当前官方 38）。
- [ ] `dist` 门禁 43/43 PASS，`SHA256SUMS.txt`/release notes 与清单 `sha256`/`size` 一致。
- [ ] 清单 HTTPS 可达、签名用发布公钥自校验通过；`apkUrl` 与清单同源或 HTTPS 绝对地址。
- [ ] 目标设备为 Kiosk/Device Owner 构建：确认 `dumpsys device_policy` 中 Device Owner 为 `com.f300.aiptt/.KioskDeviceAdminReceiver`；非 DO 目标确认 OEM 已放行或提供受支持升级通道。
- [ ] 测试设备保留升级前备份（config/audit/vault 文件及必要恢复方案）；知晓不可降级（测试包会推高正式 versionCode）。
- [ ] 验证失败提示：静默失败/超时显示「后台安装未完成」+原因+重试；系统安装器取消/返回后显示“系统安装未完成”，不残留“正在打开”。
- [ ] 测后清理：`updateUrl`、updates 缓存、`adb reverse`、测试 HTTP 服务、临时私钥/测试包（35/36 不交付）、探针 APK。

## 7. 仍未闭环

- 真实 HTTPS/TLS 源、CDN/灰度发布、回滚（受版本降级限制，需要 OEM/系统级方案）、签名轮换；旧版本 App（<0.4.0 Round 6）不验签；断点续传/空间检查/差分更新。
- 非 Device Owner 设备的在线升级仍受 DOSMONO/HYST 白名单阻塞（OEM 侧动作）。
- `PENDING_USER_ACTION`、失败、超时分支的真机端到端演练；成功结果广播竞态下不会写入 prefs（不影响安装成功/自动重启，但“安装成功”瞬态提示在进程被杀时不可见）。
- 其它 Android 版本/OEM 上的静默 session 行为；升级中断电/重启恢复；正式发布的 HTTPS 更新源运维。

## 8. 真实公网 HTTPS 交付验证与设备 CA 信任要求（Round 78）

- 2026-12-22 在 DOSMONO T2（Android 7.1 / API 24）上，用公网 HTTPS echo（`https://httpbin.io/base64/<base64>`）作为更新源验证了真实公网交付：临时发布密钥签名的 v38 验证清单（`0.4.2-ota-https-dummy`）→ 设备真实 TLS 拉取并验签成功，显示「发现新版本…下载并安装」；其 `apkUrl` 指向公网 HTTPS 上的 61 字节非 APK dummy（清单中的 sha256/size 与 dummy 一致）→ 下载后长度/SHA-256 通过，归档检查拒绝「更新包不是声谈安装包」，updates 缓存为空，设备仍为 37 未安装；`https://httpbin.io/status/500` →「读取更新清单失败：HTTP 500」。该测试的签名私钥仅临时导出并在签名后立即删除，清单仅留本地证据、不交付、不入库。
- **重要部署要求：Android 7 设备的根证书库较旧。** 本次设备**不信任 Let's Encrypt 当前 YE2 链**：同一已签名清单放在 `https://httpbingo.org/base64/…` 时设备报「与更新服务器的安全连接失败（TLS/证书校验未通过）」；`httpbin.org`、`postman-echo.com`、`httpbun.com` 同样使用 YE2。相对地，`https://httpbin.io`（Amazon RSA 2048 S23 → Amazon Trust Services）与 `https://example.com`（Cloudflare/SSL.com）可在设备上完成 TLS。**生产 HTTPS 更新源必须选用 Android 7 设备信任的 CA 链（如 Amazon Trust Services、DigiCert、SSL.com 等），并在最旧支持设备上实测**；不要直接把 Let's Encrypt YE2 链的域名作为更新源（应用侧无法更新设备旧根证书库，只会显示 TLS/证书校验失败）。
- 仍未覆盖：生产 HTTPS 更新源的可用性/CDN/灰度发布；可安装的更高版本包所对应的 PENDING_USER_ACTION、静默安装 commit 失败、90s 超时、回滚/断电恢复；签名密钥轮换。`httpbin.io` 为第三方公网 echo，仅用于测试交付，不是生产更新源。
