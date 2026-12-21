# OTA 更新部署与厂商白名单运维手册（0.4.0 / build 34 起）

本文覆盖 F300 声谈的签名更新清单、更新源、设备端安装链路、升级/降级约束，以及 2026-12-22 在 DOSMONO T2（HYST）测试机上发现的**系统 PackageInstaller 厂商白名单阻塞**。应用侧实现见 `AppUpdater.kt`、`UpdateSigning.kt`、`TeSettingsActivity.kt`、`OtaInstallGuidance.kt`、`tools/release/sign_update_manifest.py`。

## 1. 版本号规则（重要）

- 当前官方版本：**versionName `0.4.0` / versionCode `34`**（Round 38 起；此前官方为 32）。
- 任何更新清单的 `versionCode` 必须 **大于设备当前已安装的 versionCode**；否则应用显示“已是最新版本”，不会下载。
- 厂商 PackageManager 对非调试包**拒绝降级**，即使 `adb install -r -d` / root `pm install -r -d` 也失败 `INSTALL_FAILED_VERSION_DOWNGRADE`（实测日志 `Downgrade detected: Update version code 32 is older than current 33`）。因此：
  - 一旦在设备上安装了更高 versionCode 的测试/预发布包，就必须用更高版本号发布正式包，不能回退到旧号；
  - Round 38 的 OTA 测试包 `0.4.1-test / 33` 不交付，仅用于验证；官方重建因此升为 **34**；
  - 仓库内 `deploy/update/update-manifest-0.4.0.example.json` 仍是旧版 `versionCode 32` 的签名格式示例，**不可用于真实更新**。
- 卸载重装会删除应用 Keystore 的 vault 加密密钥、Device Owner/Kiosk 授权与用户数据；不要用卸载解决版本回退。

## 2. 构建更新包与签名清单

1. 从要发布的提交构建官方 APK（`tools/release/build_release.ps1` 会更新 dist 与 `SHA256SUMS.txt`），并核对门禁 `PASS 43/43`。
2. 在离线环境用维护者工具签名清单：
   ```powershell
   python tools\release\sign_update_manifest.py --manifest unsigned.json --key <offline-release-private-key.pem> `
     --out update-manifest.json --public-key C:\path\release-pub.pem
   ```
   `signature` = base64(RSA PKCS#1 v1.5 / SHA-256 of canonical payload)，应用内置发布公钥验签。清单字段：`versionCode`、`versionName`、`apkUrl`（HTTPS 或相对清单 URL 的路径）、`sha256`（64 hex）、`size`（字节）、`notes`（≤300 字符）、`signature`。
3. 私钥只应离线保存；临时导出到本机后必须立即删除（`.cache` 曾用于 Round 38 测试，已删除）。不要把私钥、keystore 密码写入命令历史/日志。
4. 示例（仅格式）见 `deploy/update/update-manifest-0.4.0.example.json`；其 `apkUrl` 为占位域名，不是可用更新源。

## 3. 更新源与设备配置

- 生产：把 `update-manifest.json` 与对应 APK 放在 **HTTPS** 静态源（应用拒绝非回环 HTTP，并要求清单与 `apkUrl` 均为 HTTPS 或回环 HTTP）。建议清单短缓存、APK 长期缓存；`sha256`/`size` 与文件严格一致。
- 设备：在私有 `config.json` 配置 `"updateUrl": "https://<host>/<path>/update-manifest.json"`（0600，UTF-8 无 BOM；备份/恢复注意见 `docs/kiosk-pin-recovery.md` 第 6 节），force-stop/启动应用后：设置 → 设备与系统 → 软件更新 → 检查更新。
- 环回测试：主机 `python -m http.server 18080 --bind 127.0.0.1` + `adb reverse tcp:18080 tcp:18080`，`updateUrl` 可为 `http://127.0.0.1:18080/update-manifest.json`（`UpdateSigning.isSecureHttpUrl` 仅对回环放行 HTTP）。测试完移除 reverse、删除 updateUrl、清理设备 `/sdcard/Android/data/com.f300.aiptt/files/updates`。
- 下载缓存：`/sdcard/Android/data/com.f300.aiptt/files/updates/update.apk`（先写 `.part`，校验通过后替换）；283.5 MB 包在 adb reverse 上约 33 s 完成。应用已做大小上限/精确大小/SHA-256 校验；目前无断点续传、空间预检、差分更新。

## 4. 设备端安装链路与 OEM 白名单（阻断项）

应用流程：检查更新（验签清单）→ 发现新版本 → 下载 → 校验大小/SHA-256 → 通过 `UpdateFileProvider`（`<package>.updates/update.apk`，只读、非导出、临时 URI 授权）以 `ACTION_VIEW` 交给系统安装器。Kiosk 模式会短暂允许系统安装器显示。

**在 DOSMONO T2（制造商 `HYST`、型号 `DOSMONO T2`、品牌 `DOSMONO`）测试机上，最终安装被厂商白名单拦截**：

- 系统安装器 `com.android.packageinstaller/.PackageInstallerActivity` 显示“正在准备安装应用…”约 30 s 后，logcat 输出：
  `W PackageInstaller: hyst app not in white list,not allow install!!!!!!`
  随后安装器退出，应用仍为旧版本。
- 拆解系统 `/system/priv-app/PackageInstaller/PackageInstaller.apk`（`aapt2 dump resources`）可见厂商资源：
  - `array/hyst_allow_install_apps` 默认仅 3 项：`com.dosmono.moui`、`com.dosmono.upgrade`、`com.ucloudlink.uservice`；
  - `bool/hyst_install_app_white_list_enable` 默认 `true`。
  证据：`verification/audit-2026-12-21/round39-dosmono-installer-whitelist.txt`、`round38-installer-blocked.log`、`round38-ota-e2e.json`。
- **因此：在相同或类似 DOSMONO/HYST 固件的目标 F300 上，应用内 OTA 很可能同样无法完成安装。** 上线前必须由 OEM/固件侧完成至少一项：
  1. 将 `com.f300.aiptt` 加入 `hyst_allow_install_apps`（或设备出厂配置中的等价白名单）；
  2. 关闭 `hyst_install_app_white_list_enable`（或提供受支持的升级 API/通道，例如 `com.dosmono.upgrade` 的受控入口）；
  3. 提供真正的 Device Owner/系统级静默安装通道（需要 OEM 在固件/系统签名层配合；当前应用使用系统安装器 Intent，未实现静默 session 安装）。
- 在 OEM 未放行前，**运维兜底**：把已校验的更新包通过电脑安装（升级保留数据）：
  ```powershell
  adb install -r dist\F300-ShengTan-0.4.0\F300-ShengTan-0.4.0-kiosk.apk
  # 或设备端 root: adb push ... /data/local/tmp/update.apk; adb shell su -c 'pm install -r /data/local/tmp/update.apk'
  ```
  不要使用 `-d` 期望降级成功（见第 1 节）。
- 应用侧诊断提示：`OtaInstallGuidance` 在安装器返回但应用仍是当前版本时显示“系统安装未完成”，并说明当前版本/缓存/重试/adb；当设备制造商/型号/品牌包含 `DOSMONO` 或 `HYST` 时附加白名单根因与 OEM 动作（`hyst_allow_install_apps` / `hyst_install_app_white_list_enable`）。通用文案已于 Round 38 真机复验；DOSMONO 附加提示由 `OtaInstallGuidanceTest`（3 项）与真机属性 `HYST / DOSMONO T2 / DOSMONO` 验证，尚未在放行白名单的设备上验证最终安装成功。

## 5. 升级验证记录与数据保留

- Round 38 用 `adb install -r` 安装 `0.4.1-test/33` 覆盖官方 32 → Success；`lastUpdateTime=01:44:48`，Kiosk `LOCKED`、Device Owner、config、`kiosk_audit.log` 634 B、`agents.xml` 809 B、`conversation.xml` 5692 B 全部保留。
- `adb install -r` 官方 `0.4.0/34` 覆盖测试 33 → Success；数据/Kiosk/DO 同样保留，最终 `lastUpdateTime=2026-12-22 02:16:21`（Round 39 最终重建），设备拉回哈希与 dist 一致。
- 未验证：应用内安装成功后的自动重启/新版本首次启动（因测试 ROM 拦截）、跨大版本（如 0.3.x→0.4.x）OTA、Android 高版本 `setRequireUserAction`/静默安装行为。

## 6. 发布前 OTA 检查清单

- [ ] 新 APK `versionCode` 严格大于目标设备当前版本，且大于所有已发出的测试/预发布包（当前官方 34）。
- [ ] `dist` 门禁 43/43 PASS，`SHA256SUMS.txt`/release notes 与清单 `sha256`/`size` 一致。
- [ ] 清单 HTTPS 可达、签名用发布公钥自校验通过；`apkUrl` 与清单同源或 HTTPS 绝对地址。
- [ ] 目标设备/固件确认 PackageInstaller 白名单策略（`hyst_allow_install_apps`、`hyst_install_app_white_list_enable`），或在受控环境实测应用内安装成功。
- [ ] 测试设备保留升级前备份（config/audit/vault 文件及必要恢复方案）；知晓不可降级。
- [ ] 验证失败提示：安装器取消/返回后应显示“系统安装未完成”，不应停留在“正在打开系统安装界面”。
- [ ] 测后清理：`updateUrl`、updates 缓存、`adb reverse`、测试 HTTP 服务、临时私钥/测试包。

## 7. 仍未闭环

- 真实 HTTPS/TLS 源、CDN/灰度发布、回滚（受版本降级限制，需要 OEM/系统级方案）、签名轮换；旧版本 App（<0.4.0 Round 6）不验签；断点续传/空间检查；真实 F300/OEM 固件白名单放行后的应用内安装端到端；Device Owner 静默安装实现与验证；示例清单仍为 versionCode 32。
