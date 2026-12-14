# 声谈 · F300 AI PTT

面向汉王 F300 的单一用途 AI 语音客户端。针对 Android 7.0、ARMv7、480×800 小屏设计，中文语音识别与语音合成全部在本机运行；只有用户明确确认后的文字才会发送给兼容 OpenAI Chat Completions 的接口。

## 交互原则

- 按住 PTT 录音，松开后先识别为草稿，**绝不自动发送**。
- A 键确认，B 键修改，长按 B 请求放弃；删除和放弃仍需二次确认。
- 替换、追加和删除均先显示修改前后预览，支持取消和撤销。
- 修改和追加也使用语音输入，不依赖输入法。
- 短录音保护、操作去抖、长按判定和空识别保护避免误操作。
- 无真实 AI 配置时可开启本机测试模式；测试回复始终以“本机测试回复，不是 AI 内容。”开头。

## 设备与依赖

- Android 7.0（API 24）或更高版本
- `armeabi-v7a`
- 建议至少 2 GB RAM；APK 约 140 MB
- JDK 17、Android SDK 35、Build Tools 35.0.0
- Gradle 8.9（使用仓库内 wrapper）

离线引擎使用 sherpa-onnx 2.0.4 官方 Kotlin 绑定和 ARMv7 原生库。ASR 使用 Paraformer 中文 int8 模型，TTS 使用 VITS Icefall AISHELL3 模型。来源及许可说明见 `THIRD_PARTY_NOTICES.txt`。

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

默认软件键值：PTT = F9（139）、A = F10（140）、B = F11（141）。可在配置文件的 `keys` 中调整。

## 测试与验证状态

桌面测试覆盖草稿状态机、修改预览、取消、撤销、删除、空输入、请求体、历史上限、HTTP 错误和 PCM 转换。

设备测试使用真实 ARMv7 引擎、官方中文测试音频和真实 Activity，覆盖 ASR、TTS、AudioTrack 播放及完整草稿交互。运行方式：

```bash
./gradlew testDebugUnitTest assembleDebugAndroidTest
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r com.f300.aiptt.test/androidx.test.runner.AndroidJUnitRunner
```

在汉王 F300 上已验证 19 项桌面单测、官方中文音频识别、离线合成及系统音频播放、草稿编辑和明确标注的测试回复链路。F9／F10／F11 的软件映射已通过系统按键注入验证，但三个实体键及真实用户麦克风对话仍需人工验收。真实 AI 服务需在用户提供有效接口配置后验证。

## 发布说明

当前交付为调试构建，不是应用商店发布包。模型再分发权限未由本项目独立担保；公开或商业分发前，请自行审查上游模型与数据集条款。源码包不包含本地密钥、JDK、Android SDK、Gradle 缓存或构建输出。
