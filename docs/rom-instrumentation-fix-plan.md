# ROM 层修复方案（方案 C）：DOSMONO T2 `InstrumentationWatcher` 空指针

> 状态（2026-12-23 10:30）：**已部署并真机验证通过**。用户于 10:20 物理重启恢复设备后，安装 Magisk 模块并重启（boot_count 223→224）；原先触发崩溃的 `TtsQualityInstrumentedTest` 重跑 `OK (1 test)` 57.774s，设备保持在线、无新增 `system_server_crash`（dropbox 仍 48 条）；随后已卸载测试包/清理 WAV，模块保留。验证细节见 §8；回退方案仍适用。
> 适用范围：这台测试机（汉王 F300 硬件，运行 T2 开放 Android 7.0 系统 + Magisk 28.1）。这是实验性 ROM 修改，不是生产 APK 变更；生产 kiosk 不依赖 instrumentation。

## 1. 项目环境里找到了什么

| 资源 | 位置 | 说明 |
|---|---|---|
| T2 参考系统镜像 | `..\F300-research\04-t2-reference-only\t2-images\img\system_clean.img` | 1,675,624,448 B，SHA-256 `f2a6919a…6ad6c8`；ext4；与 `dist\F300-ShengTan-flash-kit\images\system.img`、kiosk kit 内 `system.img` 相同 |
| Magisk 修补 boot | `..\F300-research\05-f300-backups\current-20261216\boot.img`（`dist` kit 内 `boot.img`） | 36,700,160 B；SHA-256 `8d0e08d2…c4601c`；Magisk 28.1（`su`/`/sbin/magisk` 可用，SELinux Permissive） |
| 刷机工具/恢复包 | `dist\F300-ShengTan-flash-kit`、`dist\F300-ShengTan-kiosk-kit` | `flash.ps1`、`tools\fastboot.exe`（28.0.2）、`payload\Magisk-v28.1.apk`、`drivers`、`manifest.json`；fastboot 写入 boot/system，`-S 32M` 分块写 system |
| 研究记录/工具 | `..\F300-research\研究记录.md`、`scripts\ext4_readonly.py`、`scripts\inspect_*.py` | 记录 F300 已刷 T2 开放系统（`DOSMONO/tl5086_dosmono/tl5086_1_demo:7.0/NRD90M/07100938:user/release-keys`），原厂 boot/system 未备份（已被覆盖），Magisk root 验证 |
| 现有 Magisk 模块 | 设备 `/data/adb/modules/f300_ptt_keylayout`、`f300_shengtan_led` | 说明 Magisk magic-mount 模块机制在该机可用；`system-config` 为键位模块源 |
| 主机解包/验证工具 | `python`、`.toolchain\jdk17`、`.toolchain\android-sdk\build-tools\35.0.0\dexdump.exe`、`d8.jar`、`apksigner.jar` | `dexdump` 可反汇编/校验 dex；没有 baksmali/smali/jadx，且本轮 GitHub/Maven 下载不可达；本补丁为**原位等长字节替换**，不需要 smali 重汇编 |

设备 root 为 Magisk 28.1（`su -c id` → uid=0），有完整 fastboot 刷机包可作为回退；**没有**原厂 F300 固件/原机备份，刷机包是 T2 开放系统 + F300 Magisk boot。

## 2. 根因（已定位到具体方法）

Round 58 的 dropbox 堆栈明确为：

```
system_server_crash
InstrumentationInfo.targetPackage on a null object reference
  at com.android.server.InstrumentationWatcher$InstrumentationWorkaround.onInstrumentationFinished
```

从 `system_clean.img` 提取 `/framework/oat/arm/services.odex`（23,220,704 B，SHA-256 `b1091de9…d69943`），其内嵌 dex 位于文件偏移 `0x18ac`（`dex\n037`，7,245,300 B，SHA-256 `f2bfcc2e…4d7be0`）。`/framework/services.jar` 只有 126 B（仅 `META-INF/`，无 classes.dex），实际代码在 odex 内嵌 dex。

`InstrumentationWatcher$InstrumentationWorkaround.onInstrumentationFinished` 的原始字节码（`onInstrumentationStarted` 同构）：

```
0000: iget-object v0, v3, ...->mPackageName:String
0002: if-eqz v0, 0062                 ; if (mPackageName == null) return
0004: iget-object v0, v3, ...->mPackageName:String   ; 多余的重新加载
0006: iget-object v1, v4, InstrumentationInfo->targetPackage:String   ; ← v4 (iInfo) 为 null 时 NPE
0008: invoke-virtual {v0, v1}, String.equals
...
0062: return-void
```

`iInfo` 为 null 时（instrumentation 结束但 `mCaseMap` 里没有匹配的 started 记录；例如测试进程异常/结束顺序变化），`v4.targetPackage` 触发 NPE，`system_server` 崩溃；Round 58 两次探针后自动软重启恢复（boot 216→218），Round 100 第二次 instrumentation 后设备未恢复、USB 失联。

## 3. 补丁（已构建 + 静态验证）

在 `services.dex` 中**原位替换**两个方法 code offset `0x0004` 的 4 字节（文件偏移 `0x1389fc` 与 `0x138ad4`）：

```
原：54 30 d2 0d   ; iget-object v0, v3, mPackageName（冗余）
改：38 04 5e 00   ; if-eqz v4, +0x5e   → 目标 0x0062 return-void
```

- 语义：`mPackageName` 非空检查通过后（`v0` 已持有非空 `mPackageName`），若 `iInfo == null` 直接 `return-void`；非空时后续 `v0.equals(v1)` 与原逻辑完全一致。
- 等长替换，不改变任何偏移；重新计算 DEX SHA-1 签名与 Adler-32 校验和。
- `onInstrumentationFinished`（崩溃点）与 `onInstrumentationStarted`（同构潜在 NPE）都加保护。
- 验证：`dexdump -d` 对修补后的 dex 退出码 0；两方法反汇编确认 `0004: if-eqz v4, 0062` 后紧接原 `0006: iget-object v1, v4, targetPackage`；分支目标 `0x0062` 为 `return-void`。
- OAT 头部核对：`services.odex` 的 OatDexFile 条目（文件偏移 `0x187e`，location `/system/framework/services.jar`）记录的 dex 校验和为 `0x28f9f50a`；修补 dex 头部校验和为 `0x1a24574b`（原 dex 头部存储 `0x34ae2695`）→ 旧 odex 与修补 jar 不匹配，ART 应判定过期。
- 模块另含 `post-fs-data.sh`：尽力清理 `/data/dalvik-cache/**/*services*` 旧缓存（`deploy_magisk_module.ps1 -Action Apply` 会 `chmod -R 755` 使脚本可执行）。构建脚本固定 ZIP 时间戳，连续两次构建 jar SHA-256 均为 `e9cd5b2e…def442`。

产物（主机侧，未入库；在 `..\.cache\r104-rom\`）：

| 产物 | 大小 | SHA-256 |
|---|---:|---|
| `services-patched.dex` | 7,245,300 B | `9317024119d518784d2ccb5ac15d83a28924b73dcc9bd01e0578cde4227a106e` |
| `services-patched.jar`（含 `classes.dex` + manifest） | 3,210,880 B | `e9cd5b2eb765388badb2d6e3689aea6e11ee91f5c0c75300023e150587def442` |
| `magisk-module\f300_services_instrumentation_fix\` | — | `module.prop` + `system\framework\services.jar`（同上 jar）+ `post-fs-data.sh`（清理旧 dalvik-cache） |
| `patch-info.json` | — | 记录镜像/odex/dex 哈希与替换点 |

可复现构建脚本：`tools/release/rom_instrumentation_fix/build_patch.py`（只读 `system_clean.img`/已保存 odex，校验镜像 SHA-256、原 dex SHA-256、原字节后修补；不会写设备）。已实际运行生成上述产物。

## 4. 部署方案（待设备恢复后执行）

设计：Magisk 模块把 `/system/framework/services.jar` 覆盖为**含修补 dex 的 dex-only jar**；原只读 `services.odex` 保留。原 odex 记录的 dex 校验和与修补 dex 不一致，ART 应判定其过期并回退到 dex（或重新编译到 dalvik-cache），从而执行修补后的 `InstrumentationWorkaround`。若 ART 仍坚持使用旧 odex 或无法从 dex 启动，见 §6 回退方案。

脚本：`tools/release/rom_instrumentation_fix/deploy_magisk_module.ps1 -Action Check|Apply|Rollback`（不自动重启；设备离线时 `-Action Check` 返回 `DEVICE_NOT_CONNECTED` exit 2，已验证）。

步骤：

1. **物理恢复设备**（长按电源/重新插拔），确认 `adb devices` 可见；先运行 `tools\release\recover_after_instrumentation.ps1 -Apply` 卸载测试包 `com.f300.aiptt.test`、清理测试 WAV，并记录清理后的基线（版本/哈希、boot_count、审计/配置、`/health`）。确认设备处于已知良好状态。
2. 备份（可选但建议）：`adb shell su -c 'cp /data/adb/modules/...` 无关；记录 `getprop ro.build.fingerprint`、`boot_count`、已安装模块列表。原 `services.odex` 仍在只读 system 中，无需备份。
3. 安装模块：`powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\rom_instrumentation_fix\deploy_magisk_module.ps1 -Action Apply`（push 到 `/data/local/tmp`，`su -c cp -r` 到 `/data/adb/modules/f300_services_instrumentation_fix`）。
4. `adb reboot`；观察启动（最多约 2–3 分钟；首次可能因 dex 回退/重编译较慢）。启动后确认 `adb devices`、Kiosk 自动恢复、`su -c id` 正常；运行 `deploy_magisk_module.ps1 -Action Check`、`recover_after_instrumentation.ps1`（只读检查）确认 `services.jar` 模块文件存在。
5. **修复验证**（关键）：先查看 `adb logcat -d | grep InstrumentationWorkaround` / `dumpsys dropbox --print system_server_crash | tail` 记录基线；再运行一次**最短**的 instrumentation（例如 `PronunciationProbeInstrumentedTest` 或一个最小测试；注意仍有风险），结束后等待 10–20s，确认：
   - `adb devices` 仍可见；`boot_count` 未增加；`dumpsys dropbox` 无新的 `system_server_crash` / `InstrumentationWatcher` / `targetPackage`；logcat 出现 `InstrumentationWorkaround: finishing, instr not matched ...` 但无崩溃（说明走了修补后的空值分支）；
   - 应用/Kiosk 自动恢复；如成功，再运行 `TtsQualityInstrumentedTest` 复测；之后卸载测试包、清理 WAV（`recover_after_instrumentation.ps1 -Apply`）。
6. 若验证成功，可把 `services-patched.jar` 的构建与模块纳入发布/运维文档（注意：这是测试机 ROM 修复，不改变生产 APK；每次重刷 `system_clean.img` 后需重装该模块）。

## 5. 风险

- **未在真机验证**：ART 对「dex-only services.jar + 旧只读 odex」的回退/重编译行为需实测；可能导致启动变慢、bootloop、system_server 无法启动或 Kiosk 异常。
- 修改 framework 属于高风险；虽有 Magisk 模块可移除 + fastboot 刷机包可回退，但设备当前已经离线，恢复前无法验证。
- 该 ROM 原本就是 T2 移植开放系统（无原厂 F300 固件/原机备份），进一步修改会增加与厂商 ROM 的差异；仅建议用于测试机，不建议作为生产发布内容。
- 即使 NPE 修复，Round 100 的「USB 完全不枚举、数小时不恢复」可能还涉及更深的 ROM/硬件挂死；补丁只解决已确认的 `InstrumentationWorkaround` 空指针，不保证设备在 instrumentation 后一定不挂。

## 6. 失败回退方案

- **优先**：Magisk 模块可禁用/删除：
  - 若还能 adb：`deploy_magisk_module.ps1 -Action Rollback`（`su -c rm -rf /data/adb/modules/f300_services_instrumentation_fix`），重启；或 `adb shell su -c 'touch /data/adb/modules/f300_services_instrumentation_fix/disable'` 后重启。
  - 若已 bootloop 但 adb 可用（`adb wait-for-device` / `adb shell`）：同上删除模块；Magisk 也可能在多次启动失败后进入 safe mode（视 Magisk 配置）。
  - 若 adb 不可用：物理进入 fastboot（F300 此前通过按键组合进入 fastboot；研究记录有 `USB\VID_18D1&PID_0FFF`），用 `dist\F300-ShengTan-flash-kit\flash.ps1` / `tools\fastboot.exe -S 32M flash boot/system` 回刷 clean boot+system（保留 userdata；注意先确认设备进入 fastboot 且驱动可用）。这是有数据覆盖风险的恢复路径，按既有刷机流程执行。
- **若 ART 不使用 dex-only jar（仍执行旧 odex 或无法启动）**：在设备可启动时用 `/system/bin/dex2oat` 以修补 dex 生成匹配的 `services.odex`，把它放进 Magisk 模块的 `system/framework/oat/arm/services.odex`（覆盖旧 odex）；或构建修改版 `system.img`（替换 `services.jar` 并移除 `services.odex`）后 fastboot 刷入。两种都需设备在线后继续。
- **其他路线**：Xposed/Riru/LSPosed hook `InstrumentationWatcher`（Android 7.1 兼容性/安装成本高，且同样有风险）；向 DOSMONO/方案商反馈（`InstrumentationWorkaround` 空指针堆栈已明确，厂商修复最干净）。

## 7. 结论与下一步

- 方案 C **可行且有明确靶点**：项目环境包含 T2 clean system 镜像、Magisk boot、fastboot 刷机包与 root；已定位到 `InstrumentationWorkaround.onInstrumentationFinished` 的 `iInfo` 空指针，并完成等长字节补丁与 Magisk 覆盖模块构建、dexdump 静态验证。
- **当前唯一硬阻塞仍是设备离线**：09:42 检查 `adb devices` 为空、fastboot 无设备；需物理恢复后才能部署/验证。恢复后建议顺序：清理测试残留 → 部署模块 → 观察启动 → 记录 dropbox → 单次短 instrumentation 验证 → 通过后再考虑把此修复用于日常测试；失败则按 §6 回退。

## 8. 真机验证结果（2026-12-23 10:20–10:27）

- 用户物理重启后设备恢复（10:20:06，serial 2435319090000740，boot_count 223）；先运行 `recover_after_instrumentation.ps1 -Apply` 清理测试包/WAV，设备回到 0.4.1/38 `2fae64a5…`、Kiosk LOCKED、审计/配置/health/LED 正常。
- 10:22 安装 `f300_services_instrumentation_fix`；`adb reboot` 10:22:48 → 10:23:47 `boot_completed=1`，`boot_count=224`（仅 +1），未 bootloop。overlay 生效：`/system/framework/services.jar` = 修补 jar（sha `e9cd5b2e…def442`），只读 `services.odex` 仍原样 `b1091de9…`。app 自动恢复、Kiosk LOCKED、`/health` ok/v1.2.0。
- 基线：dropbox `system_server_crash` 48 条，最后一条 2026-12-23 04:36:27 为 `onInstrumentationFinished(InstrumentationWatcher.java:229)` 的 `targetPackage` NPE。
- 验证 1：`WavListeningInstrumentedTest -e play 0` → `OK (1 test)` 4.093s；设备在线、boot_count 224、崩溃仍 48 条。
- 验证 2：**`TtsQualityInstrumentedTest`（04:36:27 崩溃的同一测试）→ `OK (1 test)`，57.774s，exit 0**；10s 后设备在线、boot_count 224 未变、dropbox 崩溃仍 48 条（无新增）；app 自动重启 main 3722/asr 3741/tts 3754/frpc 3783、MainActivity t53、Kiosk LOCKED；logcat 只有正常 `InstrumentationWorkaround: starting, instr not matched ...` 日志，无 FATAL/InstrumentationWatcher 错误。
- 10:27 再次清理测试包/WAV；模块保留。证据 `round105-rom-fix-verified.json`、`round105-*`。
- 残留：仅两次 instrumentation 验证；其他路径/长稳/重刷后重装未覆盖；Round100 的 USB 不枚举挂死是否还会发生未证实；如出现异常按 §6 回退。
