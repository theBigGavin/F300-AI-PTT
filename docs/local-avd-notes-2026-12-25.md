# 本机 AVD 尝试记录（2026-12-25，为 F300 被拿走后的持续调试）

## 结论（当前阻塞）

F300 物理机拿走后，本机 AVD 仍**不能直接运行声谈 kiosk APK**，原因：

1. 已安装最新 Android Emulator `37.3.10`（`.toolchain\android-sdk\emulator\emulator.exe`）与 ARM 系统镜像：
   - `system-images;android-24;default;armeabi-v7a`
   - `system-images;android-24;default;arm64-v8a`
   - 已创建 AVD：`F300_API24`（armeabi-v7a）与 `F300_API24_ARM64`（arm64-v8a），均配置 480×800 / density 240。
2. 在本机 Windows x64 上启动均被 emulator 37.3.10 拒绝：
   - armeabi-v7a：`FATAL | CPU Architecture 'arm' is not supported by the QEMU2 emulator, (the classic engine is deprecated!)`
   - arm64-v8a：`FATAL | QEMU2 emulator does not support arm64 CPU architecture`
   - 虽然 `emulator\qemu\windows-x86_64` 下有 `qemu-system-aarch64.exe` / `qemu-system-armel.exe`，当前 launcher 不接受 ARM guest。
3. 声谈 APK 仅打包 `armeabi-v7a` 原生库（`libonnxruntime.so`、`libsherpa-onnx-*.so`），x86_64 系统镜像无法运行 ASR/TTS 原生引擎；没有 x86_64 原生库构建。

## 可行路线（待后续轮次）

- **路线 A（最快，仅 UI/UX 调试）**：做 x86_64 debug 变体——要么为 ONNX Runtime / sherpa-onnx / piper 等提供 x86_64 原生库；要么做一个「UI-only debug flavor」跳过/桩化 ASR/TTS 原生加载（仅用于布局、Markdown、A2UI、进度气泡、WiFi 页面等界面开发，不用于真机语音验证）。配合 `system-images;android-24;default;x86_64` 或 API 30 x86_64 AVD。
- **路线 B**：寻找仍支持 ARM guest 的旧版 Android Emulator（37.3.10 之前的版本；当前 sdkmanager 仓库只列 37.3.10/37.4.5），用它跑已创建的 `F300_API24`/`F300_API24_ARM64`；ARM 全软件模拟会很慢，但可用于无 F300 时的界面/流程调试。
- **路线 C**：用 Android 11+ x86_64 镜像的 ARM 翻译层运行 armeabi-v7a 应用（需实测；本应用依赖 ONNX/sherpa 原生库，兼容性未知）。

## 已安装/已创建（保留供后续使用）

- SDK：`F300-AI-PTT\.toolchain\android-sdk`
- Emulator：`emulator\emulator.exe`（37.3.10）
- 系统镜像：`system-images\android-24\default\armeabi-v7a`、`arm64-v8a`
- AVD：`%USERPROFILE%\.android\avd\F300_API24.avd`、`F300_API24_ARM64.avd`
- 启动日志：`F300\.cache\r144-avd-emulator*.log`、`r144-avd-arm64-emulator*.log`
- 备注：安装/尝试 AVD 与 clean clone 并行进行，R143 干净克隆构建耗时 11m11s（比平时 4–5 分钟慢，疑与镜像下载/解压/模拟器尝试争用 CPU 有关），但无停摆、无人工干预、最终六项匹配。

> 物理 F300 仍在时继续用真机做原生语音、Kiosk、OTA、审计与隧道验证；AVD 适合补位做 UI/UX 快速迭代。
