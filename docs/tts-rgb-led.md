# TTS 彩灯律动（F300 全彩 RGB LED）

用户反馈：TTS 播报时，F300 上的 LED 彩灯能否随语音有韵律地切换色彩，像机器人说话一样，利用全彩能力。

## 1. 硬件结论

- 测试机 DOSMONO T2（HYST `tl5086_1_demo`，Android 7.0，`is_support_led=true`、`ro.hyst.charging.led=true`）。
- 指示灯由 Spreadtrum PMIC 的 `sprd-leds-bltc-rgb` 驱动，位于 `/sys/class/leds/{red,green,blue}`（`brightness` 0–255，`0644 system:system`，`max_brightness=255`）。
- 三通道可独立写：`255,0,0`→红、`0,255,0`→绿、`0,0,255`→蓝、`255,255,255`→白，读回一致 → **确为全彩 RGB**，可以混出任意颜色。
- 原厂待机/充电指示为绿色（`0,255,0`）。`red_bl/green_bl/blue_bl` 写入后读回 0，未使用。
- 另有 `on_off/high_time/low_time/rising_time/falling_time` 等硬件呼吸属性。实测对 `red` 写 `on_off=1` 并设置时长后，红色通道会**锁死在 255**，之后写 `brightness=0/10/128`、`on_off=0`、甚至驱动 unbind/bind 都无效，只有重启才恢复。因此本实现**绝不触碰这些属性**，只写 `brightness`，用软件动画实现律动。

## 2. 权限与架构

App（uid 10092，untrusted）不能写 system-owned sysfs，Magisk 也只给 adb shell（uid 2000）授权。因此采用「App 写状态文件 + root 守护进程写 sysfs」：

```
SpeechPlayer.onPlaybackProgress(rms) ──► TtsLedController（守护线程 25 Hz）
        │                                  │
        │                                  ▼
        │                 /data/data/com.f300.aiptt/files/led_state
        │                 "r,g,b,seq\n"（播报中）或 "idle\n"
        │                                  │
        ▼                                  ▼
TtsLedRhythm（纯逻辑：6 色节拍 + 能量包络）   f300_shengtan_led（Magisk root 守护，~25 Hz 轮询）
                                           └► /sys/class/leds/{red,green,blue}/brightness
```

- **App 侧**：`TtsLedController` 在 `speak()` 时启动、播报结束/出错/取消/`onDestroy` 时 `idle()`；`MainActivity.onCreate/onResume`（未播报时）写 `idle`，清理上次崩溃残留。写入失败全部吞掉，不影响 TTS。
- **root 侧**：`flash-kit-kiosk/led-service.sh` 安装为 Magisk 模块 `f300_shengtan_led` 的 `service.sh`，开机 late-start 自动启动；`/data/local/tmp/f300_led_daemon.pid` 记录 PID。
  - 只在 RGB 变化时写 sysfs；`idle`、文件缺失/为空、或 `seq` 超过约 2.4 秒不前进（App 被强杀）时恢复原厂绿色 `0,255,0`。
  - 校验字节范围与 seq；读到半截写入时保持上一帧。
  - 启动时若没有状态文件，只保持绿色，不改变原厂行为。
- **Kiosk 刷机包**：`configure-device.sh`（kiosk 模式）创建模块并立即启动；development 模式写 `disable`、杀守护进程并恢复绿色。`flash.ps1` 推送 `config/led-service.sh` 并在刷写后清理；`tools/build_flash_kit.py` 将其复制进 kiosk kit。`dist/F300-ShengTan-flash-kit` 与 `dist/F300-ShengTan-kiosk-kit` 的 config/flash.ps1 已同步。
- **开关**：设置 → 离线播报 → 「TTS 彩灯律动」默认开启（`AppPreferences.tts_led_reactive`，ui prefs）。关闭后播报不写活动帧，保持绿色指示灯；下一次播报生效。设置页的「试听中英混读」不驱动彩灯，实际回复播报（自动朗读/点按重播）才会驱动。

## 3. 律动设计（`TtsLedRhythm`）

- **六色机器人色板**：青 `(0,229,255)` → 天蓝 `(41,121,255)` → 紫 `(124,77,255)` → 洋红 `(255,45,149)` → 琥珀 `(255,170,0)` → 青柠 `(0,230,118)`，覆盖红/绿/蓝三主色，充分利用全彩能力。
- **节拍切换**：每 **180 ms** 一拍切到下一个色；每拍开头 22% 内快速交叉淡化，其余时间保持该色（阶梯式「机器人」节奏，而非连续彩虹扫动）。
- **能量包络**：`brightness = (0.15 + 0.85 × 平滑能量) × 拍内脉冲(1.0→0.72)`。能量来自 `SpeechPlayer` 的真实 AudioTrack RMS；由于 TTS 的 RMS 绝对值较小（约 0.1–0.15），使用**相对近期语音峰值的自动增益**（`MIN_PEAK=0.0005`、`PEAK_DECAY=0.97/帧`、attack 0.62、release 0.16、450 ms 无新能量视为停顿）：响的音节冲到高亮、停顿降到微光，整句有「说话—换色—呼吸」的韵律。
- **收尾**：播报结束立即恢复绿色待机；App 崩溃/被杀由守护进程 ~2.4 s 看门狗兜底。

## 4. 验证

- **单元测试**：`TtsLedRhythmTest` 5 项：六色互异且覆盖红/绿/蓝主色与高亮通道；拍内色相稳定、下一拍切换；响度越大越亮、静音为微光；attack/release 包络；全字节范围与 reset。全量 JVM **44 suites / 187 tests / 0 failures**；bridge 22/22；gate 43/43。
- **守护进程直测**（root 写状态文件）：红/蓝/绿/琥珀/洋红逐帧生效；`idle` 立即恢复绿；活动帧停更 3.2 s 后看门狗恢复绿。
- **真机主界面真实 TTS 重播**（加载真实 DSH 会话 4 条历史，点按回复卡「实时续聊验证通过。」）：F300Playback `rms=0.152`/`0.125`；20 Hz 采样到 **51–57 种活动 LED 颜色**，状态帧 `max r/g/b` 达 `241/217/242`、`251/200/245`，亮帧示例：青 `(0,217,242)`、亮青 `(0,223,249)`、天蓝 `(29,135,234)`、紫 `(95,59,196)`、琥珀 `(241,128,38)`、绿 `(0,164,84)`；结束后回到 `0,255,0`。证据：`verification/audit-2026-12-21/round65-led-main-replay.log`、`round65-led-afterboot-auto.log`。
- **重启自启动**：最终 kiosk 安装后两次重启（boot_count 219→220→221）；最终开机 `pidfile=357`，`/proc/357/cmdline = sh /data/adb/modules/f300_shengtan_led/service.sh --daemon`，LED 绿色待机；随后真实重播再次驱动彩灯（52 种颜色、17 个高亮帧）并自动恢复绿色。
- **最终产物**：kiosk `88e6e09d…d98b5`（297,235,463 B / 283.47 MB）；设备拉回 SHA-256 与 dist 一致，安装 `2026-12-22 15:59:37`；主进程 1133 + asr 1507 + tts 1521 + frpc 1561；MainActivity resumed、Kiosk LOCKED、visitor `/health` ok/v1.2.0；`ui.xml` 保留 light/xlarge/kiosk_enabled；audit 2,241 B、agents 809 B、config 47 B 保留。

## 5. 边界

- LED 需要 Kiosk 刷机包的 Magisk 模块 `f300_shengtan_led`（root 守护）；未装模块/无 root 的设备上 App 仅写状态文件，无 LED 变化，TTS 不受影响。**非 root 设备无法控制该 PMIC 指示灯**（系统未暴露可用 lights 服务/HAL 给第三方 App）。
- 测试机的模块为按 `configure-device.sh` 等价手工安装（`/data/adb/modules/f300_shengtan_led/{service.sh,module.prop}`），并已验证开机自启动；完整重刷/恢复开发模式流程的 LED 分支尚未走一遍。
- 设置页「试听中英混读」不驱动彩灯（其 UI 线程试听路径未触发 playback meter 回调）；实际回复播报（自动/重播）驱动。如需试听也亮灯，可后续单独为试听增加合成节奏或修正预览回调。
- 物理灯效（实际亮度/观感）无法在本环境拍照；以上为 sysfs 读回 + App 帧流 + 真实 RMS 遥测的验证。若觉得整体过亮/过暗，可调 `TtsLedRhythm` 的 `SILENCE_FLOOR`、脉冲幅度或色板。
- 守护进程空闲时仍以 25 Hz 轻量轮询（每 40 ms 一次 read+sleep）；TTS 期间另有 App 侧 25 Hz 写帧。未单独测功耗。
- 测试中 `on_off` 实验曾锁死红色，经重启恢复（boot_count 219→221 含本轮验证重启）；最终状态正常。手工直测曾创建 root 所有的 `led_state` 导致 App 写失败，已删除并由 App 重建为自身 uid；生产守护只读该文件，不会发生此问题。
