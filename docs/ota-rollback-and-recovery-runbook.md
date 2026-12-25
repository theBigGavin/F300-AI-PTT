# F300 OTA 回滚与恢复 Runbook（0.4.1 / BUILD 38，2026-12-25）

> 适用范围：声谈 F300 kiosk（`com.f300.aiptt`，Device Owner 静默安装）的更新失败/回退处置。  
> 结论先行：**当前产品不支持生产环境的版本降级（rollback）；Android 7 会拒绝非 debuggable 包的降级安装。生产上唯一受支持的恢复方式是「向前修复（roll-forward）」：用更高的 versionCode 重新发布修复包，让设备按正常 OTA 升级。** 本文把这一策略、演练证据与工程台架应急手段写清楚，避免现场误操作。

## 1. 事实依据（2026-12-25 实测）

| 发现 | 证据 |
|---|---|
| 正常升级链路可用 | R139：keyId v2 清单（`release-2026`）+ release 签名测试包 0.4.2/39，38→39 经 Device Owner 静默安装约 79 s 完成；应用重启到 39，`boot_count` 不变（226）、`firstInstallTime` 不变、Device Owner/Kiosk/config/审计链/锚点保留（`verification/audit-2026-12-21/round139-real-ota-upgrade.json`） |
| **直接降级被系统拒绝** | `adb install -r -d` 官方 38 覆盖 39 → `INSTALL_FAILED_VERSION_DOWNGRADE`；root `pm install -r -d` 同样失败；现有 v39 非 debuggable 时，即使新包是 release 签名 debuggable v38 并带 `-d` 仍失败；logcat：`Downgrade detected: Update version code 38 is older than current 39`（同上证据） |
| 成功升级后曾残留 in-flight 标记误报 | R140 已修复：`UpdateInstallInFlight.isAlreadyInstalled(marker>0 && current>=marker)`，成功重启后下次打开设置页静默清标记；未来目标仍保留 90 s 超时（`round140-inflight-fix-rotation-lab.json`、`round140-inflight-fix/`） |
| 测试用降级需要「debuggable 桥」 | R139 台架恢复：临时 release 签名 debuggable v39 等版本覆盖（成功）→ debuggable v38 `-d`（成功）→ 官方 38 等版本覆盖（成功，恢复非 debuggable）。该路径会临时改变包 flags、需 root/物理 USB，**仅限实验室台架，不是生产回滚能力** |
| 正式发布前尚未做真实回滚演练 | 生产 rollback 仍是开放 P0；本 runbook 的 roll-forward 流程是推荐方案，需在下次真实发布前按 §5 演练 |

## 2. 生产原则（必须遵守）

1. **versionCode 严格单调递增**：每次对外发布（含修复/回滚包）`versionCode` 必须大于所有已发布版本；`versionName` 可保持语义版本或加 `.1` 后缀。
2. **绝不向现场/客户设备执行降级安装**（`adb install -d`、`pm install -d`、手工替换 base.apk、root 改 packages.xml 等一律禁止）。现场设备非 debuggable，且降级可能触发数据/Device Owner/审计链风险。
3. **回滚 = 向前发布**：发现坏版本时，停止继续放量/撤回更新源清单（见 §3），然后从**上一个已知良好源码**构建修复包，赋予**更高 versionCode**，按正常发布流程签名、验证、灰度、放量。
4. **发布密钥纪律**：回滚/修复包必须由当前受信发布钥（`release-2026`）或其受支持的轮换钥签名，清单 `keyId` 必须与签名钥匹配；不得复用旧钥签新版本或混用 keyId（R140 lab 已验证交叉错配会被拒绝）。
5. **先止血再修复**：若坏版本只影响新功能且旧版本仍可用，优先撤回更新清单，让尚未升级的设备保持旧版本；已升级设备通过 roll-forward 修复。
6. **清单撤回**：更新源由我们控制时，立即把 `updateUrl` 指向的清单替换为 404/不含坏版本（或发布 versionCode 不大于当前版本的清单）；已下载到设备的 APK 不会自动安装，除非用户在 Settings 点击下载并安装。CDN 缓存需同步失效。

## 3. 发现坏版本后的处置流程（T0–T+）

| 步骤 | 动作 | 负责/证据 |
|---|---|---|
| T0 发现 | 记录坏版本号/哈希/症状、影响设备列表、是否已开始安装；保存日志（logcat、`dumpsys package com.f300.aiptt`、审计/锚点） | 值班/发布负责人 |
| T+0~5 min 止血 | **立即撤回更新源清单**（阻止更多设备发现/下载坏版本）；如设备管理面可控，暂停新安装下发；通知现场停止点击「下载并安装」 | 运维/发布 |
| T+5~15 min 评估 | 判断是服务端/清单/下载问题（可修正清单）还是 APK 缺陷（需新版本）；APK 缺陷 → 启动 roll-forward | 研发/发布 |
| T+15~60 min 构建修复 | 从上一良好 tag/commit（或坏版本源码 + 修复提交）构建；**提升 versionCode**；保持 release 签名；运行本地 gate、JVM/bridge、干净克隆 | 研发/CI |
| T+60~90 min 验证 | 实验室台架设备：真实 旧→修复版 升级，核对 versionCode、`firstInstallTime` 不变、Device Owner/Kiosk/审计链/锚点/config 保留、`/health` 200、无新崩溃；签名/清单 canonical 校验 | QA/研发 |
| T+90~ 发布 | 发布新清单（必要时先灰度一台/小批），观察日志与设备在线；确认后再放量 | 发布负责人 |
| 事后 | 记录事故时间线、根因、回滚耗时、遗留项；更新本 runbook 与 readiness | 全组 |

> 注意：撤回清单只能阻止**新**发现/下载；已升级到坏版本的设备需要 §4 的 roll-forward 修复。若坏版本导致应用无法启动/无法进入设置页，现场无法自助升级，需要设备管理/工程介入（见 §6 台架恢复）。

## 4. Roll-forward 修复包发布步骤（推荐，唯一生产恢复路径）

1. **确定基线**：从坏版本之前的已知良好发布 commit（或坏版本 + 最小修复）创建分支；不要带入未验证改动。
2. **提升版本号**：在 `app/build.gradle` 同时提升 `versionCode`（必须 > 坏版本，例如坏版本 39 → 修复包 40）与 `versionName`（如 `0.4.2-fix1`）；更新示例清单/发布说明中的哈希与大小。
3. **构建与门禁**：
   - `tools\release\build_release.ps1 -GateReport ..\.cache\release-gate.json`（须 `RELEASE GATE: PASS (43/43 checks)`）；
   - `tools\release\verify_clean_clone.ps1`（五项首次匹配；debug APK 若增量不同，用 `:app:packageDebug --rerun-tasks` 归一后六项匹配）；
   - 记录 kiosk/release/standalone/debug/debugTest/releaseTest 的 SHA-256 与大小。
4. **签名清单**：
   - v2 keyId 格式（推荐）：`python tools\release\sign_update_manifest.py --manifest unsigned.json --key <release-key.pem> --out update.json --openssl <openssl> --public-key <release-pub.pem> --key-id release-2026`；记录 `canonical_payload_sha256`；
   - 旧 v1 清单仍兼容（不带 keyId），但新发布应使用 v2。
5. **验证**：在台架设备上真实走一遍 `旧版本 → 修复包`：发现新版本（versionName 正确）→ 下载 → SHA/大小/包名/版本校验 → DO 静默安装 → 应用重启 → 核对 versionCode/`firstInstallTime`/DO/Kiosk/config/审计链/锚点/`/health`；随后清理测试配置与待发。R139 的 38→39 演练可作为操作模板（`verification/audit-2026-12-21/round139-real-ota-upgrade.json`）。
6. **发布**：先灰度（如 1 台/小批）确认在线与日志，再放量；发布后保留撤回能力（更新源清单可切换）。
7. **禁止**：不要用低 versionCode 的「回滚包」；不要要求现场用户卸载重装（会丢 Device Owner、审计 Keystore 密钥与数据）。

## 5. 发布前回滚演练检查清单（建议下次真实发布前执行）

- [ ] 在台架设备安装 N-1 版本，发布 N 测试包；确认 N 可升级（R139 流程）。
- [ ] 模拟坏版本：撤回清单 → 新设备检查更新应失败/不发现坏版本；已升级设备保持 N。
- [ ] 构建 N+1「修复包」并真实升级：确认 `versionCode` 递增、`firstInstallTime`/DO/Kiosk/审计链/锚点保留、`boot_count` 不变、`/health` 200。
- [ ] 记录 T0→止血→修复包上线耗时；确认 < 目标 RTO（待产品定义）。
- [ ] 验证清单签名/密钥轮换：新钥 `keyId` 清单被目标版本接受、交叉错配被拒（R140 lab 已验机制）。
- [ ] 明确现场应急联络与设备回收流程（坏版本无法启动时的台架恢复，见 §6）。
- [ ] 演练后把结果写入 `docs/production-readiness-0.4.1.md` 与本 runbook；关闭 P0「回滚未闭环」前必须至少完成一次真实 N+1 演练。

## 6. 工程台架应急恢复（仅实验室，不是生产能力）

> 仅当测试设备被升级到不可用/需要回到旧构建，且具备 root/物理 USB 时使用；**不得用于客户设备**。会临时把包变成 debuggable（仅实验室 release 签名测试包），事后必须恢复官方非 debuggable 构建并核对哈希。

R139 实测可用步骤（Android 7.1，官方 release 签名）：

1. 构建**临时 release 签名 debuggable 当前版本**（与设备当前 versionCode 相同，如 v39；在临时 worktree 的 `app/build.gradle` kiosk buildType 加 `debuggable true`，`:app:assembleKiosk`），`adb install -r` 等版本覆盖成功（flags DEBUGGABLE）。
2. 构建**临时 release 签名 debuggable 目标旧版本**（如 v38，同样加 `debuggable true`），`adb install -r -d` 成功（此时现有包为 debuggable，`-d` 才被接受）。
3. `adb install -r` 官方非 debuggable 旧版本 dist kiosk（等版本覆盖）→ 核对 base.apk SHA 与 dist 一致、flags 无 DEBUGGABLE、DO/Kiosk/审计链/锚点/`firstInstallTime` 保留。
4. 删除所有临时 debuggable APK/worktree/签名临时文件；如涉及 lab 密钥，确认私钥已删除。

R139 恢复时间线：12:18:57 debuggable v39 等版本覆盖成功 → 12:19:58 debuggable v38 `-d` 成功 → 12:20:56 官方 38 等版本覆盖成功；`boot_count` 保持 226，审计 log/chain SHA 与升级前一致。

## 7. 未关闭项（P0）

- **生产回滚仍未实现**：Android 7 不支持非 debuggable 包降级；当前没有 A/B 分区或双版本并存机制。roll-forward 是唯一生产恢复路径，但尚未完成一次真实 N+1 修复包演练。
- **坏版本导致应用无法启动**时，现场没有自助恢复通道；需要设备管理面/工程回收，或在未来版本引入更早的启动自检/安全模式（未实现）。
- **回滚 RTO/SLA** 未定义；发布负责人/值班表未建立。
- 生产托管更新源、真实新轮换钥、灰度/CDN 失效流程仍开放（见 readiness §4.1、§4.2）。

## 8. 关联证据与文档

- `docs/ota-deployment.md`（发布/源/CA 要求）、`docs/release-key-rotation-runbook.md`（密钥轮换）。
- `docs/release-notes-0.4.1.md` R139/R140 条目；`verification/audit-2026-12-21/round139-real-ota-upgrade.json`、`round140-inflight-fix-rotation-lab.json`、`round140-inflight-fix/`、`round140-rotation-lab/`。
- 真实升级操作模板：R139（本机 HTTP + adb reverse + keyId v2 清单 + release 签名测试包 + 恢复官方包）。
