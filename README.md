# 声谈 · F300 AI PTT

面向汉王 F300 的单一用途 AI 语音客户端。针对 Android 7.0、ARMv7、480×800 小屏设计，中文语音识别与语音合成全部在本机运行；只有用户明确确认后的文字才会发送给兼容 OpenAI Chat Completions 的接口。

## 交互原则

- 主界面采用 IM 聊天气泡；上方是对话，下方是始终可见的草稿输入框。
- 按住 PTT 录音，松开后识别到光标位置，**绝不自动发送**；框选文字后重说会替换选区。
- 点按输入框可移动光标或框选文字，系统输入法保持关闭，修改仍使用语音。
- A 键删除选中的文字；无选区时删除光标前一个字符。误删和语音修改均可撤销。
- B 键明确发送当前草稿；识别、插入和删除都不会触发请求。
- 短录音保护、操作去抖、空识别保护和新建对话二次确认避免误操作。
- 专用版通过 Device Owner 白名单进入系统级锁定任务；开机启动前台语音服务，异常进程退出后自动恢复。普通开发版仍按需使用 Android 原生屏幕固定。
- 无真实 AI 配置时可开启本机测试模式；测试回复始终以“本机测试回复，不是 AI 内容。”开头。

## 设备与依赖

- Android 7.0（API 24）或更高版本
- `armeabi-v7a`
- 建议至少 2 GB RAM；0.3.x 集成 Piper 英文模型后的调试 APK 约 380 MB
- JDK 17、Android SDK 35、Build Tools 35.0.0
- Gradle 8.9（使用仓库内 wrapper）

离线引擎使用 sherpa-onnx 2.0.4 Kotlin 绑定和 ARMv7 原生库。ASR 使用 Paraformer 中文 int8 模型。自 0.3.0 起 ASR、TTS 分别是 `:asr`、`:tts` 独立进程的前台服务，由开机广播启动预热，App 仅通过 AIDL/Binder 调用；播放仍在 UI 进程的低延迟音频线程。0.3.2 起中文由 Matcha + Vocos 合成，英文片段由 Piper `en_US-lessac-low` 合成；Piper 模型与紧凑英文词典在 `:tts` 服务中常驻内存。来源及许可说明见 `THIRD_PARTY_NOTICES.txt`。

## 低性能设备调度

- F300 是四核 Cortex-A7 同构 CPU，不使用大小核假设。ASR 与 TTS 固定使用四个推理线程，避免系统空闲热插拔时 `availableProcessors()` 误报单核；普通 interactive 调度下已验证，无需长期锁定性能模式。
- App 启动不再等待模型：`:asr`、`:tts` 在后台预热，界面立即进入对话；服务未就绪时按 PTT 只显示非阻塞提示。标点模型在 ASR 服务中后台预热。
- 离线 Paraformer 的实时预览覆盖从录音开始到当前的完整音频并自动换行滚动；松开 PTT 后仍对完整录音做最终识别。实时文字只在预览阶段计算，长录音的耗时会随音频长度增加。
- 界面图标统一使用 Material Icons Round 字体图标；设置与按键说明共用 `AppPage` / `AppTokens` 页面框架，空闲就绪横幅不占空间。
- 全界面圆角统一由 `AppShape` 管理，采用 Material 3 圆角尺度 4/8/12/16/28 dp 与 full 胶囊：设置卡片、输入区、引导卡和转写卡为 16dp；消息气泡为 16dp；输入框为 12dp；提示条为 12dp；按钮、标签和圆形图标按钮为 full；28dp 只用于按键示意图机身和特殊大形状。
- 两套主题的卡片、控件、气泡与文字均经过 WCAG 对比度约束测试：瓷韵白使用更深的天蓝—薄荷渐变、白卡片和蓝灰控件填充；星夜黑使用更深背景、抬亮的蓝黑卡片与独立浮层色，避免卡片与背景融在一起。
- Matcha 使用原生句批回调输出，容量为 2 的有界内存队列提供背压；每次回复共用一条 16 kHz AudioTrack，仅在最后排空一次。该机制是句级流水，不是帧级实时流式；长回复是否欠载以真机报告为准。
- 录音和播放线程使用音频优先级，AI 网络与标点预加载使用后台优先级。最长 60 秒的 PCM 与模型保留在内存，冷对话记录仍使用现有文件存储，不把热点 PCM 或模型主动换出到闪存。

Matcha 真机分项与播放报告保存在 `verification/device-candidates/`。报告记录首音时间、逐句合成耗时和 AudioTrack 欠载，不把测试完成等同于零停顿，也不代表主观听感验收。

本机实测未采用 XNNPACK 或动态 INT8：前者在这台 ARMv7 设备上更慢，后者初始化略快但推理更慢。C++ 词典预分配候选没有缩短启动，同样已拒绝；正式版继续使用四线程 CPU。

0.2.2 采纳了 NEON/FFT 运行库候选：ONNX Runtime 1.28.2 换为本机裁剪源码构建（合入 MLAS `sgemm_3x16` NEON 内核补丁，仅提供 CPU 执行，Nnapi/WebGpu/Xnnpack 符号存在但无实际功能），kaldi-native-fbank 的 rfft 改为初始化时一次性创建 FFT plan。相同条件（4 线程 CPU、noiseScale=0、交替各 2 轮×3 重复）的真机基准中，Matcha 波形哈希逐位一致，分项合计中位数从 6301 ms 降至 5471 ms（−13.2%）：声学模型 3932→3544 ms（−9.9%）、Vocos 声码器 2244→1871 ms（−16.6%）、ISTFT 后处理 111→42 ms（−62%）。数据与产物指纹见 `verification/device-candidates/matcha-neon-1.28.2-final-comparison.json`。构建源码与复现脚本见 `tools/native/`。

## 构建

```bash
./gradlew testDebugUnitTest assembleDebug
```

Windows 可使用：

```bat
gradlew.bat testDebugUnitTest assembleDebug
```

调试 APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。为消除测试包与正式包的设备所有者/Kiosk 调度差异，0.3.16 起调试包、Kiosk 包和仪器测试目标统一使用正式应用 ID `com.f300.aiptt`；仪器测试包为 `com.f300.aiptt.test`。测试机只需保留这一套包，不再安装 `.candidate` 候选包。

普通版刷机包使用 `./gradlew assembleStandalone` 生成的全包名、非 Kiosk 调试签名 APK（`app/build/outputs/apk/standalone/app-standalone.apk`，应用 ID `com.f300.aiptt`）；专用 Kiosk 刷机包使用 `./gradlew assembleKiosk` 生成的 `app/build/outputs/apk/kiosk/app-kiosk.apk`（同样为 `com.f300.aiptt`，默认开启 Kiosk）。

## 配置 AI 接口

将 `config.example.json` 复制到设备的以下位置，并重命名为 `config.json`：

```text
/sdcard/Android/data/com.f300.aiptt/files/config.json
```

填写 `baseUrl`、`apiKey` 和 `model`，并将 `testMode` 设为 `false`。`baseUrl` 通常为服务接口的 `/v1` 根地址，不要包含 `/chat/completions`。请通过安全渠道保存密钥，不要将真实 `config.json` 提交到仓库。

实体键值：PTT = F9（139，扫描码 88）、A = F10（140）、B = F11（141）。原厂系统会在应用收到事件前把 F12 转为虚拟 BACK，因此 `system-config/Vendor_0001_Product_0001.kl` 将 PTT 的扫描码 88 改为 F9；应用默认配置同步使用 F9。可在配置文件的 `keys` 中调整。

Root 设备通过 Magisk 模块安装，不写原厂系统分区：将 `system-config/module.prop` 放到 `/data/adb/modules/f300_ptt_keylayout/module.prop`，将键位表放到该模块的 `system/usr/keylayout/Vendor_0001_Product_0001.kl`，重启后生效。删除 `/data/adb/modules/f300_ptt_keylayout` 并重启即可恢复。

## 测试与验证状态

桌面测试覆盖光标插入、选区替换、逐字删除、Unicode 字符、空输入、请求体、历史上限、HTTP 错误、PCM 转换、采样率归一、峰值与防爆音处理、识别滑窗，以及有界流水线的并行、预缓冲、背压、取消和异常传播。

设备测试使用真实 ARMv7 引擎、官方中文测试音频和真实 Activity，覆盖 ASR、TTS、AudioTrack 播放，以及输入框插入、选区替换、A 删除、撤销、B 发送和新建对话取消。运行方式：

```bash
./gradlew testDebugUnitTest assembleDebugAndroidTest
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r com.f300.aiptt.test/androidx.test.runner.AndroidJUnitRunner
```

当前普通版与 Kiosk 版各有 56 项桌面单测通过；设备回归包括官方中文音频识别、Matcha 离线合成、连续中文与中英混读、播放取消和 IM 输入框编辑。F9／F10／F11 已通过系统按键注入回归，实体键和真实麦克风已完成初步手工验证。真实 AI 服务需在用户提供有效接口配置后验证；连续播报与英文音色仍建议由使用者做最终听感验收。

## 0.2.1 Kiosk 与常驻修正

专用版使用 Device Owner 管理的 `LOCKED` 任务，不再把普通 `PINNED` 屏幕固定当作 Kiosk 完成。设备已有系统账号时，保留账号，通过 `dpm set-active-admin` 和 root 写入可恢复的 Device Owner 标记。前台语音服务支持开机启动、`START_STICKY` 异常恢复和任务移除恢复；主动退出 Kiosk 会停止服务并解除锁定。

Android 7 即使在锁定任务中仍可能通过边缘手势显示瞬时系统栏。专用刷机包使用可恢复的 Magisk 启动模块将上下装饰区域移出屏幕，同时保留 SystemUI、ADB、Root、音量与 USB 功能。`KioskInstrumentedTest` 覆盖真实锁定状态、最近任务与状态栏手势、前台服务启停和恢复；另已在 F300 上完成重启及强制终止进程后的恢复验证。ADB `force-stop` 是显式开发停止操作，不属于普通崩溃恢复承诺。

专用版 `MainActivity` 声明 `directBootAware`，避免系统开机时先进入 `FallbackHome` 而短暂露出旧桌面壁纸。用户解锁前只显示不读取用户存储的声谈安全启动页；收到 `ACTION_USER_UNLOCKED` 后才加载配置、会话和语音模型。开发版保持原有启动行为。

## 发布说明

当前交付为调试构建，不是应用商店发布包。模型再分发权限未由本项目独立担保；公开或商业分发前，请自行审查上游模型与数据集条款。源码包不包含本地密钥、JDK、Android SDK、Gradle 缓存或构建输出。
