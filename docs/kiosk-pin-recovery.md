# Kiosk 退出 PIN：设置、轮换、恢复与真机重启行为

本文是 F300 声谈 Kiosk 模式的运维手册（0.4.0，Device Owner `com.f300.aiptt/.KioskDeviceAdminReceiver`）。适用设备为已激活的 release 签名 kiosk 构建；`standalone`/`release` 不默认进入 Kiosk。

## 1. 默认拒绝

- 私有 `config.json` 没有有效 `kioskExitPin` 或 `kioskExitPinHash` 时，设置 →「退出 Kiosk」不会提供 PIN 输入，而是弹出「无法退出 Kiosk / 尚未设置退出 PIN… / 知道了」。UI 内外都没有绕过入口。
- 操作前先备份私有配置（见第 6 节；**必须保持 UTF-8 无 BOM**）。

## 2. 首次设置 PIN（或忘记 PIN 后重置）

需要设备管理员权限（测试机为 Magisk `adb root`/`su`；正式设备可用设备管理通道）。

1. 备份 `/data/data/com.f300.aiptt/files/config.json`（UTF-8 无 BOM，见第 6 节）。
2. 用 root 编辑私有 config，在保留其他字段（如 `testMode`、`fillerEnabled`）的同时加入明文 PIN（4–8 位数字）：
   ```json
   {
     "testMode": true,
     "fillerEnabled": true,
     "kioskExitPin": "2468"
   }
   ```
   若已有旧 `kioskExitPinHash`，**删除该字段**（或按第 3 节轮换写法保留，由应用覆盖）。
3. `adb shell am force-stop com.f300.aiptt`，再 `adb shell am start -n com.f300.aiptt/.MainActivity`；等待约 9 s。
4. 应用启动时 `AppConfig.load()` 立即把明文 PIN 派生为 `kioskExitPinHash`（PBKDF2-HmacSHA1，30,000 次，16 B 随机盐，256-bit 输出，格式 `pbkdf2-sha1$30000$<saltHex>$<hashHex>`），原子写回私有 config 并删除明文 `kioskExitPin`；文件权限 `-rw-------`（0600）。
5. 核对：`su -c cat /data/data/com.f300.aiptt/files/config.json` 只能看到 hash，不能看到 PIN；`ls -l` 为 0600。

## 3. 轮换 PIN

`AppConfig.load()` 的规则：**只要私有 config 中出现合法的明文 `kioskExitPin`，就以它为准并立即迁移**；即使已有旧的 `kioskExitPinHash`，也会：
- 用新 PIN 重新派生（新随机盐、新 hash）；
- 用新 hash 覆盖旧的 `kioskExitPinHash`；
- 删除明文 `kioskExitPin`；
- 保留 `testMode`/`fillerEnabled` 等其他字段，写回后仍为 0600。

操作（与设置相同）：在私有 config 中保留旧 hash 字段、加一行 `"kioskExitPin": "<新 PIN>"` → force-stop → 启动应用 → 核对 config 只剩新的 `kioskExitPinHash` 且与旧值不同。旧 PIN 即失效；若需确认，可在设置 → 退出 Kiosk 中验证旧 PIN 被拒、新 PIN 可退出。

> Round 36 真机实测：旧 hash（PIN 2468）+ `"kioskExitPin":"1357"` → 启动后 config 仅剩新 hash `pbkdf2-sha1$30000$d3a0…$3d96…`（188 B，0600）；输入旧 PIN 2468 留在对话框并被计数，输入 1357 后 `mLockTaskModeState` 由 `LOCKED` 变为 `NONE`（退出 Kiosk）；在设置点「开启 Kiosk」后恢复 `LOCKED`。

## 4. 退出与重新开启 Kiosk

1. 主界面右上角设置 → 设备与系统 →「退出 Kiosk」。
2. 输入当前管理员 PIN →「确认退出」。连续 5 次错误将锁定 30 秒（按钮变 `已锁定（Ns）` 并禁用；错误提示“PIN 不正确，还可尝试 N 次”）。
3. 成功后应用退出 Kiosk；回到设置页可见「已退出限制 · Home 仍为声谈」和「开启 Kiosk」按钮。点「开启 Kiosk」重新进入单应用锁定（`LOCKED`）；重新打开应用也可回到已启用 Kiosk 的主界面。
4. `standalone`/`release` 构建不默认 Kiosk；本手册的默认拒绝、PIN 与冷却仅对 kiosk 启用流程有意义。

## 5. 忘记 PIN / 设备被锁在 Kiosk

UI 不提供绕过或“忘记 PIN”后门，这是设计目标。恢复路径只有持有设备管理权限的运维人员：

- **有 root/设备管理权限（推荐，保留用户数据）**：按第 2 节在私有 config 写入新的明文 `kioskExitPin`（删除旧 `kioskExitPinHash`），force-stop 后重启应用；应用自动迁移成新 hash，再用新 PIN 从设置退出 Kiosk。若同时保留旧 hash 也按第 3 节被新 PIN 覆盖。
- **无 root/管理权限**：只能通过设备恢复出厂设置（Recovery/系统设置；会清除应用数据、Agent 绑定、会话与 Device Owner 授权）清除 Kiosk；不要在未备份时执行。应用内没有恢复入口，也不应添加可被物理接触者利用的入口。
- **被冷却锁定**：等待 30 秒。同一 boot 内以单调时钟截止为准，修改墙钟不能缩短；force-stop/重启应用不会清除已持久化的错误次数/截止。真实重启后应用以墙钟回退且最多 30 秒；由于真机从重启到 `sys.boot_completed=1` 约 40 s，**30 秒冷却通常在重启完成前已到期**，打开退出对话框时会清空过期记录并恢复可输入。
- **不要通过反复错误尝试“试出”PIN**：5 次后固定 30 秒冷却，没有递增惩罚或长期锁定，但会留下持久计数；运维应直接走上述重置流程。
- **同一次开机内真实回拨墙钟（Round 43 真机实测）**：5 次错误锁定 28 s 后，root 关闭自动时间并把系统时钟回拨 1 小时（03:13→18:13 前一日）：guard 墙钟/单调截止均不变，对话框仍 `已锁定（18S）` disabled（实际经过约 4 s，剩余从 28→18 s 继续走，未被延长/解除）；约 30 s 真实时间后按单调截止到期、对话框恢复。**注意审计日志时间戳是墙钟 UTC**，回拨后 `lockout_expired` 记录时间从 19:13Z 跳到 10:14Z（倒退约 1 小时）；审计时间戳不具受信时间。跨真实重启+回拨组合仍未测。
- **跨真实重启的冷却（Round 53 加固 + 真机实测）**：重启后单调时钟失效、墙钟也可能被调到未来使旧截止“过期”，因此**只要 guard 中仍有持久锁定记录，重启后首次检查（打开退出对话框时）会重新装填完整 30 秒单调冷却并持久化**，不再用墙钟截止判定过期；同 boot 内重启应用继续使用递减的单调截止，不能重置。真机流程：临时 PIN 5 次错误锁定 28 s → 改墙钟仍 19 s → `adb reboot`（35.7 s、boot 216；auto_time=0 但设备时间服务恢复真实时间，旧 wall 截止 06:34:40 已过去）→ 自动恢复主界面/Kiosk LOCKED → 打开退出对话框仍 `已锁定（24S）` disabled、guard 重装为 30 s → 约 33 s 后 `确认退出` enabled、guard 清空、审计 `lockout_expired source=tick`。**注意**：首版仅改策略未 re-arm 时出现“重启后永远 30S 不结束”的回归，已修复并保留证据；re-arm 只在重启后首次锁定时检查触发，不在开机时主动运行；审计仍为本地墙钟 UTC 且非单调（首版回归遗留一条无 expired 的 `lockout_active`）。

### 真机重启实测（Round 36，2026-12-22 00:31–00:34，内部设备 DOSMONO T2，boot_count 212→213→214）

- 重启前：5 次错误后 UI 为 `已锁定（28S）`/disabled；`kiosk_guard.xml` 持久化 `wrong_attempts=5`、`lockout_until_wall`（墙钟截止）、`lockout_until_elapsed`（单调截止）、`boot_count=213`。
- `adb reboot` 后：约 41 s 到 `sys.boot_completed=1`；应用自动启动，`MainActivity` resumed、`mLockTaskModeState=LOCKED`，三进程 + 内置 frpc 正常，`DSH-LOCAL` 仍绑定；`kiosk_guard.xml` 在重启后仍保留 5 次错误与旧 boot_count 的截止（证明不是内存态）。
- 打开设置 → 退出 Kiosk：由于墙钟截止早于启动完成时间，对话框显示正常「确认退出」（非锁定），guard 被清空为 `<map />`；随后恢复无 PIN 配置并重启，默认拒绝弹窗出现、guard 保持空。
- 结论：错误计数/截止持久化已由真实重启验证；真实重启不会让 30 秒冷却产生“重启后重新完整 30 秒”的延长；跨真实重启的受信时间/墙钟回拨防护仍不等同于安全时间源（见审计台账未闭环项）。

## 6. 配置备份/恢复注意事项（重要）

- 私有 config 是 **UTF-8 无 BOM** 的小型 JSON。备份请直接读取原始字节，不要使用 Windows PowerShell 5.1 的 `>` 重定向（会把输出转成 UTF-16LE 并带 BOM，应用按 UTF-8 读取会解析失败并回退默认配置）。推荐：
  ```powershell
  & $adb exec-out su -c 'cat /data/data/com.f300.aiptt/files/config.json' | Set-Content -Encoding Byte -Path backup.json
  ```
  或在设备侧 `su -c 'cp config.json /sdcard/config.backup.json'` 后 `adb pull`（原字节）。
- 恢复：把备份 push 到 `/data/local/tmp/`，`su -c 'cp /data/local/tmp/backup.json /data/data/com.f300.aiptt/files/config.json'`，再分别 `su -c 'chown u0_a92:u0_a92 …'`、`su -c 'chmod 600 …'`，然后 force-stop/启动应用；核对 `cat` 输出与原备份一致、权限 0600。
- 若误写入 UTF-16 备份，应用会解析失败（看似“配置丢失”）；重新用 UTF-8 无 BOM 写入正确 JSON 并重启即可恢复。Round 36 测试中曾误用 PowerShell `>` 生成 106 B UTF-16 备份，已识别并改写为 47 B UTF-8 无 BOM 后恢复；最终设备配置为 `{"testMode":true,"fillerEnabled":true}`（0600）。
- 恢复无 PIN 配置后，`kiosk_guard.xml` 可能以空 `<map />` 保留，不影响行为；下一次写入/清理会复用该文件。

## 7. 本地审计日志（Round 37）

- 文件：`/data/data/com.f300.aiptt/files/kiosk_audit.log`（应用私有，`-rw-------` 0600）。只追加、不记录任何 PIN 或输入内容；点击取消/关闭对话框不写日志。
- 格式：每行一条 UTF-8 文本 `<UTC时间>|<event>|<detail>`，时间格式 `yyyy-MM-dd'T'HH:mm:ss.SSS'Z'`（UTC，比本地时间早 8 小时；如本地 01:10 记录为前一日 17:10Z）。`event` 仅保留字母/数字/下划线，`detail` 中的换行/竖线会被替换，长度上限 240 字符；写入失败静默忽略，绝不影响退出/锁定逻辑。
- 事件：
  - `pin_migrated|replaced_existing_hash=false`：首次明文 provision 成功迁移为 hash；`true` 表示轮换覆盖了已有 hash（AppConfig 启动迁移时记录）。
  - `pin_wrong|attempts=N remaining=M`：一次错误 PIN（尚未触发锁定），N 为本次连续错误次数，M 为剩余尝试次数。
  - `lockout_start|seconds=30 attempts=5`：第 5 次错误触发 30 秒冷却（写 guard 后记录）。
  - `lockout_active|remaining_s=30`：进入锁定对话框/触发锁定后的首个 tick 记录一次（fresh 锁定会同时有 `lockout_start` 与 `lockout_active`；force-stop/重启后打开已锁定对话框只记录 `lockout_active`）。
  - `lockout_expired|remaining_s=0 source=tick`：锁定倒计时到期由 tick 恢复；`source=open` 表示打开对话框时 `loadPinGuard()` 发现旧截止已过期并清理。
  - `exit_granted|pin=matched`：正确 PIN 验证通过并退出 Kiosk。
  - `exit_denied|reason=no_pin`：未配置 PIN 时点击退出 Kiosk（默认拒绝）。
- 容量与轮换：最大 **64 KiB**；超过时丢弃最旧的**完整行**，保留最新行（不会留下半行）；以临时文件+rename 写回并保持 0600。
- 查看：`adb shell "su -c 'cat /data/data/com.f300.aiptt/files/kiosk_audit.log'"`；重装/清除应用数据会一并删除该日志；运维可在归档后手动删除/清空文件（应用会在下次事件自动重建）。日志仅在本机，不上传、不写入 logcat。
- Round 37 真机完整轨迹（本地时间 2026-12-22 01:09–01:12，UTC 17:09–17:12，634 B 0600）：
  `exit_denied`（无 PIN）→ `pin_migrated|replaced_existing_hash=false` → 4×`pin_wrong`（attempts 1..4, remaining 4..1）→ `lockout_start` → `lockout_active|remaining_s=30` → 约 30 秒后 `lockout_expired|source=tick` → 输入正确 PIN 后 `exit_granted` → 恢复无 PIN 配置后 `exit_denied`。证据 `round37-kiosk-audit.log`。

## 8. TalkBack 与错误反馈（Round 36）

- 退出 Kiosk 对话框：每次错误 PIN 会设置并主动播报「PIN 不正确，还可尝试 N 次」；触发锁定/打开时已在锁定时播报一次「尝试次数过多，已锁定 N 秒，请稍后再试。」；倒计时只更新视觉文本与按钮，不逐秒播报；到期恢复时播报「已解除锁定，可以重新输入 PIN。」。
- 未做：未在真实 TalkBack 服务下人工听读验证，也未验证不同厂商/语言 TTS 的播报排队；后续仍需无障碍人工验收。

## 9. 安全边界与运维建议

- PIN 为 4–8 位数字，PBKDF2-SHA1 30,000 次 + 16 B 随机盐；hash 在设备私有存储（0600）。4 位 PIN 空间仅 10,000，仍应使用 6–8 位并避免生日/顺序号；5 次后 30 秒固定冷却可被有物理接触者反复尝试，不能替代强认证或硬件安全模块。
- 退出 PIN 是每设备/每配置共享的单一运维 PIN，无逐人凭据、无远程撤销；Round 37 起有本机私有 `kiosk_audit.log`（可被 root/重装清除，非集中式/防篡改审计），离职或交接后按第 3 节立即轮换并归档/清理日志。
- 配置修改需要 root/设备管理权限；没有远程下发或云端恢复通道。请把本文与备份流程纳入运维交接。
