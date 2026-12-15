# 声谈 · F300 AI PTT

面向汉王 F300 的单一用途 AI 语音客户端。针对 Android 7.0、ARMv7、480×800 小屏设计，中文语音识别与语音合成全部在本机运行；只有用户明确确认后的文字才会发送给兼容 OpenAI Chat Completions 的接口。

## 交互原则

- 主界面采用 IM 聊天气泡；上方是对话，下方是始终可见的草稿输入框。
- 按住 PTT 录音，松开后识别到光标位置，**绝不自动发送**；框选文字后重说会替换选区。
- 点按输入框可移动光标或框选文字，系统输入法保持关闭，修改仍使用语音。
- A 键删除选中的文字；无选区时删除光标前一个字符。误删和语音修改均可撤销。
- B 键或触屏“发送”明确发送当前草稿；识别、插入和删除都不会触发请求。
- 短录音保护、操作去抖、空识别保护和新建对话二次确认避免误操作。
- 无真实 AI 配置时可开启本机测试模式；测试回复始终以“本机测试回复，不是 AI 内容。”开头。

## 设备与依赖

- Android 7.0（API 24）或更高版本
- `armeabi-v7a`
- 建议至少 2 GB RAM；当前调试 APK 约 206 MB
- JDK 17、Android SDK 35、Build Tools 35.0.0
- Gradle 8.9（使用仓库内 wrapper）

离线引擎使用 sherpa-onnx 2.0.4 官方 Kotlin 绑定和 ARMv7 原生库。ASR 使用 Paraformer 中文 int8 模型，TTS 使用 VITS Icefall AISHELL3 模型。来源及许可说明见 `THIRD_PARTY_NOTICES.txt`。

## 低性能设备调度

- F300 是四核 Cortex-A7 同构 CPU，不使用大小核假设。ASR 与 TTS 固定使用四个推理线程，避免系统空闲热插拔时 `availableProcessors()` 误报单核；普通 interactive 调度下已验证，无需长期锁定性能模式。
- 离线 Paraformer 的预览只解码最近 4 秒，松开 PTT 后始终对完整录音做最终识别；标点模型独立后台加载，不阻塞对话界面启动。
- 中文 TTS 使用原生回调边合成边输出，容量为 2 的有界内存队列提供背压；每次回复共用一条 AudioTrack，仅在最后排空一次。中文 8 kHz 与英文 16 kHz 统一为 16 kHz 输出，中英混读仅在开播前预缓冲两块。
- 录音和播放线程使用音频优先级，AI 网络与标点预加载使用后台优先级。最长 60 秒的 PCM 与模型保留在内存，冷对话记录仍使用现有文件存储，不把热点 PCM 或模型主动换出到闪存。

相同测试回复的真机对照中，旧链路首次出声为 7.172 秒、总耗时 13.805 秒，并有约 1.825 秒句间空隙；当前链路首次出声为 3.356 秒、总耗时 7.446 秒，中文与中英混读测试均未检测到音频欠载。原始结果保存在 `verification/speech-pipeline-before.json` 和 `verification/speech-pipeline-final.json`；这些数据不代表主观听感验收。

## 构建

```bash
./gradlew testDebugUnitTest assembleDebug
```

Windows 可使用：

```bat
gradlew.bat testDebugUnitTest assembleDebug
```

调试 APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。

## 配置 AI 接口

将 `config.example.json` 复制到设备的以下位置，并重命名为 `config.json`：

```text
/sdcard/Android/data/com.f300.aiptt/files/config.json
```

填写 `baseUrl`、`apiKey` 和 `model`，并将 `testMode` 设为 `false`。`baseUrl` 通常为服务接口的 `/v1` 根地址，不要包含 `/chat/completions`。请通过安全渠道保存密钥，不要将真实 `config.json` 提交到仓库。

实体键值：PTT = F9（139，扫描码 88）、A = F10（140）、B = F11（141）。原厂系统会在应用收到事件前把 F12 转为虚拟 BACK，因此 `system-config/Vendor_0001_Product_0001.kl` 将 PTT 的扫描码 88 改为 F9；应用默认配置同步使用 F9。可在配置文件的 `keys` 中调整。

Root 设备通过 Magisk 模块安装，不写原厂系统分区：将 `system-config/module.prop` 放到 `/data/adb/modules/f300_ptt_keylayout/module.prop`，将键位表放到该模块的 `system/usr/keylayout/Vendor_0001_Product_0001.kl`，重启后生效。删除 `/data/adb/modules/f300_ptt_keylayout` 并重启即可恢复。

## 测试与验证状态

桌面测试覆盖光标插入、选区替换、逐字删除、Unicode 字符、空输入、请求体、历史上限、HTTP 错误、PCM 转换、8→16 kHz 重采样、识别滑窗、播放分段，以及有界流水线的并行、预缓冲、背压、取消和异常传播。

设备测试使用真实 ARMv7 引擎、官方中文测试音频和真实 Activity，覆盖 ASR、TTS、AudioTrack 播放，以及输入框插入、选区替换、A 删除、撤销、B 发送和新建对话取消。运行方式：

```bash
./gradlew testDebugUnitTest assembleDebugAndroidTest
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r com.f300.aiptt.test/androidx.test.runner.AndroidJUnitRunner
```

当前 52 项桌面单测通过；设备回归包括官方中文音频识别、离线合成、连续中文与中英混读、播放取消、系统音频播放和 IM 输入框编辑。F9／F10／F11 已通过系统按键注入回归，实体键和真实麦克风已完成初步手工验证。真实 AI 服务需在用户提供有效接口配置后验证；连续播报与英文音色仍建议由使用者做最终听感验收。

## 发布说明

当前交付为调试构建，不是应用商店发布包。模型再分发权限未由本项目独立担保；公开或商业分发前，请自行审查上游模型与数据集条款。源码包不包含本地密钥、JDK、Android SDK、Gradle 缓存或构建输出。
