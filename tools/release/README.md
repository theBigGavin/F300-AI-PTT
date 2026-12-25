# 发布更新清单签名工具

> **⚠️ 设备操作警告（2026-12-23）**：**禁止在该 DOSMONO T2 设备上运行 app instrumentation（androidTest APK / `am instrument`）**。Round 100 运行已有 TTS 测试后触发 ROM InstrumentationWatcher/system_server 崩溃，设备从 ADB/USB 失联且未自动恢复；恢复后运行 `tools/release/recover_after_instrumentation.ps1 -Apply` 清理测试包/WAV 并核验。详见 `docs/incident-2026-12-23-instrumentation-crash.md`。
>
> **2026-12-24 复核补充**：① 需要启动 `MainActivity` 的 UI 类仪器测试在本 ROM 已整体不可用（`ActivityScenario.launch` 必 45 s 超时；曾通过的 `SendCancelInstrumentedTest` 今天同样失败于 line 86；不启动 Activity 的 `ConversationVaultInstrumentedTest` 仍 `OK (1 test)`；force-stop 后重试无变化）——`DeleteRepeatInstrumentedTest` 已改为 `Assume.assumeNoException` 跳过，真机 `OK (2 tests)`（两项跳过，elapsed 103 s）；UI 仪器测试真跑需换无 lock-task 设备。② **`recover_after_instrumentation.ps1 -Apply` 不会自动重开 Kiosk**：instrumentation 后实测 `kiosk_enabled=false`、`mLockTaskModeState=NONE`，须手工：设置入口 427,77 → 下滑 → 「开启 Kiosk」`[367,396][448,457]`（tap 407,426）→ 确认「Kiosk 正在运行 · 单应用锁定」且 `mLockTaskModeState=LOCKED` → 返回 50,45。③ `dpm list-owners` 在该 ROM 不是有效命令，勿据此判定 Device Owner。④ instrumentation 会在 dropbox 产生 `system_server_wtf`（非 crash）；因为 dropbox 已达 1000 条轮换上限，历史 `system_server_crash` 计数会随轮转下降（42→41），**不能据此判断崩溃减少**，应以 `boot_id` 未变 + 无新 crash 条目为准。⑤ release androidTest 没有 `:app:assembleReleaseAndroidTest` 任务，须先 `:app:assembleDebugAndroidTest`，再用发布密钥 `apksigner` 重签 debug androidTest APK（`build_release.ps1` line 31/50–60 即此逻辑）。


`sign_update_manifest.py` 用离线发布私钥为声谈更新清单生成 `signature`；App 用内置的 **CN=F300 ShengTan Release** RSA-2048 公钥（`UpdateSigning.RELEASE_PUBLIC_KEY_PEM`，证书 SHA-256 `238906f6…c252ed`）验证。公钥不是秘密；**私钥必须离线保管，禁止提交、发聊天或上传构建机**。

## 清单字段与签名范围

```json
{
  "versionCode": 32,
  "versionName": "0.4.0",
  "apkUrl": "https://updates.example.com/F300-ShengTan-0.4.0-kiosk.apk",
  "sha256": "<64 位小写 APK SHA-256>",
  "size": 296800409,
  "notes": "更新说明（最多 300 字符参与签名）",
  "signature": "<base64(SHA256withRSA(canonical_payload))>"
}
```

规范载荷（UTF-8，LF 分隔，无尾随换行；与 `UpdateSigning.canonicalPayload` 一致）：

```text
f300-update-v1
<versionCode>
<versionName.trim()>
<apkUrl.trim()>
<sha256.trim().lowercase()>
<size>
<notes.trim() 的前 300 个字符>
```

`apkUrl` 可为绝对 URL 或相对于清单 URL 的路径；签名覆盖清单里的原始 `apkUrl` 字符串。App 额外要求：

- 清单 URL 与最终 APK URL 必须是 **HTTPS**；仅 `127.0.0.1`/`localhost`/`[::1]` 允许 HTTP（本地测试）。系统 `network_security_config` 同时禁止远程明文。
- 缺少签名、签名无效、任何签名字段被改动、使用非发布密钥签名，均拒绝（`更新清单签名验证失败`）。
- 下载后仍校验 `size`、`sha256`、包名与 `versionCode`；签名不替代这些检查。

## 签名步骤（离线发布机）

从现有 PKCS12 发布密钥库临时导出私钥（只在离线机、受控目录操作；完成后删除临时文件）：

```bash
# 需要 openssl 与 Java keytool；密码从受控渠道输入，不要写进脚本/仓库
keytool -importkeystore -srckeystore .keystore/f300-release.jks -srcstoretype PKCS12 \
  -destkeystore /secure/offline/f300-release.p12 -deststoretype PKCS12
openssl pkcs12 -in /secure/offline/f300-release.p12 -nocerts -nodes -out /secure/offline/release-private.pem
```

生成并签名：

```bash
python tools/release/sign_update_manifest.py \
  --manifest deploy/update/update-manifest-unsigned.json \
  --key /secure/offline/release-private.pem \
  --public-key /secure/offline/release-public.pem \
  --out deploy/update/update-manifest.json
```

`--public-key` 可选用发布公钥自校验签名。**仓库里没有** `deploy/update/release-public.pem`（公钥是内置在 App 的 `UpdateSigning.RELEASE_PUBLIC_KEY_PEM`）；需要公钥文件时从证书导出（不是从私钥推导）：`keytool -exportcert -alias f300 -keystore .keystore/f300-release.jks -file release-cert.der` → `openssl x509 -inform der -in release-cert.der -noout -pubkey -out release-public.pem`（R123 用 `keytool` + Git 自带 `C:\Program Files\Git\usr\bin\openssl.exe` 实际操作通过；导出物放在受控临时目录并在完成后删除，勿入库）。证书 SHA-256 应为 `238906f6…c252ed`（与 `UpdateSigning.RELEASE_PUBLIC_KEY_PEM` 一致）。成功后把**已签名清单**与 APK 上传到 HTTPS 更新源，并在设备私有 `config.json` 填 `updateUrl`（首次可用外部 `config.json` 导入，导入后外部副本被删除）。

## 已入库示例

- `deploy/update/update-manifest-0.4.0.example.json`：用真实发布密钥签名的格式示例；`apkUrl` 主机为占位 `updates.example.invalid`，`sha256`/`size` 为 0.4.0 kiosk 实际值，**不是可用更新源**。
- `app/src/test/resources/update-manifest-0.4.0.example.json`：同一文件的测试副本；`StatusAndUpdateTest.productionReleaseKeyVerifiesManifestSignedByMaintainerTool` 用内置生产公钥验证该签名，并断言篡改 `versionCode` 后拒绝。

## 当前边界

- 已实现并单测：清单签名验证、嵌入真实发布公钥、拒绝未签名/篡改/错误密钥/非 HTTPS（回环除外）、下载后哈希/大小/版本检查代码保留。
- **Round 38 回环 OTA 实测**：本地 HTTP（`adb reverse` 127.0.0.1:18080）+ 临时发布私钥签名的 0.4.1-test/33 更新清单（签完删除私钥，测试包不交付）。应用验签清单→“发现新版本”→下载 297,235,399 B（33 s）→SHA-256/大小校验→调起 `com.android.packageinstaller/.PackageInstallerActivity` 全部通过；**DOSMONO T2 厂商 PackageInstaller 以 `hyst app not in white list,not allow install!!!!!!` 拒绝安装**，安装未完成（已安装仍 32）。修复安装器返回后仍显示“正在打开系统安装界面”的误导文案为“系统安装未完成”并真机复验。`adb install -r` 测试 33 成功且保留 Kiosk/config/vaults；降级 32 被拒（`INSTALL_FAILED_VERSION_DOWNGRADE`），故官方构建号升至 **34**（versionName 0.4.0），`verify_release_artifacts.py` 版本断言同步为 34；后续更新清单 versionCode 必须 >34。证据：`round38-ota-e2e.json`、`round38-signed-update-manifest.json`、`round38-installer-blocked.log`、`round38-install-downgrade-logs.txt`。
- **未做**：真实 HTTPS 更新服务器/TLS/CDN、真实 F300/OEM 上应用驱动安装（测试机被厂商白名单拦截）、Device Owner 静默安装路径、灰度/回滚/签名轮换；当前更新源仍为空；旧版本 App（<0.4.0 Round 6）不验证签名，升级到本版前无法靠签名防旧清单；发布私钥备份/移交/轮换流程仍为运维待办。

## 发布物门禁脚本（verify_release_artifacts.py）

在把 `dist/F300-ShengTan-<version>/` 交给任何人之前运行：

```powershell
python tools\release\verify_release_artifacts.py --json-out verification\audit-2026-12-21\round34-release-gate-final.json
```

脚本只依赖 Python 标准库、`.toolchain/android-sdk/build-tools/35.0.0/{aapt.exe,lib/apksigner.jar}` 与 `.toolchain/jdk17/bin/java.exe`（可用 `--dist/--sdk/--java` 覆盖）。**43 项检查**（全部通过才 exit 0）：

1. `SHA256SUMS.txt` 与目录内实际 APK 集合完全一致，且每个 APK 哈希匹配（6 个 APK）。
2. kiosk/standalone/release/debug 均为 `com.f300.aiptt` versionCode `34` / versionName `0.4.0`（`aapt dump badging`；Round 38 起官方构建号 34）。
3. 签名（`apksigner verify --print-certs`）：kiosk/standalone/release 与 release-signed androidTest 证书 SHA-256 必须为发布证书 `238906f6…c252ed`（DN `CN=F300 ShengTan Release`）；debug 与 debug androidTest 必须为 Android Debug 证书 `0a33c978…fcb2db`。
4. Manifest 分层（`aapt dump xmltree`）：三个生产变体不得 `android:debuggable=true`、不得包含 `TePreviewActivity`；debug 必须 debuggable 且包含 `TePreviewActivity`。
5. 资产分层：三个生产变体不得包含任何 debug-only 资产（`tts-matcha/lexicon-en-us.matcha.txt`、`tts-matcha/model-steps-3.onnx`、`tts-matcha/vocos-16khz-univ.onnx`、`tts-piper-streaming-a12/{encoder,decoder}.onnx`）；debug 必须包含全部 5 项；三个生产 APK 资产集合相同且为 debug 子集。
6. 可复现性卫生（8 项）：kiosk/standalone/release/debug 均不得包含 `META-INF/version-control-info.textproto`（嵌入 git revision），也不得包含 AGP dependency-info 签名块（`SDKP` / `0x504b4453`）。

Round 34 实测：当前 dist **PASS 43/43**（`round34-release-gate-final.json`）。负向测试（把 debug APK 换到 kiosk 槽位）**FAIL 37/43**，exit 1（`round34-release-gate-negative.json`；Round 31 历史报告 `round31-release-gate*.json` 为 35 项版本）。边界：这是本地 dist/构建产物静态门禁，不替代干净克隆构建、CI、真机安装或 OTA 端到端；`verification/audit-*` 为本地证据不入库。

## 一键本地发布构建脚本（build_release.ps1）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\build_release.ps1 `
  -GateReport verification\audit-2026-12-21\round34-release-build-gate.json
```

阶段：读取 `app/build.gradle` 的 versionName/versionCode → 设置 `JAVA_HOME=.toolchain/jdk17` → `gradlew testDebugUnitTest testKioskUnitTest assembleDebug assembleKiosk assembleRelease assembleStandalone assembleDebugAndroidTest` → 运行 DSH 桥单测（默认 16/16；`-SkipBridgeUnit` 可跳过）→ 用 `keystore.properties` 的发布密钥重签 `app-debug-androidTest.apk`（密码只读入内存并传给 apksigner，不打印）→ 复制 6 个 APK 与 `docs/release-notes-0.4.0.md` 到 `dist/F300-ShengTan-<version>/` → 重新生成 `SHA256SUMS.txt` → 调用 `verify_release_artifacts.py`（43 项，失败即抛错）→ 输出 `RELEASE BUILD COMPLETE ... gate=PASS`。支持 `-SkipTests`、`-SkipBridgeUnit`、`-GateReport`、`-BridgeReport`。注意：当前脚本在生成 SHA256SUMS 之后调用门禁，若门禁因产物问题失败，dist 已被刷新；应修复后重跑。

Round 34 实测（Windows PowerShell 5.1，最终版）：`BUILD SUCCESSFUL in 59s`、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、exit 0；随后把脚本产出的 kiosk `2e7e57ad…b22e93c8` 安装到测试机：`lastUpdateTime=2026-12-21 23:29:58`，拉回 SHA-256 `2e7e57adc2bdf1e20bfb60da2c624c331beb366c47a4ce4167b648c4b22e93c8` 与 dist 一致（297,235,403 B）；主界面、Kiosk `LOCKED`、配置/三进程 + frpc/vaults 保持。证据：`round34-build-release.log`、`round34-release-build-gate-final.json`、`round34-ui-feedback-repro.json`。Round 33 首次运行记录（12s 增量、35 项门禁、旧哈希）保存在 `round33-*`，已被本轮最终哈希取代。

## 字节级可复现构建（Round 34 修复与验证）

问题与根因（同一源码下 APK 哈希变化）：

1. `META-INF/version-control-info.textproto`：AGP 把当前 git revision 嵌入每个 APK，提交后即使 app 代码未变哈希也变。修复：`app/build.gradle` 的 `buildTypes` 中 debug / release / standalone / kiosk 全部设置 `vcsInfo { include = false }`。
2. APK Signing Block 的 `0x504b4453`（`SDKP`，AGP dependency-info 块，705 字节每次打包变化）：本应用为侧载分发，不需要 Play SDK 依赖元数据。修复：`android { dependenciesInfo { includeInApk = false; includeInBundle = false } }`。

验证：修改后运行 `gradlew :app:packageKiosk :app:packageRelease :app:packageStandalone :app:packageDebug --rerun-tasks`（**163 tasks executed，BUILD SUCCESSFUL in 1m56s**，全部任务强制重跑），重打包产物与 dist 完全一致：

- kiosk `2e7e57adc2bdf1e20bfb60da2c624c331beb366c47a4ce4167b648c4b22e93c8`
- release `8dc5a92d3ba631963b354010650623feca8586ab4d0d94932ebf9047a7d5cc3c`
- standalone `51c68dbb7d31b4495f96b71d82ea2273aea9dba7df76d0197b4760ba92d9704e`
- debug `5d0c27117eed96eb02d3c9f5d7c0504ef4b92e74e83c89e498f7c1678305e39c`

日志 `round34-repro-repackage.log`；`verify_release_artifacts.py` 新增 8 项卫生检查防回归。边界：仅在本机同一 JDK17/AGP 8.7.3/build-tools 35.0.0/Gradle 缓存下验证；不同机器、干净克隆、不同构建工具版本的可复现性尚未验证。测试 APK 在 Round 34 重打包时哈希稳定（`e6e237fd…`/`49932ea4…`），但 Round 35 干净克隆发现主树旧增量测试 APK 的 zip 条目顺序与干净打包不同（42 个条目 CRC/大小相同，仅顺序不同；旧 1,033,570 B vs 干净 836,655 B）；在主树强制 `:app:packageDebugAndroidTest --rerun-tasks` 后得到与干净克隆一致的 `bc499717…`，`build_release.ps1` 刷新 dist 后为 `bc499717…`/`19e5ebc1…`（0.80 MB）。因此测试 APK 的字节可复现性依赖全新打包顺序，发布前请用 `build_release.ps1` 或强制重跑 androidTest 打包刷新。

## 干净克隆可复现验证（verify_clean_clone.ps1，Round 35）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\verify_clean_clone.ps1
# 可选：-Ref <git-ref>（默认 HEAD）、-Keep（保留克隆与 build 产物用于诊断）、-WorkDir（必须是 <repo>\.cache 直接子目录）
```

流程：校验本地前提（JDK17、Android SDK/build-tools/NDK、`.cache/onnxruntime-1.28.2/include`、`local.properties`、`keystore.properties`、`.keystore`、主 dist 的 `SHA256SUMS.txt`）→ `git archive --format=zip <Ref>` 导出**仅跟踪文件**到全新 `.cache\clean-clone-build`（并断言没有 `app/build`/`dist`）→ junction 挂载 `.toolchain`、`.cache/onnxruntime-1.28.2`、`.keystore`，复制 `local.properties`/`keystore.properties`（不复制主树任何 build 输出）→ `Push-Location` 到克隆内运行 `tools/release/build_release.ps1 -GateReport .cache/clean-clone-gate.json`（全量 JVM 测试、构建、桥单测、发布密钥重签测试 APK、克隆 dist + SHA256SUMS、43 项门禁）→ 逐行比较主 dist 与克隆 dist 的 `SHA256SUMS.txt`：主树每个 APK 必须在克隆 dist 中存在且哈希一致；任何构建/门禁/哈希不一致 exit 1；默认清理克隆与 junction（`-Keep` 保留供诊断）。

Round 35 实测（归档 HEAD `a2250fe`；当时仅因新脚本未提交而 mainDirty）：`218 actionable tasks: 218 executed`、`BUILD SUCCESSFUL in 3m 48s`、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、`compared=6 mismatches=0 elapsed=265.4s`、exit 0，`CLEAN-CLONE cleaned up`。证据：`round35-clean-clone-pass.log`、`round35-clean-clone-build.log`、`round35-clean-clone-gate.json`、`round35-clean-clone-repro.json`。诊断记录：首次成功克隆（4m12s）四主 APK 即匹配，两个测试 APK 因旧增量 zip 顺序不匹配；保留克隆对比 42 个条目 CRC/大小全同、顺序不同；强制主树 `:app:packageDebugAndroidTest --rerun-tasks` 后得到 `bc499717…` 与克隆一致，刷新 dist 后六项全匹配（`round35-repackage-testapk.log`、`round35-clean-clone-run.log`）。

构建脚本已修复工作目录未锚定问题：`build_release.ps1` 开头 `Set-Location -LiteralPath $root`（此前从别的 cwd 调用 `-File <clone>...` 会让 gradlew 在主树执行）；`verify_clean_clone.ps1` 亦用 `Push-Location $clean`。Windows 下用 zip + `Expand-Archive` 导出，避免 `tar.exe` 破坏 flash-kit 中文 `.cmd` 名称。

边界：同机干净克隆仍复用本机 `.toolchain`（junction）、ONNX 头、密钥与共享 Gradle 用户缓存；不是托管 CI、不做联网工具链/模型下载、不验证跨机器或不同 JDK/AGP/NDK 版本；只验证已提交 `HEAD` 归档，未提交改动不入克隆；脚本接受 `-Ref` 但 dist 比较仍针对 0.4.0 文件名。

### Round 36 续验（HEAD `6ee12d8`，2026-12-22 00:50–01:05）

- 首次干净克隆：`kiosk`、`release`、`standalone`、`debug-androidTest`、`release-androidTest` 五个哈希与主 dist 匹配，仅 **debug** 不匹配：主树旧增量 `a939b2c6…`（448,066,865 B / 427.31 MB）vs 干净克隆 `ca1e387f…`（447,696,645 B / 426.96 MB）。与 Round 35 的测试 APK 同类，是旧增量打包 zip 条目顺序/对齐差异（native candidate `.so` 本身同路径重编与换路径手编均 `03ac946f…` 一致，并非 native 非确定性）。
- 主树执行 `gradlew :app:packageDebug --rerun-tasks`（39 tasks executed，1m）得到与克隆完全相同的 `ca1e387f…`；`build_release.ps1` 刷新 dist（debug 更新，其余哈希不变；gate 43/43）。
- 最终干净克隆（`-Keep` 未用，自动清理）：`BUILD SUCCESSFUL in 3m 53s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=271.7s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round36-clean-clone-pass.log`、`round36-clean-clone-build.log`、`round36-clean-clone-gate.json`、`round36-clean-clone-before-debug-refresh.log`、`round36-repackage-debug.log`、`round36-kiosk-pin-recovery-reboot.json`。
- 结论：`kiosk`/`release`/`standalone` 对干净克隆稳定字节一致；debug 与 androidTest 属调试/测试产物，旧增量 zip 顺序可能与全新打包不同（内容语义一致但哈希/大小不同）；发布前用 `build_release.ps1` 或强制重打包刷新 dist，并以最终 `SHA256SUMS.txt`、release notes、gate 报告为准。

### Round 37 验证（HEAD `bd75b462a3f48ed642720291bc95a8a7375f8999`，2026-12-22 01:20–01:32）

- 提交前构建时 debug 旧增量再次出现（`77895ded…`），已在主树主动执行 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，55s）归一为 `e05416ae…`（447,696,645 B / 426.96 MB），`build_release.ps1` 刷新 dist（kiosk `085aad77…`、release `775ec86f…`、standalone `539957ec…`、测试 APK 未变；gate 43/43）。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 19s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=354.3s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据 `round37-clean-clone-pass.log`、`round37-clean-clone-build.log`、`round37-clean-clone-gate.json`、`round37-kiosk-audit.json`。
- 说明：debug/androidTest 旧增量打包顺序仍可能在增量构建后与干净克隆不同；发布前主动强制重打包 debug 或使用 `build_release.ps1`/干净克隆校验可避免把旧增量哈希写入交付物。

### Round 38 验证（HEAD `d2ca60b54a73f82cfd6e3cd8099484ce465b47a3`，官方 build 34，2026-12-22 01:50–02:08）

- 官方构建号升至 34（versionName 0.4.0；原因见上“Round 38 回环 OTA 实测”与 `round38-ota-e2e.json`）；`verify_release_artifacts.py` 的 versionCode 断言更新为 34。
- `build_release.ps1` 首次（0.4.0/34）：`BUILD SUCCESSFUL in 2m56s`、bridge 16/16、gate 43/43；为消除旧增量打包顺序，主动执行 `gradlew :app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m16s）：debug 保持 `c0b5ad70…`，debugTest 由旧增量 `3ce8b1c3…` 归一为 `3b8ccb87…`，release-signed `80de6750…`；再次 `build_release.ps1`（BUILD SUCCESSFUL in 4s、gate 43/43）刷新 dist。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 10s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=345.9s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round38-clean-clone-pass.log`、`round38-clean-clone-build.log`、`round38-clean-clone-gate.json`、`round38-ota-e2e.json`。
- 六项：kiosk `d16d2c03…`、standalone `1dd92ca5…`、release `17bac2a7…`、debug `c0b5ad70…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `d16d2c03…`（01:55:35 安装，版本 0.4.0/34）。

### Round 39 验证（HEAD `24c251edd0b39fc2d054f819221a25d9c57191aa`，官方 build 34，2026-12-22 02:10–02:36）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m57s`、bridge 16/16、gate 43/43；debug 旧增量 `f9f5a368…`（448,070,200 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，59s）归一为 `61d877ca…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 5s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 19s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=356.9s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round39-clean-clone-pass.log`、`round39-clean-clone-build.log`、`round39-clean-clone-gate.json`、`round39-dosmono-whitelist-guidance.json`。
- 六项：kiosk `50aa3760…`、standalone `c03bd65d…`、release `343cc7f6…`、debug `61d877ca…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `50aa3760…`（02:16:21 安装，0.4.0/34）。

### Round 40 验证（HEAD `c9440478ed47f404547924305e1f4b7388663d47`，官方 build 34，2026-12-22 02:40–03:05）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m23s`、bridge 16/16、gate 43/43；debug 旧增量 `d9d727cf…`（448,070,207 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，59s）归一为 `b4160052…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 5s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 1s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=337.3s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round40-clean-clone-pass.log`、`round40-clean-clone-build.log`、`round40-clean-clone-gate.json`、`round40-keyguide-graphite-contrast.json`。
- 六项：kiosk `5d76ec61…`、standalone `50131a98…`、release `c5422445…`、debug `b4160052…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `5d76ec61…`（02:37:20 安装，0.4.0/34）。

### Round 41 验证（HEAD `e19f76e39ef24142de3a5077a94722ae64d4232e`，官方 build 34，2026-12-22 02:55–03:15）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m52s`、bridge 16/16、gate 43/43；debug 旧增量 `65841289…`（448,070,189 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，1m）归一为 `09d54f06…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 4s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 15s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=350.5s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round41-clean-clone-pass.log`、`round41-clean-clone-build.log`、`round41-clean-clone-gate.json`、`round41-scan-pending-contrast.json`。
- 六项：kiosk `75fd3f6d…`、standalone `f76df9ec…`、release `b5de59b0…`、debug `09d54f06…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `75fd3f6d…`（02:55:10 安装，0.4.0/34）。

### Round 44 验证（HEAD `60eff6506a8a985b9b1ea58efba8d49ad133986e`，官方 build 34，2026-12-22 03:25–03:55）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 3m4s`、bridge 16/16、gate 43/43；debug 旧增量 `7b12e803…`（448,071,690 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，1m12s）归一为 `f12be1b6…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 4s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 20s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=356.2s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round44-clean-clone-pass.log`、`round44-clean-clone-build.log`、`round44-clean-clone-gate.json`、`round44-embedded-frpc-supervision.json`。
- 六项：kiosk `d7341c0a…`、standalone `a0332973…`、release `8685c6cb…`、debug `f12be1b6…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `d7341c0a…`（03:32:35 安装，0.4.0/34）。

### Round 45 验证（HEAD `4aee932e866bf9d78c7f114bdedce5b429840920`，官方 build 34，2026-12-22 04:00–04:25）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m51s`、bridge 16/16、gate 43/43；debug 旧增量 `3be4fb4d…`（448,072,492 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，58s）归一为 `1576b721…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 4s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 18s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=353.2s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round45-clean-clone-pass.log`、`round45-clean-clone-build.log`、`round45-clean-clone-gate.json`、`round45-agent-health-probe.json`。
- 六项：kiosk `55a7c619…`、standalone `b3f2d2fa…`、release `afefa9cb…`、debug `1576b721…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `55a7c619…`（03:53:43 安装，0.4.0/34）。

### Round 46 验证（HEAD `81d8c32058cf0209a0c11a5e76052b72d8750622`，官方 build 34，2026-12-22 04:20–04:50）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m47s`、bridge 16/16、gate 43/43；debug 旧增量 `027d02c4…`（448,073,532 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，1m）归一为 `e35a2270…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 4s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 22s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=358.3s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round46-clean-clone-pass.log`、`round46-clean-clone-build.log`、`round46-clean-clone-gate.json`、`round46-scan-confirm-health.json`。
- 六项：kiosk `0a9c9a07…`、standalone `e3595983…`、release `8110a93f…`、debug `e35a2270…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `0a9c9a07…`（04:12:38 安装，0.4.0/34）。

### Round 47 验证（HEAD `1cd404bf1dfc6024a0bae04ccccf4f5c0a443bd9`，官方 build 34，2026-12-22 05:00–05:20）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m40s`、bridge 16/16、gate 43/43；debug 旧增量 `e3816db9…`（448,073,686 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，1m）归一为 `de521210…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 4s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 26s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=362.6s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round47-clean-clone-pass.log`、`round47-clean-clone-build.log`、`round47-clean-clone-gate.json`、`round47-subpage-fontscale.json`。
- 六项：kiosk `bf84dc30…`、standalone `56d6756c…`、release `a4dce101…`、debug `de521210…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `bf84dc30…`（04:32:52 安装，0.4.0/34）。

### Round 48 验证（HEAD `85aaefd02608fff6ae3b9cfe21c3d03201009907`，官方 build 34，2026-12-22 05:35–06:10）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m39s`、bridge 16/16、gate 43/43；debug 旧增量 `a80b9198…`（448,073,958 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，1m1s）归一为 `fb3fce3d…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 5s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 21s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=357.7s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round48-clean-clone-pass.log`、`round48-clean-clone-build.log`、`round48-clean-clone-gate.json`、`round48-scan-fontscale.json`。
- 六项：kiosk `4a09d6c7…`、standalone `e61a65d7…`、release `2c81b739…`、debug `fb3fce3d…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `4a09d6c7…`（04:52:37 安装，0.4.0/34）。

### Round 49 验证（HEAD `9f88bb1a68f2d09805cb3340b282d0576b11c3c1`，官方 build 34，2026-12-22 06:00–06:20）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m51s`、bridge 16/16、gate 43/43；debug 旧增量 `78c1ec99…`（448,074,074 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，58s）归一为 `d6ed8488…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 4s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 23s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=358.8s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round49-clean-clone-pass.log`、`round49-clean-clone-build.log`、`round49-clean-clone-gate.json`、`round49-overlay-fontscale.json`。
- 六项：kiosk `b1430d01…`、standalone `23407960…`、release `5efce5c0…`、debug `d6ed8488…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `b1430d01…`（05:12:32 安装，0.4.0/34）。

### Round 50 验证（HEAD `23d41d06f3d1a93e07b92a3d338657a30fde1a38`，官方 build 34，2026-12-22 06:15–06:35）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m56s`、bridge 16/16、gate 43/43；debug 旧增量 `5f746d35…`（448,074,473 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，59s）归一为 `bc0a2e9d…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 4s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 28s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=364s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round50-clean-clone-pass.log`、`round50-clean-clone-build.log`、`round50-clean-clone-gate.json`、`round50-dialog-fontscale.json`。
- 六项：kiosk `7aa5222b…`、standalone `f0400c9a…`、release `371e4f6a…`、debug `bc0a2e9d…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `7aa5222b…`（05:33:17 安装，0.4.0/34）。

### Round 51 验证（HEAD `d1994e301edd12f819888bed66009bc5f0c3aa15`，官方 build 34，2026-12-22 06:35–06:55）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m45s`、bridge 16/16、gate 43/43；debug 旧增量 `aab535a2…`（448,074,489 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，1m25s）归一为 `8ce0d078…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 4s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 23s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=361.4s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round51-clean-clone-pass.log`、`round51-clean-clone-build.log`、`round51-clean-clone-gate.json`、`round51-dialog-fontscale-rest.json`。
- 六项：kiosk `18ddd1d8…`、standalone `df36e55b…`、release `1e4f8818…`、debug `8ce0d078…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `18ddd1d8…`（05:53:51 安装，0.4.0/34）。

### Round 53 验证（HEAD `579edec47e7e142633f8cee5f4f080ac668173ce`，官方 build 34，2026-12-22 07:10–07:35）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 3m50s`、bridge 16/16、gate 43/43；debug 旧增量 `9da9a5f2…`（448,074,578 B）经 `gradlew :app:packageDebug --rerun-tasks`（39 tasks，1m38s）归一为 `39a8accd…`（447,696,645 B）；测试 APK 保持 `3b8ccb87…`/`80de6750…`；再次刷新 `BUILD SUCCESSFUL in 6s`、gate 43/43。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 39s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=386s`、exit 0**、`CLEAN-CLONE PASS`，克隆与 junction 已清理。证据：`round53-clean-clone-pass.log`、`round53-clean-clone-build.log`、`round53-clean-clone-gate.json`、`round53-crossboot-lockout-hardening.json`。
- 六项：kiosk `bb2bda6c…`、standalone `7f4b7e85…`、release `4ee0fb81…`、debug `39a8accd…`、debugTest `3b8ccb87…`、release-signed test `80de6750…`；设备运行 kiosk `bb2bda6c…`（06:45:11 安装，0.4.0/34，boot 216）。

### Round 56 验证（HEAD `8fdfa4ccf3aeabbf13eef13c1a4f8ef6edae7b2f`，官方 build 34，2026-12-22 09:25–09:50）

- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 3m41s`、bridge 16/16、gate 43/43；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m39s）归一后再次刷新（5 s、gate 43/43）。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 13m 56s`、**218 actionable tasks: 218 executed**、`BRIDGE 16/16 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=1429s`、exit 0**、`CLEAN-CLONE PASS`。耗时偏长：与主树重打包并行，且清理阶段等待 clean-clone 内残留的 Gradle daemon；停止两个 java 进程后清理完成。六项哈希与 dist 一致：kiosk `b06c0627…`、standalone `3c97ef1d…`、release `9151eb66…`、debug `94054d1a…`、debugTest `d2096819…`、releaseTest `40c786d1…`。证据：`round56-clean-clone-pass.log`、`round56-clean-clone-build.log`、`round56-clean-clone-gate.json`、`round56-legacy-cleanup.json`。

### Round 58 验证（官方 build 37，Device Owner 静默 OTA，2026-12-22 10:05–10:55）

- 代码：新增 `DeviceOwnerInstaller`、`UpdateInstallReceiver`、`UpdateInstallResult(Store)`、`UpdateInstallResultTest`(4)；`TeSettingsActivity` DO 静默安装状态机；`app/build.gradle` 37/0.4.0；`verify_release_artifacts.py` 期望 versionCode 37。
- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 3m48s`、bridge 17/17、gate 43/43；debug `23f702e2…`（447,663,885 B）已一致；debugTest 旧增量 `7c558ef3…` 经 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m51s）归一为 `febdf72b…`（823,683 B）；刷新 4 s、bridge 17/17、gate 43/43，releaseTest 重签 `df7f4692…`（830,915 B）。
- 最终六项：kiosk `b748fcf4…`（297,219,023 B / 283.45 MB）、standalone `665fad49…`（297,218,995 B / 283.45 MB）、release `1bfe42be…`（297,218,995 B / 283.45 MB）、debug `23f702e2…`（447,663,885 B / 426.93 MB）、debugTest `4521c5c5…1888e2a3`（819,815 B / 0.78 MB）、releaseTest `972e9cfb…4ac893f`（826,819 B / 0.79 MB）。
- 探针测试清理：临时 `DeviceOwnerInstallProbeInstrumentedTest.kt` 验证后删除（不入库）；`:app:packageDebugAndroidTest --rerun-tasks`（50 tasks，1m11s）重建 debugTest 为 `4521c5c5…`；再次 `build_release`（4 s、bridge 17/17、gate 43/43）重签 releaseTest 为 `972e9cfb…`；其它主 APK 哈希不变。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 5m 6s`、**218 actionable tasks: 218 executed**、`BRIDGE 17/17 passed`、`RELEASE GATE: PASS (43/43)`（versionCode 37）、**`compared=6 mismatches=0 elapsed=337.6s`、exit 0**、`CLEAN-CLONE PASS`；六项与 dist 一致。证据：`round58-clean-clone-pass.log`、`round58-clean-clone-build.log`、`round58-clean-clone-gate.json`。

### Round 59 验证（HEAD `0c9945d2cf622a8459babfdbfa711bac9a704114`，官方 build 37，2026-12-22 11:50–12:25）

- 代码：`PiperEnglishTokenizer` 多词数字拆分/`or` 覆盖/弯引号归一化 + `PiperEnglishTokenizerTest` 5；`TeMainScreen` 标题由硬编码 REV 3.16 改为 `OFFLINE VOICE / F300 · v0.4.0 / BUILD 37`。
- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 4m6s`、bridge 17/17、gate 43/43；debug 旧增量 `6d0e7d37…`（448,009,073 B）经 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，2m7s）归一为 `1f94aa54…`（447,663,885 B）；debugTest 未变 `4521c5c5…`；刷新 5 s、gate 43/43；releaseTest 未变 `972e9cfb…`。
- 最终六项：kiosk `c0dbfdb9…f5cf61f8e`（297,219,023 B / 283.45 MB）、standalone `1129382b…9f1322d6`（297,218,995 B / 283.45 MB）、release `8a67168e…87002fe0a`（297,218,995 B / 283.45 MB）、debug `1f94aa54…e54ab81`（447,663,885 B / 426.93 MB）、debugTest `4521c5c5…1888e2a3`（819,815 B / 0.78 MB）、releaseTest `972e9cfb…4ac893f`（826,819 B / 0.79 MB）。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 4m 37s`、**218 actionable tasks: 218 executed**、`BRIDGE 17/17 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=304.9s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round59-clean-clone-pass.log`、`round59-clean-clone-build.log`、`round59-clean-clone-gate.json`、`round59-piper-tokenizer-and-version-label.json`。
- 推送：GitHub 网络约 12:18 恢复后 `git push origin main` 成功（`e615286..0c9945d main -> main`），`git ls-remote` = `0c9945d…`；Round 58/59 提交均已推送。

### Round 60 验证（HEAD `188130ce59325d1b6d047bd7dce3187733d12a5d`，官方 build 37，2026-12-22 12:25–12:45）

- 代码：桥接 `X-F300-Session-Id` 恢复/`X-F300-Session-Reset` 回退/`X-F300-Workspace-Id` 选工作区 + `GET/POST /shengtan/workspaces`、`GET /shengtan/sessions`（Bearer）；App `OpenAiClient.chatWithSession`/`AgentSessionStore`/`MainActivity` 按 Agent 复用/清除 session；`bridge-unit` 20/20、`OpenAiClientTest` 11。
- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m47s`、bridge 20/20、gate 43/43；debug 旧增量 `c55123a5…`（448,011,324 B）经 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，57s）归一为 `0c614fa9…`（447,680,269 B / 426.94 MB）；debugTest 未变 `4521c5c5…`；刷新 3 s、bridge 20/20、gate 43/43；releaseTest 未变 `972e9cfb…`。
- 最终六项：kiosk `60b9500a…ea1f266`（297,219,023 B / 283.45 MB）、standalone `cf80a347…088053`（297,218,995 B / 283.45 MB）、release `b9d49829…5c191f`（297,218,995 B / 283.45 MB）、debug `0c614fa9…83b1ee`（447,680,269 B / 426.94 MB）、debugTest `4521c5c5…1888e2a3`（819,815 B / 0.78 MB）、releaseTest `972e9cfb…4ac893f`（826,819 B / 0.79 MB）。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 4m 23s`、**218 actionable tasks: 218 executed**、`BRIDGE 20/20 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=292.6s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round60-clean-clone-pass.log`、`round60-clean-clone-build.log`、`round60-clean-clone-gate.json`、`round60-dsh-sticky-session-workspace-api.json`。
- 推送：`79e65ea..188130c main -> main`，`git ls-remote` = `188130c…`。

### Round 62 验证（官方 build 37，草稿/乐观发送/超时策略 + 主界面去冗余与时钟，2026-12-22 13:00–14:20；含 Round 61 工作）

- 代码：`TeMainScreen` 草稿多行/滚动、移除底部重播与新建对话整行、Agent 行 48dp 新建图标、仅发送中显示取消 CTA、状态栏时钟；`MainActivity` 乐观确认发送/pending 占位/长轮次提示/时钟启停；`StatusClock` + `StatusClockTest` 3；`OpenAiClient.DEFAULT_READ_TIMEOUT_MS=0`；桥 `timeoutMs` 默认 0 + zero-timeout 慢轮次测试；仪器测试源码同步（未运行）。
- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 1m51s`、bridge 21/21、gate 43/43；debug 旧增量 `cb23a474…`（448,030,559 B）、debugTest 旧增量 `2105a626…`；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，45s）→ debug `956e93c4…`（447,680,269 B / 426.94 MB）、debugTest `ef957285…`（820,171 B / 0.78 MB）；刷新 43 s、bridge 21/21、gate 43/43；releaseTest 重签 `ef068efb…`（826,819 B / 0.79 MB）。
- 最终六项：kiosk `5f0ed3db…f9dc11`（297,219,023 B / 283.45 MB）、standalone `182cb1a1…2bf41`（297,218,995 B / 283.45 MB）、release `f2ca3982…1f1010`（297,218,995 B / 283.45 MB）、debug `956e93c4…bdd8f54`（447,680,269 B / 426.94 MB）、debugTest `ef957285…399fe939`（820,171 B / 0.78 MB）、releaseTest `ef068efb…acd2071`（826,819 B / 0.79 MB）。
- 设备安装 14:04:33；xlarge UI dump：时钟 `14:04` [265,6][315,25] desc=当前时间；新建对话图标 [78,133][139,194] clickable；无底部重播/新建行；VoiceReply 内联播放条 [39,586][441,649] desc=重播当前回复；草稿空提示 [31,716][449,779]。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 2m 58s`、**218 actionable tasks: 218 executed**、`BRIDGE 21/21 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=202.1s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round62-clean-clone-pass.log`、`round62-clean-clone-build.log`、`round62-clean-clone-gate.json`。

### Round 63 验证（官方 build 37，Phase C：工作区与会话原生页面 + 只读记录 API，2026-12-22 14:00–14:45）

- 代码：桥接 `GET /shengtan/sessions/{id}/messages`（Bearer，仅归属工作区会话，只返回 user/assistant 文本，最新 40 条，每条 ≤4000 字符）；App `DshWorkspaceClient`、`TeWorkspaceActivity`（工作区列表/切换/新建预填对话框、会话列表/确认载入/新建会话、旧桥错误卡+重试）、`TeAgentsActivity` 入口、`MainActivity.onResume` 重载历史、`AgentSessionStore` 重载标志；`DshWorkspaceClientTest` 3 项；`bridge-unit` 22/22；JVM 43 suites / 182 tests。
- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m23s`、bridge 22/22、gate 43/43；debug 旧增量 `60ca204e…`（448,052,804 B），debugTest 未变 `ef957285…`；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，58s）→ debug `6ee36d9e…`（447,696,721 B / 426.96 MB）；刷新 4 s、bridge 22/22、gate 43/43；releaseTest 未变 `ef068efb…`。
- 最终六项：kiosk `24f96af8d31e62597833795363767cc09cd8ba1aa7cdb61d0da8536eb13a9197`（297,235,463 B / 283.47 MB）、standalone `b172a33aba72563129893786df7b8bcf401a1952ed29d7dd76cdf3809ee2a729`（297,235,443 B / 283.47 MB）、release `f8b2f78a5b1f20ba3897c9ce669f17f416a53d1ae8ef8db70bdc93bc0563a93f`（297,235,443 B / 283.47 MB）、debug `6ee36d9e61e460f672e5257d0b50fc8d7e72baf29ed4c61a1eb793ab60f4fa78`（447,696,721 B / 426.96 MB）、debugTest `ef957285f85efb1c3fba8905274246d50f642d1d3e8bf0f54a20623a399fe939`（820,171 B / 0.78 MB）、releaseTest `ef068efb0742aead1040cbd33fb733c6cdfe8d0c1eddc25074378782eacd2071`（826,819 B / 0.79 MB）。
- 真机 xlarge E2E（临时 mock 桥同合同，`adb reverse tcp:18102 tcp:18081`；测后已恢复真实 frpc）：入口 `工作区与会话` [20,327][460,390]；旧桥 404 错误卡；工作区/会话列表；选会话确认框→载入 4 条历史回主界面（提示「已切换会话，已载入 4 条历史记录。」）；新建工作区预填对话框→POST→新工作区选中（0 会话）；新建会话→空态+「已新建会话。」；`agent_session.xml` 仅保留测试 workspace 后已清除。证据 `round63-*.xml`、`round63-mock-requests.log`、`round63-mock-bridge.py`。
- 设备最终：kiosk 安装 14:34:37，拉回 SHA-256 `24f96af8…` 与 dist 一致；main 22059 + asr 22078 + tts 22084 + frpc 22122；Kiosk LOCKED、visitor /health ok/v1.2.0、ui light/xlarge 保留、config/audit/agents 保留、agent_session.xml 已清除；时钟 14:35:18 +0800、auto_time=1、boot 218；adb reverse 清空。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 3m 55s`、**218 actionable tasks: 218 executed**、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=260.1s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round63-clean-clone-pass.log`、`round63-clean-clone-build.log`、`round63-clean-clone-gate.json`。

### Round 64 验证（官方 build 37，真实 DSH live 激活 + 真实记录三处修复，2026-12-22 14:45–15:15）

- live 激活：`plugin_manager set_plugin` 对 `include:shengtan-a2ui-bridge` disable→enable（未重启 DSH Desktop）；`/shengtan/workspaces` 无认证 401、`/health` ok/v1.2.0。
- 修复：桥接 `sanitizeTranscriptUserText`（bounded-context 前缀取最后 `用户：` 后实际话语、剥离/跳过 `<system-reminder>`、截断前处理；纯 reasoning/tool-call 助手跳过）→ bridge 22/22；`DshWorkspaceClient` 去掉禁用重试并加 `Connection: close` 修复 frp 隧道载入记录 EOF（MockWebServer 3/3）；`TeWorkspaceActivity` 零文字会话提示且不替换当前对话、错误滚到顶部。
- 真实 DSH E2E：工作区 声谈（13 会话）/F300（8）/default-workspace（1）；真实聊天 `X-F300-Workspace-Id` → `session-01fbbff6-d527-4c2c-bd27-d6b2f7b5fddb`（200，1.4 s，VoiceReply「实时续聊验证通过。」）；`X-F300-Session-Id` → 同 id、无 reset、回复「第二轮续聊成功。」（1.1 s）；记录 4 条 UAUA 干净文本；真机 xlarge 载入真实会话 2 条历史、新会话 4 条历史（「已切换会话，已载入 N 条历史记录。」），新建会话清空并保留真实工作区 id。
- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m10s`、bridge 22/22、gate 43/43；debug 旧增量 `bcedd46c…`（448,069,782 B），debugTest 未变 `ef957285…`；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，57s）→ debug `3d896bd2…`（447,696,721 B / 426.96 MB）；刷新 3 s、bridge 22/22、gate 43/43；releaseTest 未变 `ef068efb…`。
- 最终六项：kiosk `95d70c9387d80196bb987c4529eeaf1c9a862e0e653ccf27482c13b71f162d06`（297,235,463 B / 283.47 MB）、standalone `e045bc78402744ede3ea873dcbb1355f335cd91cc23451e5d97bbec58e666d89`（297,235,443 B / 283.47 MB）、release `ab48cf97a19bb15bf395b3c0f7091912eb01018ac166bca322b6ac3653f726f2`（297,235,443 B / 283.47 MB）、debug `3d896bd25cac5ca9b488e648c0e294b26cd367c2ff2fb46baf3c40f50c28a216`（447,696,721 B / 426.96 MB）、debugTest `ef957285f85efb1c3fba8905274246d50f642d1d3e8bf0f54a20623a399fe939`（820,171 B / 0.78 MB）、releaseTest `ef068efb0742aead1040cbd33fb733c6cdfe8d0c1eddc25074378782eacd2071`（826,819 B / 0.79 MB）。
- 设备最终：kiosk 安装 15:05:34，拉回 SHA-256 `95d70c93…` 与 dist 一致；main 23237 + asr 23258 + tts 23270 + frpc 23311；MainActivity resumed t153、Kiosk LOCKED、visitor /health ok/v1.2.0；ui light/xlarge/kiosk_enabled、audit 2,241 B、agents 809 B；`agent_session.xml` = 真实 workspace:DSH-LOCAL=3789441b-… + reload=false、无 session；时钟 15:06:06、auto_time=1、boot 218；adb reverse 空；live `/shengtan/workspaces` 无认证 401。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 3m 31s`、**218 actionable tasks: 218 executed**、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=239.4s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round64-clean-clone-pass.log`、`round64-clean-clone-build.log`、`round64-clean-clone-gate.json`。

### Round 65 验证（官方 build 37，TTS 彩灯律动 + Magisk LED 守护，2026-12-22 15:15–16:10）

- 硬件/方案：`/sys/class/leds/{red,green,blue}` 全彩可写（红/绿/蓝/白读回一致）；`on_off` 等硬件呼吸属性会锁死通道至重启 → 只用 brightness 软件动画。新增 `flash-kit-kiosk/led-service.sh`（Magisk 模块 `f300_shengtan_led` root 守护，25 Hz 轮询 App 私有 `led_state`，idle/停更 2.4 s 恢复原厂绿，开机自启）；`configure-device.sh`/`flash.ps1`/`tools/build_flash_kit.py` 与 dist flash-kit/kiosk-kit config 同步；App 新增 `TtsLedRhythm`/`TtsLedController`、`MainActivity.speak` 接线、设置「TTS 彩灯律动」开关（默认开）。
- 测试：`TtsLedRhythmTest` 5 项；JVM **44 suites / 187 tests / 0 failures**；bridge 22/22；gate 43/43。
- 真机：守护直测红/蓝/绿/琥珀/洋红生效、idle 回绿、停更 3.2 s 看门狗回绿；主界面真实 TTS 重播（真实会话 4 条历史）F300Playback rms=0.152/0.125，采样 51–57 种活动颜色、状态峰值 r/g/b 达 241/217/242 与 251/200/245，亮青/天蓝/紫/琥珀/绿，结束回 `0,255,0`；两次重启后 boot_count=221，`/proc/357/cmdline=sh /data/adb/modules/f300_shengtan_led/service.sh --daemon` 自启、LED 绿色待机，重播再次驱动 52 色/17 高亮帧并回绿。
- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m58s`、bridge 22/22、gate 43/43；debug 旧增量 `bd1f795e…`（448,074,990 B），debugTest 未变 `ef957285…`；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m18s）→ debug `6e8f8734…`（447,696,721 B / 426.96 MB）；刷新 5 s、bridge 22/22、gate 43/43；releaseTest 未变 `ef068efb…`。
- 最终六项：kiosk `88e6e09dbbccb7975ddac10e5ca0d7a562bfcc72a0cc89d5306f2d23433d98b5`（297,235,463 B / 283.47 MB）、standalone `d4e881551c5f5d8909991f3905309b2d2221540db7d753ddc011e1972f5608a4`（297,235,443 B / 283.47 MB）、release `0f15c4e1773a25435020574200f714bc13f891aacb3377b79f7a249aaad18a24`（297,235,443 B / 283.47 MB）、debug `6e8f87349f80e0fec76aea831aacd7e80d72f892e6898448bdaef22e734bca36`（447,696,721 B / 426.96 MB）、debugTest `ef957285f85efb1c3fba8905274246d50f642d1d3e8bf0f54a20623a399fe939`（820,171 B / 0.78 MB）、releaseTest `ef068efb0742aead1040cbd33fb733c6cdfe8d0c1eddc25074378782eacd2071`（826,819 B / 0.79 MB）。
- 设备最终：kiosk 安装 15:59:37，拉回 SHA-256 `88e6e09d…` 与 dist 一致；main 1133 + asr 1507 + tts 1521 + frpc 1561；MainActivity resumed t0、Kiosk LOCKED、visitor /health ok/v1.2.0；ui light/xlarge/kiosk_enabled、config 47 B、audit 2,241 B、agents 809 B 保留；`agent_session.xml` = 真实 workspace 3789441b-… + session-01fbbff6-…；boot_count 221、auto_time=1、时钟 16:03:34；LED 守护模块已装且开机自启，adb reverse 空。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 3m 40s`、**218 actionable tasks: 218 executed**、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=320.7s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round65-clean-clone-pass.log`、`round65-clean-clone-build.log`、`round65-clean-clone-gate.json`。

### Round 66 验证（官方 build 37，聊天气泡时间戳，2026-12-22 16:15–16:45）

- 代码：`MessageClock`（当天 HH:mm / 跨天 MM-dd HH:mm / 无时间隐藏）；`ChatMessage.time` + `ConversationStore` 加密 JSON 读写 + `DshWorkspaceClient.fetchTranscript` 映射 DSH 事件 time；用户气泡圆角深色内置右下角时间；纯文本回复卡底部「▶ 点按重播」+ 右侧时间；A2UI `VoiceReply`/`DraftProposal` 底部时间脚注（`surfaceTimes`）；`MessageClockTest` 5 项；JVM 45 suites / 192 tests；bridge 22/22；gate 43/43。
- 真机：重新载入真实 4 条历史（DSH 事件时间 14:58）→ 用户气泡内时间 [102,243][439,263]、[102,528][439,548]，纯文本回复卡底部右侧时间 [406,351][441,366]、[406,636][441,651]；force-stop 重启后 4 个时间戳随加密会话记录恢复。
- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m36s`、bridge 22/22、gate 43/43；debug 旧增量 `aa569505…`（448,077,680 B）、debugTest 旧增量 `fb895d65…`（1,022,272 B）；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，57s）→ debug `cdf73c68…`（447,713,105 B / 426.97 MB）、debugTest `c7eef951…`（820,247 B / 0.78 MB）；刷新 44 s、bridge 22/22、gate 43/43；releaseTest 重签 `daf1d246…`（826,819 B / 0.79 MB）。
- 最终六项：kiosk `df5038b72c8b57f21af0f89783a2a4532c5c40333216d6af40d1082b2c5d8bc6`（297,251,847 B / 283.48 MB）、standalone `95cdefca377054131e42a08862c6e8beea322eb56cb1f70c837382a84f53d71b`（297,251,827 B / 283.48 MB）、release `fce5155d9090d2005855a5c55e96ce75bd92692a55a0310a734f78a722ec67ad`（297,251,827 B / 283.48 MB）、debug `cdf73c68e76939e7f156040000384603fdc5d43f3ba8fddb02e1a2d85e599c19`（447,713,105 B / 426.97 MB）、debugTest `c7eef951bdfbb5d94538287cfb594c3227a2305c3760cc5e868cf530b73218d0`（820,247 B / 0.78 MB）、releaseTest `daf1d24614480b535f7ced9d0f22d144786cd98e250b12c64e060eda944ff9fd`（826,819 B / 0.79 MB）。
- 设备最终：kiosk 安装 16:30:07，拉回 SHA-256 `df5038b7…` 与 dist 一致；main 4994 + asr 5012 + tts 5024 + frpc 5060；MainActivity resumed t58、Kiosk LOCKED、visitor /health ok/v1.2.0；恢复主界面 4 个 `14:58` 时间戳；LED 守护 pid 357 存活、绿色待机；boot_count 221、auto_time=1、时钟 16:30:46；adb reverse 空。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 4m 39s`、**218 actionable tasks: 218 executed**、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=312.8s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round66-clean-clone-pass.log`、`round66-clean-clone-build.log`、`round66-clean-clone-gate.json`。

### Round 67 记录（数据迁移：`_no-cwd` 30 个旧声谈测试会话 → 正式声谈目录，2026-12-22 16:45–17:15；无 APK/桥接代码变更）

- 迁移前：声谈工作区 13 个会话；`~/.dsh/sessions/_no-cwd/` 30 个旧测试会话（无 cwd、未归属）。备份 `.cache/legacy-migration-backup/`（_no-cwd、projcache、workspace.json.bak）。
- 迁移：只重写每个 `session.v4.jsonl.zstd` 首帧 header 加 `cwd=C:\Users\guowe\Documents\声谈`，后续事件帧逐字节保留；30 个目录移入官方项目目录 `--C-Users-guowe-Documents-~58F0~8C08--/`；projcache identity 补 cwd；经临时维护路由刷新 live registry 并 attach/排序（原 13 个在前 + 迁移 30 个新→旧在后 = 43），随后移除临时路由并重载桥接（产品代码不变，maintenance 现 404）。
- 验证：43 个日志逐帧解压校验 1071 事件 0 错误；`workspace.json` 43 个 sessionIds；live `/shengtan/sessions` 43 个且标题真实；`session-18415955-…` 记录 2 条可读；`session-3b24749e-…` 带 `X-F300-Session-Id` 真实续聊成功（HTTP 200 1.6s、同 id、无 reset、回复「迁移后继续对话成功。」、记录 2→4 条）；真机 kiosk `df5038b7…`（安装 16:30:07，未重装）`工作区与会话` 显示「声谈，43 个会话」并滚动可见迁移后的旧测试会话标题，当前会话/4 条对话未变；main 4994 + asr 5012 + tts 5024 + frpc 5060、Kiosk LOCKED、LED 守护 pid 357 绿色待机。
- 无代码改动，未重新构建/干净克隆；产物沿用 Round66（kiosk `df5038b7…`、release `fce5155d…`、standalone `95cdefca…`、debug `cdf73c68…`、debugTest `c7eef951…`、releaseTest `daf1d246…`）。证据 `verification/audit-2026-12-21/round67-*`。

### Round 68 验证（官方 build 37，草稿限高 ScrollView + 常驻青色滚动条，2026-12-22 17:00–17:35）

- 代码：`TeDraftScrollView`（160dp 限高 ScrollView，子 TextView 完整测量；自绘 4dp 轨道 + 5px 亮青 `TEAL_HI` 滑块，加回 scrollY 固定在可视区右缘，不溢出不画；原生滚动条关闭）；`TeMainScreen.draftDock` 改用该容器、右内边距 17dp、`ensureDraftCaretVisible` 保持光标可见、空草稿回顶；临时 intent hook 仅用于中间测试构建，最终构建前已移除（git grep 无残留）。
- 真机（xlarge）：约 300 字符长草稿测试构建——草稿 [31,575][449,779] 视口 204px、子内容 443px（约 12 行）；截图像素找到精确 TEAL_HI 滑块 x441..445、y679..766（88px 高、432 像素）+ 半透明轨道；swipe (240,640)→(240,770) 后滑块移到 y619..706（432 像素），文本区 2193/4655 采样像素变化。最终 kiosk 空草稿 [31,716][449,779]（63px），0 个 TEAL_HI 滚动条像素；4 条历史与 `14:58` 时间戳正常。
- 测试：JVM 45 suites / 192 tests；bridge 22/22；gate 43/43。
- `build_release.ps1` 首次：`BUILD SUCCESSFUL in 2m15s`、bridge 22/22、gate 43/43；debug 旧增量 `0bd9e639…`（448,094,965 B），debugTest 未变 `c7eef951…`；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，55s）→ debug `50e61c87…`（447,713,105 B / 426.97 MB）；刷新 2 s、bridge 22/22、gate 43/43；releaseTest 未变 `daf1d246…`。
- 最终六项：kiosk `f6db20eccb2fd8f438bf125822ac98dd03dee657d462cb775f2cf2f2e2a5ee47`（297,251,847 B / 283.48 MB）、standalone `e574be317a320e928769a1bfbae344f1cc72ce58cd62b68cd2d7af5829fd5353`（297,251,827 B / 283.48 MB）、release `4177f129caabab89d39f9b3c47396da33c50760c01399581536cece422a27d06`（297,251,827 B / 283.48 MB）、debug `50e61c872cdaad2a4f37f8e7e2c7c1c4ce4ca8fb2ab7b6a25347ccb969ea4212`（447,713,105 B / 426.97 MB）、debugTest `c7eef951bdfbb5d94538287cfb594c3227a2305c3760cc5e868cf530b73218d0`（820,247 B / 0.78 MB）、releaseTest `daf1d24614480b535f7ced9d0f22d144786cd98e250b12c64e060eda944ff9fd`（826,819 B / 0.79 MB）。
- 设备最终：kiosk 安装 17:12:33，拉回 SHA-256 `f6db20ec…` 与 dist 一致；main 7583 + asr 7602 + tts 7613 + frpc 7650；MainActivity resumed t91、Kiosk LOCKED、visitor /health ok/v1.2.0；空草稿 63px、无滚动条；4 条历史时间戳保留；boot_count 221、auto_time=1、时钟 17:13:12；DSH 声谈 43 个会话未变。
- 干净克隆：`mainDirty=False`，**首次即全匹配**：`BUILD SUCCESSFUL in 3m 28s`、**218 actionable tasks: 218 executed**、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=234.1s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round68-clean-clone-pass.log`、`round68-clean-clone-build.log`、`round68-clean-clone-gate.json`。

### Round 69 记录（纯验证：App 发起真实 E2E，2026-12-22 17:20–17:40；无产品代码/APK 改动）

- 临时 `f300_debug_send` intent hook（真实 `acceptRecognizedText`+`onSend`；验证后移除，git 干净）由 F300 App 发送两轮真实消息经 live 桥到真实 DSH：
  - 第一轮提示要求原样回复「ShengTan app end-to-end check passed.」→ 模型拒绝声称已跑验证并给出真实回复；F300 渲染 A2UI VoiceReply 卡片（`声谈 · DSH`、meta、`SPEAKING` 内联播放条、**时间脚注 17:24** [39,620][441,649]）与用户气泡 17:23；自动 TTS english=true 10530ms，期间 LED 采样 132 活动样本/100 色后回绿；新会话 `session-28730c36-2f94-434a-a8f0-8e870de46459` + 真实 workspace 写入 `agent_session.xml`；桥会话 43→44。
  - 第二轮「The quick brown fox jumps over the lazy dog.」→ 原样回复；A2UI 卡片 `REPLAY` 0:02 + 时间脚注 17:25、用户气泡 17:25；LED 75 活动/72 色；`agent_session.xml` 仍同一 session id；桥记录 4 条 UAUA，事件时间与 UI 一致。
  - `force-stop` 后正常启动：从加密记录恢复 A2UI 卡片（`REPLAY` 条）与 17:25 时间脚注、用户气泡 17:25。
- 最终重装 dist Round68 kiosk `f6db20ec…` 于 17:27:45，拉回 SHA-256 与 dist 一致；main 10881 + asr 10899 + tts 10911 + frpc 10946；resumed t100、Kiosk LOCKED、visitor /health ok/v1.2.0；恢复 A2UI 卡片+空草稿；`agent_session.xml` = 真实 workspace + `session-28730c36-…`；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 17:28:23；DSH 声谈 44 个会话。
- 无产品代码改动，未重新构建/干净克隆（沿用 Round68 产物与 clean-clone PASS）。证据 `verification/audit-2026-12-21/round69-*`。

### Round 70 记录（纯验证：真实 PTT→离线 ASR→草稿→F11 发送→DSH→A2UI→TTS，2026-12-22 17:30–17:50；无产品代码/APK 改动）

- 测试音频：`app/src/androidTest/assets/test_zh.wav`（16 kHz 单声道 PCM16，89,784 帧 / 5.61 s，179,568 字节）→ App 私有 `ptt_debug.pcm`；临时 `PttRecorder` 文件 PCM 源（经 onChunk 喂入真实 RMS 电平）+ 临时 `f300_debug_ptt` hook（等 `asrReady` 后调真实 `onPttDown()`、1800 ms 后 `onPttUp()`）。验证后全部移除，git 干净、产品代码零改动，调试文件已删除。
- 冷启动：ASR ready 20233 ms、TTS ready 38105 ms。真实离线 ASR 识别「对我做了介绍啊，那么我想说的是呢，大家如果对我的研究感兴趣呢嗯。」插入草稿（提示「已插入光标位置；核对后按 B 发送。」；未自动发送；草稿 [31,640][449,779] 多行）。
- `input keyevent KEYCODE_F11`（key=141）发送：草稿清空、真实发送；DSH 回复「你这段听起来像是语音转写的口语片段，我不太确定你希望我怎么处理。你是想让我把它整理成通顺的介绍语、翻译成英文，还是继续记录后面的内容？」；A2UI VoiceReply 卡片（`声谈 · DSH`、meta、`REPLAY` 0:11、时间脚注 17:34 [39,620][441,649]）；自动中文 TTS（`english=false ms=9119`，播放 11.567s，RMS 0.013–0.274，chunks=12）。
- `agent_session.xml` 仍同一 `session-28730c36-2f94-434a-a8f0-8e870de46459`；桥记录 6 条 UAUA UA：PTT 用户轮 1797932070492（17:34:30.492）、助手 1797932072872（17:34:32.872）；标题不变；声谈仍 44 个会话（追加到既有会话，现 3 轮/6 条）。
- 最终重装 dist Round68 kiosk `f6db20ec…` 于 17:36:47，拉回 SHA-256 与 dist 一致；main 11869 + asr 11888 + tts 11894 + frpc 11934；resumed t108、Kiosk LOCKED、visitor /health ok/v1.2.0；恢复 3 轮对话（最新 A2UI 中文回复卡片+时间脚注 17:34）、空草稿 [31,716][449,779]；`ptt_debug.pcm` 已删除；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 17:37:40。
- 无产品代码改动，未重新构建/干净克隆（沿用 Round68 产物与 clean-clone PASS）。证据 `verification/audit-2026-12-21/round70-*`。

### Round 71 验证（官方 build 37，Kiosk 审计单调时间锚点，2026-12-22 17:40–18:10）

- 代码：`KioskAuditLog.record` 可选 `bootCount`/`elapsedMs` → 追加 `|boot=<BOOT_COUNT>;up=<elapsedRealtime>ms`；无效/缺失保持旧 3 字段；`bootClockTag` 校验；`TeSettingsActivity.audit()` 传 `currentBootCount()` + `SystemClock.elapsedRealtime()`。轮转/上限/清洗/0600/静默不变。
- 单测：`KioskAuditLogTest` 6/6；JVM 45 suites / 194 tests / 0 failures（+2）；bridge 22/22；gate 43/43。
- 构建：`build_release` 首次 2m05s，bridge 22/22、gate 43/43；debug 旧增量 `d489f76b…`（448,095,478 B），debugTest `c7eef951…` 未变；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，51s）→ debug `6398608a…`（447,713,105 B / 426.97 MB）；刷新 2s、gate 43/43；releaseTest `daf1d246…` 未变。
- 最终：kiosk `87013d9c2410d6183f74fa310783bb6d9079a1bc06766dee12aeef289c720620`（297,251,847 B / 283.48 MB）、standalone `fc586e1292d2072785be69633aa3338813b46717e61664a3bd8a4e143d1cce4e`（283.48 MB）、release `c874266678ff78eca2562da525a3a290ea5b434baa305e219d7f35b6e17d342e`（283.48 MB）、debug `6398608a41f9e2d1f93f936c4f29b2a80b6cb5e3384375673c461575346ceb68`（426.97 MB）、debugTest `c7eef951…3218d0`（0.78 MB）、releaseTest `daf1d246…4ff9fd`（0.79 MB）。
- 真机：kiosk 安装 17:48:32，拉回 SHA-256 `87013d9c…` 与 dist 一致；主界面恢复 3 轮 A2UI 对话（最新中文回复卡片+17:34 时间脚注）、空草稿；设置→退出 Kiosk（无 PIN）→默认拒绝对话框→知道了；`kiosk_audit.log` 2241→2314 B、0600、旧 38 行保留，新行 `2026-12-22T09:49:29.368Z|exit_denied|reason=no_pin|boot=221;up=6471842ms`（boot=221 与系统一致，uptime 6471.8 s ≈1h47m52s）；main 12506 + asr 12525 + tts 12537 + frpc 12572；resumed t112、Kiosk LOCKED、visitor /health ok/v1.2.0；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 17:50:24；DSH 声谈 44 会话未变。
- 干净克隆（HEAD `477a661`，mainDirty=False）**首次即全匹配**：`BUILD SUCCESSFUL in 3m 26s`、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=231.1s`、exit 0**、`CLEAN-CLONE PASS`。证据：`round71-clean-clone-pass.log`、`round71-clean-clone-build.log`、`round71-clean-clone-gate.json`。
- 边界：单调锚点/取证排序，不是防篡改哈希链/HMAC；墙钟仍不具外部可信认证；仅设置页 audit 事件带锚点（AppConfig pin_migrated 旧 3 字段）；真机实际产生 1 条锚点事件；回拨排序由 JVM 单测验证，未改真机时钟/未重启；无 instrumentation。

### Round 72 验证（官方 build 37，试听彩灯 + KioskPinHashTest flake 修复，2026-12-22 18:00–18:30）

- 代码：`TeSettingsActivity`：`previewPlayer.onPlaybackProgress = { _,_,rms -> ttsLed.onProgress(rms) }`；`togglePreview()` 先 `ttsLed.start()`；`finishPreview()`/`stopPreview()` 调 `ttsLed.idle()`；`onDestroy` 原已 release。`KioskPinHashTest`：移除概率性 `assertFalse(encoded.contains("2468"))`，改为 4 字段结构 + 固定长度 hex（盐 32/哈希 64）断言；生产 `KioskPinHash.kt` 未改。
- 首次 `build_release` FAILED in 54s：`testKioskUnitTest` 194 tests / 1 failed（`KioskPinHashTest.kt:14` `assertFalse(encoded.contains("2468"))` 偶发 flake，约 0.14%/次）；`testDebugUnitTest` 194/0；未刷新 dist。保留日志 `round72-build-release-first-failed-flake.log`。
- 修复后第二次 `build_release`：`BUILD SUCCESSFUL in 2m04s`、bridge 22/22、gate 43/43；debug & kiosk 均 **45 suites / 194 tests / 0 failures**（`KioskPinHashTest` 3/3）。debug 首轮 `4e0204f0…`（448,095,754 B）旧增量、debugTest `c7eef951…` 未变；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，48s）→ debug `89d1aeee…`（447,713,105 B / 426.97 MB）；刷新 2s、gate 43/43；releaseTest `daf1d246…` 未变。
- 最终六项：kiosk `d9fe6e979cff07e21d697b53e514020c09ed9d0386cea7336fe62a26fa721fdd`（297,251,847 B / 283.48 MB）、standalone `984ca4ae44fd293c5b70584f59ea1ab5d48750f56e7e4cc78675f20b936b541a`（283.48 MB）、release `775f8b4cd3a66b179a7713f4323ca64c79a8410bdba71b9be1124354a9bc0c74`（283.48 MB）、debug `89d1aeee38c594c8e582cb06b3d1e47e186b3e293e4a9a9d322dfe3b8239a905`（426.97 MB）、debugTest `c7eef951…3218d0`（0.78 MB）、releaseTest `daf1d246…4ff9fd`（0.79 MB）。
- 真机（最终官方 kiosk）：安装 `lastUpdateTime=2026-12-22 18:09:56`（测试构建后第一次 `adb install -r` 失败无可读信息，立即重试成功），拉回 SHA-256 `d9fe6e97…` 与 dist 一致。设置试听：采样 260 行、非绿样本 129、不同非绿 117、连续非绿区间 26..155、末行 `(0,255,0,idle)`；logcat `WORKER done index=0 english=false ms=1975`、`index=1 english=true ms=3876`、`Remote TTS reply finished chunks=5`；UI「试听完成。中英混读由同一离线引擎生成。」；回主界面 3 轮 A2UI 对话（最新中文回复卡片+17:34 时间脚注）、空草稿保持；`agent_session.xml` 不变；DSH 声谈 44 会话不变。
- 最终设备：main 15851 + asr 15869 + tts 15881 + frpc 15915；resumed t121、Kiosk LOCKED、visitor /health ok/v1.2.0；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 18:12:04；审计末行仍 Round71 锚点行。
- 干净克隆（HEAD `5d902bc`，mainDirty=False）**首次即全匹配**：`BUILD SUCCESSFUL in 3m 48s`、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=253.8s`、exit 0**、`CLEAN-CLONE PASS`；全量单测（含 de-flake 后的 `KioskPinHashTest`）无失败。证据：`round72-clean-clone-pass.log`、`round72-clean-clone-build.log`、`round72-clean-clone-gate.json`。
- 边界：试听彩灯只测开关为开；关闭路径代码遵循开关但未单独真机实测；未加 Settings UI 新单测/instrumentation；flake 修复仅测试断言、生产 `KioskPinHash` 未改。

### Round 73 验证（官方 build 37，OTA 失败分支 + 更新地址 HTTPS 提示 + 试听关闭路径，2026-12-22 18:20–19:00）

- 代码：`AppUpdater.kt` 新增 `updateManifestUrlError(url)`，`check()` 在任何网络访问前校验：空白→原配置提示；非 HTTPS 且非显式回环 HTTP→「更新地址必须使用 HTTPS（本机回环测试可用 HTTP）」。新增 `UpdateManifestUrlTest` 4 项。其余无生产改动。
- 测试：`UpdateManifestUrlTest` 4/4；JVM **46 suites / 198 tests / 0 failures**（原 45/194）；bridge 22/22；gate 43/43。
- 构建：`build_release` 首次 `BUILD SUCCESSFUL in 2m32s`、bridge 22/22、gate 43/43；debug 首轮 `55f82fcf…`（448,095,958 B）旧增量、debugTest 未变 `c7eef951…`；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m08s）→ debug `bffb3266…`（447,713,105 B / 426.97 MB）；刷新 3s、gate 43/43；releaseTest 未变 `daf1d246…`。
- 最终：kiosk `fa7e289397cbf199c9bdb205771da61bf374af303f15b7c13d8b33f3d5b17a87`（297,251,847 B / 283.48 MB）、standalone `20ecece7d18fed2aa6d41ffb8f7d91c7dea5ed0b77d724b395772c8a68e36983`（283.48 MB）、release `0432736a74e18f8f99dcba50b1f0adfa6b42d1c01e0f9d666ec33ba734ca3d65`（283.48 MB）、debug `bffb32665d3e4d32f7575f935337b5ab809afbe7cec7adb7206ac8fe43820375`（426.97 MB）、debugTest `c7eef951…3218d0`（0.78 MB）、releaseTest `daf1d246…4ff9fd`（0.79 MB）。
- OTA 回环（127.0.0.1:18080 + adb reverse；原 config 已恢复、服务已停、reverse 已移除、updates 缓存空；发布密钥临时导出签名 2 份验证清单后立即删除，0 残留；清单仅本地 `round73-ota-manifests/`）：① 有效旧签名 v36→已是最新 v0.4.0（v0.4.2-ota-target/36）；② 篡改→签名验证失败；③ 无签名→缺少维护者签名；④ 坏 JSON→非有效 JSON；⑤ 404→读取更新清单失败 HTTP 404；⑥ 正确签名 v38+dummy 错哈希→SHA-256 失败并丢弃；⑦ 正确签名 v38+真实 kiosk APK（实际 v37）→下载后「更新包版本不一致：清单 38，安装包 37」，未安装，设备仍 versionCode 37 / lastUpdateTime 18:33:12；⑧ 非回环明文 HTTP：修复前 `Cleartext HTTP traffic to example.com not permitted`，修复后「更新地址必须使用 HTTPS（本机回环测试可用 HTTP）」。最终构建 fa7e2893 复验 ①②⑥⑦⑧；③④⑤ 在 Round72 构建验证（解析代码未改）。
- 试听关闭路径：切「已关闭」后试听采样 260 行全 `(0,255,0,idle)`、0 非绿，UI 试听完成、`WORKER done index=0 english=false ms=1931`、`index=1 english=true ms=3743`、chunks=5；随后切回「已开启」。
- 设备最终：kiosk 安装 18:33:12，拉回 SHA-256 `fa7e2893…` 与 dist 一致；main 19070 + asr 19089 + tts 19094 + frpc 19141；resumed t126、Kiosk LOCKED、visitor /health ok/v1.2.0；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 18:40:07；config 原始 `{testMode:true,fillerEnabled:true}` 0600；主界面 3 轮 A2UI 对话（最新中文回复卡片+17:34 时间脚注）、空草稿恢复；审计末行仍 Round71 锚点行；DSH 声谈 44 会话不变。
- 干净克隆（HEAD `01b3bdf`，mainDirty=False）**首次即全匹配**：`BUILD SUCCESSFUL in 4m 01s`、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=270.7s`、exit 0**、`CLEAN-CLONE PASS`；克隆内全量 JVM 单测（含新增 `UpdateManifestUrlTest`）通过。证据：`round73-clean-clone-pass.log`、`round73-clean-clone-build.log`、`round73-clean-clone-gate.json`。
- 边界：只演练清单/URL/下载校验拒绝分支；`PENDING_USER_ACTION`、静默安装 commit 失败/超时、回滚/断电恢复仍未真机演练（需要真正可安装的更高版本签名 APK，或 OEM 回滚）；真实 HTTPS/CDN/灰度/签名轮换仍开放；最终构建 case7 首次因清单指向旧 kiosk 哈希而停在校验失败（符合预期），重新签名后得到版本不一致。无 instrumentation。

### Round 74 验证（官方 build 37，OTA 异常提示本地化 + 下载失败原地重新检查，2026-12-22 18:50–19:20）

- 代码：`AppUpdater.readableUpdateError`（UnknownHost/SocketTimeout/SSLException/ConnectException/NoRouteToHost/Cleartext→中文；应用自写中文不变；未知截断 200 字符），`check()`/`download()` catch 统一使用；`TeSettingsActivity.onUpdateDownloadFailed` 按钮「重新检查」，删除 `ERROR_DOWNLOAD` 分支的旧清单 `download()` 重试，走 `startUpdateCheck()` 重新 `AppConfig.load` + 拉清单。新增 `UpdateErrorMappingTest` 4 项。
- 测试：定向 8/8（`UpdateManifestUrlTest` 4 + `UpdateErrorMappingTest` 4）；JVM **47 suites / 202 tests / 0 failures**（原 46/198；debug & kiosk）；bridge 22/22；gate 43/43。
- 构建：`build_release` 首次 2m20s、bridge 22/22、gate 43/43；debug 首轮 `3edb92e4…`（448,096,324 B）旧增量、debugTest `c7eef951…` 未变；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m00s）→ debug `70420242…`（447,713,105 B / 426.97 MB）；刷新 3s、gate 43/43；releaseTest `daf1d246…` 未变。
- 最终：kiosk `9ca0983ce43ad13313ba727ff1ea2cee3ccde2d37bd222dfdc8e4c1becbcb2a3`（297,251,847 B / 283.48 MB）、standalone `bfc35105d992bfff82c2d04507b3f1052272ff2f22ed9f88a242a65be9e7c2b6`（283.48 MB）、release `df8a7ae64b4958a1a33752a58f88cfbbbbd03d27419e6bf57d312dbd17858843`（283.48 MB）、debug `70420242fe28121ce4c07a66ef0087c924f73beac7561ff9b2a16717e1089491`（426.97 MB）、debugTest `c7eef951…3218d0`（0.78 MB）、releaseTest `daf1d246…4ff9fd`（0.79 MB）。
- 真机（最终 kiosk，18:55:40 安装，拉回 SHA-256 `9ca0983c…` 与 dist 一致）：临时回环 updateUrl，先停 HTTP：检查更新→「暂时无法检查更新 / 无法连接更新服务器，请检查 WiFi 或稍后重试 / 重新检查」；起回环服务供已签名 dummy 清单→重新检查→发现新版本→下载→「更新包 SHA-256 校验失败，已丢弃下载文件」，按钮「重新检查」；不离开设置页把清单换成已签名 v36→点重新检查→「已是最新版本 v0.4.0 / 当前构建 37 已是更新源的最新版本（v0.4.2-ota-target / 36）」。停服务、移 reverse、updates 空、恢复原 config（`{testMode:true,fillerEnabled:true}`，0600）；强停重启后主界面 3 轮 A2UI 对话（最新中文回复卡片+17:34 时间脚注）、空草稿恢复；设备 versionCode 37 / lastUpdateTime 18:55:40。
- 设备最终：main 21143 + asr 21162 + tts 21169 + frpc 21209；resumed t131、Kiosk LOCKED、visitor /health ok/v1.2.0；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 18:58:06；审计末行仍 Round71 锚点行；DSH 声谈 44 会话未变。
- 干净克隆（HEAD `f18ee39`，mainDirty=False）**首次即全匹配**：`BUILD SUCCESSFUL in 3m 57s`、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=266.6s`、exit 0**、`CLEAN-CLONE PASS`；六项哈希与本地构建完全一致（证明构建后仅注释修改不影响字节码）；克隆内全量 JVM 单测通过。证据：`round74-clean-clone-pass.log`、`round74-clean-clone-build.log`、`round74-clean-clone-gate.json`。
- 边界：DNS/超时/TLS 映射仅 JVM 单测（未真机搭自签 HTTPS/公网 HTTPS 更新源）；映射后 UI 不显示原始技术细节；下载失败后主按钮为重新检查（瞬时网络失败需再点下载）；`PENDING_USER_ACTION`/静默安装失败/90s 超时/回滚仍未真机演练；无 instrumentation。

### Round 75 记录（纯验证：OTA 网络异常中文提示真机补验，2026-12-22 19:05–19:20；无代码/APK 改动）

- 基线：HEAD `3e1555f`；kiosk `9ca0983c…`（Round74，18:55:40 安装，拉回 SHA-256 与 dist 一致）。原 config（`{"testMode":true,"fillerEnabled":true}`，47B/0600）备份并测后恢复；临时加 `updateUrl` 逐项测试。
- ① TLS/自签证书：openssl 自签（CN=127.0.0.1、SAN IP:127.0.0.1）+ Python HTTPS 127.0.0.1:18443 + `adb reverse tcp:18443`；`https://127.0.0.1:18443/update-manifest.json` →「暂时无法检查更新 / 与更新服务器的安全连接失败（TLS/证书校验未通过）/ 重新检查」。测试私钥测后删除（`.cache/r75-tls` 仅公钥证书/脚本）。
- ② DNS：`https://nonexistent.invalid/update-manifest.json` →「无法解析更新服务器地址，请检查网络或更新地址」。
- ③ 超时：`https://192.0.2.1:18443/update-manifest.json`，等待 12s（connectTimeout 8s）→「网络超时，请检查 WiFi 后重试」。
- ④ 公网 HTTPS：`https://example.com/update-manifest.json`（主机 curl 同路径 404；根路径 200/577B）→ 设备经系统 CA 完成握手/HTTP，显示「读取更新清单失败：HTTP 404」；证明公网 TLS/HTTP 路径可用且状态码提示正常（非签名清单源，仅可达性/错误映射验证）。
- 清理/恢复：自签 HTTPS 服务停止（curl exit 7 connection refused、进程消失）；`adb reverse` 移除；updates 缓存空；原 config 恢复（0600，无 updateUrl）；强停重启后主界面恢复 3 轮 A2UI 对话（最新中文回复卡片、REPLAY、时间脚注 17:34）、空草稿 [31,716][449,779]；`agent_session.xml` 不变；`kiosk_audit.log` 末行仍 Round71 锚点行；设备仍 versionCode 37 / lastUpdateTime 18:55:40；未使用发布签名密钥。
- 最终设备：main 21721 + asr 21741 + tts 21746 + frpc 21786；resumed t132、Kiosk LOCKED、visitor /health ok/v1.2.0；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 19:09:31；DSH 声谈 44 会话未变。
- 边界：纯验证轮，无产品代码/dist 改动，故未重新构建或重跑干净克隆（Round74 HEAD `f18ee39` 的 CLEAN-CLONE PASS 仍适用于代码/APK）；真机演练均在 `check()` 阶段，下载阶段网络异常共用同一 `readableUpdateError` 但未单独真机制造；自签服务只用于触发证书失败，未做本地 CA 信任成功下载或真实签名 HTTPS 清单下载；公网 HTTPS 仅 example.com 返回 404。证据 `verification/audit-2026-12-21/round75-*`。

### Round 76 记录（纯验证：真实麦克风声学 PTT→离线 ASR→草稿，2026-12-22 19:10–19:30；无代码/APK 改动）

- 基线：HEAD `770cbe8`；kiosk `9ca0983c…`（Round74，18:55:40 安装，拉回一致）；config/设备版本未改。
- 长按注入：`adb input keyevent --longpress F9` 仅 106ms（正确触发「录音太短」）；直接 `sendevent /dev/input/event0` 无效；改用临时 root `app_process` helper（`round76-KeyHold.java`，反射 `InputManager.injectInputEvent` 发 F9 DOWN/保持/UP；删草稿用 F10）。`F300Keys` 日志确认真实按键与时长；helper 非产品代码，验证后 jar/脚本已从 `/data/local/tmp` 删除，源码仅存本地证据。
- 声源：设置页「试听中英混读」TTS（独立 `previewPlayer`）外放；`am start` 切回主界面后 `led_state` 仍活跃约 8.7s（主界面 `onPttDown` 只停自己的播放器）。真实麦克风 `AudioRecord(VOICE_RECOGNITION)` 采集。
- 第 1 次按住 6.013s（19:17:54.493→19:18:00.506）→ 真实离线 ASR 输出「对对对。嗯嗯。」插入草稿（提示「已插入光标位置；核对后按 B 发送。」，未自动发送；`round76-acoustic-attempt1-draft.xml/png`）。
- 第 2 次（撤销后草稿「对对对。」）按住 2.820s（19:19:26.450→19:19:29.270）→ 输出「o个。」追加为「对对对。o个。」（`round76-acoustic-attempt2-draft.xml/png`）。
- 结论：真实声学输入经真实麦克风、真实 PTT、真实离线 ASR 进入草稿；但外放→麦克风回环识别准确率差，输出为无意义片段，不能等同于真人近距离语音识别效果；对比 Round70 文件源清晰讲座音频可准确识别。
- 清理/最终：12 次真实 F10 删除键清空草稿 → 空草稿 [31,716][449,779]（撤销胶囊历史保留）；helper/脚本删除；试听结束、`led_state=idle`、LED pid 357 绿色待机；主界面恢复 3 轮 A2UI 对话（最新中文回复卡片+17:34 时间脚注）；main 21721+asr 21741+tts 21746+frpc 21786；Kiosk LOCKED、/health ok/v1.2.0；boot 221、auto_time=1、时钟 19:20:32；设备仍 versionCode 37 / lastUpdateTime 18:55:40；config 原样；审计末行仍 Round71 锚点行；DSH 声谈 44 会话未变。
- 边界：非人声近距离测试、识别不准确、未调媒体音量/未做额外声学调优；纯验证轮无产品代码/dist 改动，未重建/未重跑干净克隆（Round74 HEAD `f18ee39` 的 clean-clone PASS 仍适用）；无 instrumentation。证据 `verification/audit-2026-12-21/round76-*`。

### Round 77 验证（官方 build 37，Kiosk 审计哈希链 + 离线校验器，2026-12-22 19:30–20:10）

- 代码：`KioskAuditLog.kt` 新增链式路径（`chainFile` 非空）：行尾 `|seq=<n>|chain=<sha256>`，`chain=sha256(prevChain+"|"+payload+"|seq="+n)`（首条 `GENESIS`）；`kiosk_audit.chain` 存 `seq/oldestSeq/oldestPrev/head`；轮转时 `oldestSeq/oldestPrev` 重新锚定最早保留记录前驱；`verify()` 校验 legacy 前缀、链式数量/序号连续性、首条 oldestPrev、逐条 linkage、末尾 seq/head。`TeSettingsActivity.audit()` 与 `AppConfig.pin_migrated` 均传 `chainFile`；无 chainFile 调用保持旧格式。新增 `tools/release/verify_kiosk_audit.py`（离线镜像，`--log/--chain/--json`，exit 0/1）。`KioskAuditLogTest` 10/10（+4：链式/链头、legacy 前缀、篡改/删首尾/插入/截尾/坏链字段/缺链头/换 head、轮转后最早保留记录篡改检测）。
- 说明：开发中 v1（仅 seq/head、无 oldest 锚点）被单测发现可将「删除最早链式行」误判为轮转；改为 v2（每行 seq + oldestSeq/oldestPrev）修复。GENESIS 小写化 bug 亦由单测发现修复。最终只安装验证 v2。
- 测试/构建：JVM **47 suites / 206 tests / 0 failures**（原 47/202，+4；debug & kiosk）；bridge 22/22；gate 43/43。`build_release` 首次 2m31s；debug 首轮 `51da59f4…`（448,104,837 B）旧增量、debugTest `c7eef951…` 未变；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，58s）→ debug `3ea01f9b…`（447,713,105 B / 426.97 MB）；刷新 3s、gate 43/43；releaseTest `daf1d246…` 未变。
- 最终：kiosk `0dbd7a0f5b5009767ff0513363463a598bd0d4864e2f03b43e5ca475192bb7bd`（297,251,847 B / 283.48 MB）、standalone `e8c57957e7e4ad6fcc9a870007b644156db72c7652e15d92b2307747862435b0`（283.48 MB）、release `1defc16504e16d0a74571f7c1a53323f882f398bbaa774a3ae733f36d8dad7ad`（283.48 MB）、debug `3ea01f9bd49e8bb9d418e3a8998d705d108cf6d5649110cd8784dbd122c17344`（426.97 MB）、debugTest `c7eef951…3218d0`（0.78 MB）、releaseTest `daf1d246…4ff9fd`（0.79 MB）。
- 真机：安装 19:45:36，拉回 SHA-256 `0dbd7a0f…` 与 dist 一致。安装前把审计恢复为 39 行 legacy 备份并删除开发期链文件；触发两次良性「退出 Kiosk」默认拒绝：日志 41 行/2616B、链头 107B（均 0600 u0_a92）。第 40 行 `...|boot=221;up=13470803ms|seq=1|chain=7b4e6507…4012ffb`；第 41 行 `...|boot=221;up=13494353ms|seq=2|chain=1357b7a4…274633a0`；链头 `seq=2 oldestSeq=1 oldestPrev=GENESIS head=1357b7a4…274633a0`。
- 离线校验（`round77-verifier-output.txt`）：真机对 PASS「链完整：2 条链式记录」exit 0；旧 39 行无链头 PASS「仅旧格式记录（尚无链式记录）」exit 0。10 种篡改全部 FAIL exit 1：改首条/末条事件、删首条/末条链式行、追加无链行、改 chain 末位、替换 head、替换 oldestPrev、缺 chain、仅保留 legacy+原链头。
- 最终设备：main 24275 + asr 24293 + tts 24298 + frpc 24329；resumed t139、Kiosk LOCKED、visitor /health ok/v1.2.0；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 19:47:30；设备 versionCode 37 / lastUpdateTime 19:45:36；config 原样；主界面 3 轮 A2UI 对话（最新中文回复卡片+17:34 时间脚注）、空草稿恢复；`agent_session.xml` 不变；DSH 声谈 44 会话未变。
- 用法：`python tools/release/verify_kiosk_audit.py --log <拉取的 kiosk_audit.log> --chain <拉取的 kiosk_audit.chain>`（支持 `--json`；Windows PowerShell 建议 `python -X utf8` 以正确显示中文）。
- 干净克隆（HEAD `34cf9a4`，mainDirty=False）**首次即全匹配**：`BUILD SUCCESSFUL in 4m 24s`、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=293.3s`、exit 0**、`CLEAN-CLONE PASS`；克隆内全量 JVM 单测（47 suites / 206 tests，含 `KioskAuditLogTest` 10/10）通过。证据：`round77-clean-clone-pass.log`、`round77-clean-clone-build.log`、`round77-clean-clone-gate.json`。
- 边界：未加密哈希链（非 HMAC/签名），root/应用私有写权限者可重算整链与链头；无硬件密钥/远程锚定；39 行 legacy 前缀不在链保护内；链式记录与链头同时被删则退化为旧日志外观；链头与日志同目录，需成对采集；设备仅产生 2 条链式事件、未触发真机轮转（单测覆盖 300 条轮转）；Kotlin verify 由单测覆盖、真机用 Python 镜像；无 instrumentation。

### Round 78 记录（纯验证：真实公网 HTTPS OTA 交付 + Android 7 CA 信任发现，2026-12-22 20:00–20:20；无代码/APK 改动）

- 基线：HEAD `5f003ef`；代码/设备 kiosk `0dbd7a0f…`（Round77，19:45:36 安装，拉回一致）；clean-clone PASS 仍对应代码 commit `34cf9a4`。原 config `{"testMode":true,"fillerEnabled":true}`（47B）已恢复；临时 `/data/local/tmp/r78-*` 已删。
- **CA 信任发现**：Android 7.1 设备不信任 Let's Encrypt YE2 链：`https://httpbingo.org/base64/…` 上的同一已签名清单 → 设备「与更新服务器的安全连接失败（TLS/证书校验未通过）」（主机可访问；`httpbin.org`、`postman-echo.com`、`httpbun.com` 同为 YE2）。`httpbin.io`（Amazon RSA 2048 S23 → Amazon Trust Services）与 `example.com`（Cloudflare/SSL.com）可在设备完成 TLS。→ 生产 HTTPS 更新源须使用 Android 7 信任的 CA 链并在旧设备实测；已记入 `docs/ota-deployment.md` 第 8 节。
- **真实公网 HTTPS 交付**（`httpbin.io/base64/<urlencoded-base64>`；临时发布密钥签名 v38 清单 `0.4.2-ota-https-dummy`、`apkUrl` 为 61B dummy 的 HTTPS URL；签名后私钥立即删除，0 残留；清单仅本地证据）：
  - 检查更新：真实 TLS 拉取 + 验签成功 →「发现新版本 v0.4.2-ota-https-dummy / 版本代码 38 · 安装包 0.0 MB / 下载并安装」（`round78-case1-https-signed-manifest-available.xml/png`）。
  - 下载并安装：公网 HTTPS 取回 61B dummy（大小/SHA-256 与签名清单一致）→ 归档检查拒绝「更新下载未完成 / 更新包不是声谈安装包 / 重新检查」；updates 缓存为空；设备仍 `versionCode=37 / lastUpdateTime=19:45:36`（`round78-case2-https-download-not-apk.xml/png`）。
  - `https://httpbin.io/status/500` →「暂时无法检查更新 / 读取更新清单失败：HTTP 500 / 重新检查」（`round78-case3-https-http500.xml/png`）。
- 清理/最终：原 config 恢复（0600，无 updateUrl）；临时配置删除；私钥 0 残留；updates 空；强停重启后主界面恢复 3 轮 A2UI 对话（最新中文回复卡片、REPLAY、时间脚注 17:34）、空草稿；审计链未动（41 行 2616B + 107B，0600，seq=2 head=1357b7a4…）；设备 kiosk `0dbd7a0f…` 未变；main 25058 + asr 25077 + tts 25088 + frpc 25113；resumed t140、Kiosk LOCKED、visitor /health ok/v1.2.0；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 20:07:07；DSH 声谈 44 会话未变。
- 边界：纯验证轮，无产品代码/dist 改动，未重建/未重跑干净克隆（Round77 HEAD `34cf9a4` 的 clean-clone PASS 仍适用于当前代码/APK），本轮仅文档/证据提交；`httpbin.io` 为第三方公网 echo，仅交付测试清单/dummy，不是生产更新源；HTTPS dummy 仅走到归档校验失败（非 APK），安装阶段 PENDING/静默安装失败/超时/回滚仍未演练；Let's Encrypt YE2 失败是托管要求发现而非应用代码修复；无 instrumentation。证据 `verification/audit-2026-12-21/round78-*`。

### Round 79 验证（官方 build 37，ASR 实时预览/修正/释放延迟优化，2026-12-22 20:10–21:30）

- 代码：`AsrPreviewPacing.kt` 改为需求驱动（FIRST_DECODE_AUDIO_MS=300、MIN_GROWTH_AUDIO_MS=180、POST_DECODE_YIELD_MS=16；不再 max(1600, prevDecodeMs)）；新 `AsrFinalReuse.kt`（20ms 帧 RMS≥0.012 连续≥3 帧视为语音；静音尾≤6s 可复用，否则全量最终解码）；`VoiceEngine.kt` 最小解码 500→300ms、final 复用路径（仅标点）、F300AsrPerf 日志、线程数保留 4（2 更慢、3/4 波动内；warm-up 812ms 无明确收益未保留）；`MainActivity.kt` CaptureSession 增加 base/provisional/audioMs/lastPreviewedAudioMs/liveRevisions；每次 partial 更新 overlay 并从 base 重放暂定草稿（不进撤销栈）；松手/取消/失败/太短丢弃暂定，最终 `acceptRecognizedText` 只写一次；partialUi/final uiApplied 性能日志。测试：`AsrPreviewPacingTest` 3/3、`AsrFinalReuseTest` 6/6；全量 JVM **48 suites / 213 tests / 0 failures**（原 47/206，+1 suite/+7 tests）；bridge 22/22；gate 43/43。
- 构建：`build_release` 首次 2m23s；debug 首轮 `80a46f2a…`（448,125,753 B）旧增量、debugTest `c7eef951…` 未变；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，58s）→ debug `e598bdd7…`（447,729,489 B / 426.99 MB）；刷新 3s、gate 43/43；releaseTest `daf1d246…` 未变。最终：kiosk `4b95b88f09cd9fd65c7027fa7e52717b37b4cebcb1af6627063fa4d118e9f375`（297,251,847 B / 283.48 MB）、standalone `a20b8a35ca00b0f0c56fbc75534d5d3c571270742648667f849340d22545f6c2`（283.48 MB）、release `d55a99ab4fc5ffba5269fcaa83a77d8b54e72cf6e9c561b2006e5c4b0f705428`（283.48 MB）、debug `e598bdd77100e47af3786b5d65cae100f54ce8183794dc921f4239f588007fc5`（426.99 MB）、debugTest `c7eef951…3218d0`（0.78 MB）、releaseTest `daf1d246…4ff9fd`（0.79 MB）。
- 真机（xlarge；设置页试听 TTS 外放→真机麦克风→真实 F9 按住→真实离线 ASR；临时 root app_process helper 注 F9，测后 `/data/local/tmp/r76-keyhold.jar`、`r79-*` 已删；声学内容轮间有波动）：
  - 基线旧策略（4 线程，8s）：首字 2.970s；预览返回 2.970/6.104/10.309s；松手 7.986→草稿 12.953s（**松手→草稿 4.967s**）。
  - 优化中间构建（4 线程，8s）：首字 **0.655s**；返回 0.655/1.106/1.920/2.903/4.247/6.091/8.374s；松手 7.976，在途预览 8.374 返回（快照 4928ms/最终 7940ms，尾 3012ms 静音 RMS .0025/peak .0030/voicedRun 0）→ reuse=true，decodeMs=0，标点 187ms，草稿 **8.752s（松手→草稿 0.776s）**。
  - 最终包 `4b95b88f…` Run1（10s，松手时仍在说话）：首字 **1.219s**，**7 次修订**（1.219/2.422/3.297/5.191/6.424/7.894/10.127s，含 4→2 字符修正；松手前 `overlay=true draftMirror=true`，松手后 10.127s 只更新 overlay `draftMirror=false`）；尾 3476ms 持续语音（RMS .4496/peak .9268/voicedRun 65）→ reuse=false，全量解码 2608ms+标点 193ms；松手 9.982→草稿 **12.948s（松手→草稿 2.966s）**；草稿「你is that mehis each each at all flan speech？」。
  - 最终包 Run2（14s，尾部静音）：首字 **1.440s**，**6 次修订**（1.440/2.006/2.381/12.568/13.644/15.240s；静音期多次相同预览 changed=false 不计修订）；松手 13.990，在途预览 15.243 返回（快照 13312ms/最终 13960ms，尾 648ms 静音 RMS .0022/peak .0025/voicedRun 0）→ reuse=true，仅标点 186ms，草稿 **15.439s（松手→草稿 1.449s）**；草稿「嗯，好的好的，好的的的的，好的好的。」。
  - 短按复用（中间优化构建）：按 4.5s → 松手 4.493、草稿 4.746（0.253s）；按 3.2s → 松手 3.191、草稿 3.586（0.395s）。
- 最终设备：kiosk 安装 20:54:02，拉回 SHA-256 `4b95b88f…` 与 dist 一致；草稿已撤销为空（提示「已撤销上一步，草稿仍未发送。」）；主界面 3 轮 A2UI 对话（最新中文回复卡片、REPLAY、时间脚注 17:34）恢复；config 原样；审计链未动（41 行 2616B + 107B，seq=2）；main 28256+asr 28274+tts 28286+frpc 28310；resumed t177、Kiosk LOCKED、visitor /health ok/v1.2.0；LED 守护 pid 357 绿色待机；boot 221、auto_time=1、时钟 20:57:17；DSH 声谈 44 会话未变。
- 干净克隆（HEAD `bbdba00`，mainDirty=False）**首次即全匹配**：`BUILD SUCCESSFUL in 4m 16s`、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=286s`、exit 0**、`CLEAN-CLONE PASS`；克隆内全量 JVM 单测（48 suites / 213 tests，含 `AsrPreviewPacingTest` 3/3 与 `AsrFinalReuseTest` 6/6）通过。证据：`round79-clean-clone-pass.log`、`round79-clean-clone-build.log`、`round79-clean-clone-gate.json`。
- 边界：声学回环非真人说话；基线单次、优化/最终各单次或少量运行，非统计基准；离线 Paraformer 每次预览仍整段前向；松手时仍在说话的最坏延迟约 2.97–4.7s（在途预览不可取消 + 需全量解码），静音尾复用 0.25–1.45s；线程数 2 更慢、3/4 噪声内保留 4、warm-up 无明确收益未保留；未换模型、未改 `.so`/算子内核；overlay 全屏遮挡暂定草稿，录音中 uiautomator 因 ticker 不能稳定逐帧抓图，即时性由 `partialUi` 主线程日志+最终草稿 XML 证实；`F300AsrPerf` 仅耗时/长度不含文本；无 instrumentation。

### Round 80 验证（官方 build 37，Kiosk 审计设备绑定 HMAC + 应用内完整性校验，2026-12-22 21:05–22:10）

- 代码：新 `AuditMac.kt`（`AuditMacSigner` fun interface + `AndroidKeyStoreAuditSigner`：Keystore alias `f300_kiosk_audit_hmac_v1`，256 位 HMAC-SHA256，PURPOSE_SIGN+SHA-256，不可导出；`hasKey()` 判断 MAC 是否应启用）。`KioskAuditLog.kt`：链式行 `payload|seq=N|chain=<sha256>|mac=<hmac>`；`mac = HMAC-SHA256(key, "f300-kiosk-audit-v1|seq=N|chain=<chain>")`；链头 `mac`/`macFromSeq`（轮转保持）；`verify(file, chainFile, signer=null, requireMac=false)` 常量时间校验每条 MAC，拒绝缺失/降级/链头不一致；`AuditChainVerification` 增加 `macProtectedLines/macVerified/macFromSeq`。`TeSettingsActivity.kt`：`audit()` 传 signer；设置页 Kiosk 行下新增只读状态行（`contentDescription=Kiosk 审计完整性状态`），`onResume`/每次 `audit()`/Kiosk 切换后刷新；绿「正常 · N 条链式记录，M 条设备 MAC 校验通过」/「正常（仅哈希链）…」；红「异常 · 原因」。`AppConfig.kt`：`pin_migrated` 传 signer。`tools/release/verify_kiosk_audit.py`：支持可选 `|mac=`、`mac`/`macFromSeq`、`--require-mac`；JSON 增加 `macProtectedLines/macFromSeq/macVerified=false`；说明离线无密钥不能验 HMAC。
- 测试/构建：`KioskAuditLogTest` 15/15（+5：匹配 signer 才通过/错密钥/翻转 MAC；root 重算 SHA-256 链+链头后离线结构通过但应用 MAC 校验失败；升级 legacy 前缀+macFromSeq=3 且降级被拒；300 条带 MAC 轮转；legacy 链在 requireMac 下被拒）。全量 JVM **48 suites / 218 tests / 0 failures**（原 48/213，+5 tests；debug & kiosk）；bridge 22/22；gate 43/43。`build_release` 首次 2m57s；debug 首轮 `734df036…`（448,131,298 B）旧增量、debugTest `c7eef951…` 未变；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m1s）→ debug `77d34eca…`（447,729,489 B / 426.99 MB）；刷新 3s、gate 43/43；releaseTest `daf1d246…` 未变。最终：kiosk `4ff2b5c65d8cbd6f68a502573acb36665fee5ca4ab566519b15fe8780122b30c`（297,268,231 B / 283.50 MB）、standalone `1dad1fde538a01647d500659fa6d88966f0e3abfb8083c82e5730ec4eb55ec1d`（283.50 MB）、release `f29eba218a42e176c31212e33190a87743c7447d654b416413894da2f1a01eb6`（283.50 MB）、debug `77d34ecab69d4faaa5e35f72046117575d8cb917930da52511e6d20723e7fbd6`（426.99 MB）、debugTest `c7eef951…3218d0`（0.78 MB）、releaseTest `daf1d246…4ff9fd`（0.79 MB）。
- 真机（xlarge，原 Round79 kiosk 就地升级，保留 41 行/2616B + 107B 链）：
  - 升级初始：设置页「审计完整性：正常（仅哈希链）· 2 条链式记录；设备 MAC 尚未启用」。
  - 正路径：真实点「退出 Kiosk」两次（无 PIN）→ seq=3 `...13:18:41.510Z|exit_denied|reason=no_pin|boot=221;up=19023984ms|seq=3|chain=aa2a0b1c…2b656|mac=037d898e…5b616`、seq=4 `...13:19:08.704Z|exit_denied|reason=no_pin|boot=221;up=19051178ms|seq=4|chain=f28c1d7d…3b35ba|mac=ff304130…635773`；链头 `seq=4 / head=f28c1d7d… / mac=ff304130… / macFromSeq=3`；设置页依次绿色「正常 · 3 条链式记录，1 条设备 MAC 校验通过」「正常 · 4 条链式记录，2 条设备 MAC 校验通过」；`/data/misc/keystore/user_0` 出现 `10092_USRSKEY_f300_kiosk_audit_hmac_v1`。
  - 负路径 root 重算：备份后推送伪造对（seq=3 `reason=no_pin`→`reason=root_rewrote`，重算 seq3/4 SHA-256 链+链头 hash，保留旧 MAC）→ 设置页红色「审计完整性：异常 · 第 42 行（seq=3）设备 MAC 校验失败（日志/链头可能被 root 重算，或来自其它设备/密钥）」；离线 Python 对同一伪造对仅结构 PASS（`macVerified=false`，无设备密钥）。
  - 负路径降级：推送剥离 `|mac=` 与链头 `mac/macFromSeq` 的日志 → 设置页红色「审计完整性：异常 · 设备已启用审计 MAC，但链头缺少设备 MAC（可能被降级、回滚或链头被替换）」；离线 `--require-mac` FAIL。
  - 恢复：还原原 43 行/3056B 日志 + 189B 链（0600 u0_a92）→ 绿色恢复；安装最终 kiosk `4ff2b5c6…`（21:27:31）强停重启后仍绿色；最终文件 43 行/4 条链式/2 条 MAC（seq3..4）/macFromSeq=3，离线 `--require-mac` 结构 PASS（`macProtectedLines=2, macVerified=false`）。
- 最终设备：kiosk `4ff2b5c6…` 安装 21:27:31，拉回 SHA-256 与 dist 一致；main 30030 + asr 30050 + tts 30063 + frpc 30088；resumed t183、Kiosk LOCKED、visitor `/health` ok/v1.2.0；LED 守护 pid 357 绿色待机；config 原样；主界面 3 轮 A2UI 对话（最新中文回复卡片、REPLAY、时间脚注 17:34）+ 空草稿恢复；boot 221、auto_time=1、时钟 21:29:13；DSH 声谈 44 会话未变；临时 `/data/local/tmp/r80-*` 已删。
- 干净克隆（HEAD `c4e252b`，mainDirty=False）**首次即全匹配**：`BUILD SUCCESSFUL in 4m 33s`、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=302.7s`、exit 0**、`CLEAN-CLONE PASS`；克隆内全量 JVM 单测（48 suites / 218 tests，含 `KioskAuditLogTest` 15/15）通过。证据：`round80-clean-clone-pass.log`、`round80-clean-clone-build.log`、`round80-clean-clone-gate.json`。
- 边界：离线 Python 不能验证 HMAC（无设备密钥），只验 SHA-256 链+MAC 结构/链头；HMAC 防编辑后重算与降级，但不防整份审计/应用数据被清（同时销毁 Keystore 密钥）、旧快照回滚、root 以应用 UID 驱动；外部锚定仍为补充；设备 seq1..2 为 Round77 无 MAC 历史（macFromSeq=3），全新安装从 seq=1 起带 MAC；带 MAC 的轮转仅 JVM 300 条测试，设备 43 行未触发轮转；Keystore HMAC 仅本机验证、密钥不可导出（未声称硬件 backing）；`pin_migrated` 签名路径未真机触发；新状态行仅 xlarge 默认字号验证；无 instrumentation。

### Round 82 验证（官方 build 37，ARMv7 NEON LayerNorm/RMSNorm 落地，2026-12-22 22:15–23:20）

- 代码/原生：`tools/native/mlas/layernorm_neon32.h` → 嵌入 ORT `onnxruntime/core/mlas/lib/layernorm.cpp`（ARMv7 NEON；`MlasLayerNormF32` 无平台内核时使用）；`tools/native/patches/onnxruntime-1.28.2-armv7-neon.patch` 重新生成（11 文件，46,792 B，新增 `layernorm.cpp`）；`generate_native_optimization_patches.py` 加入该文件；新增微基准 `tools/native/mlas/layernorm_bench.cpp` + `build_layernorm_bench.sh`、`tools/native/mlas/qgemm_bench.cpp` + `build_qgemm_bench.sh`（QGEMM 单线程基线与正确性，3.1–3.4 GFLOP/s、与朴素参考一致）。
- 构建：重编 ORT 增量 `cmake --build ... --target onnxruntime -j 4` → 新 `libonnxruntime.so` 14,246,216 B SHA-256 `0cc155f92fde01eb49837fe1f52164bb48698769bccb85fa2d9460543ed867c2`（旧 `c59a8113…` 备份）；`build_release.ps1` 首次 15s、bridge 22/22、gate 43/43，JVM 48 suites/218 tests；debug 首轮 `85d75433…`（461,979,823 B）旧增量、debugTest `c7eef951…` 未变；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m5s）→ debug `7add58f0…`（447,729,489 B / 426.99 MB）；刷新 3s、gate 43/43；releaseTest `daf1d246…` 未变。最终：kiosk `762dc83d92c13c08c01205ac8a9f3ae70dcb4d8376c3383357ad9b80db12d005`（297,268,231 B / 283.50 MB）、standalone `6698c46a85500eeae65b4a245b9f99d46f865d5dbf2f5df3d4c905214e798db8`（283.50 MB）、release `69f578b02a7ff10651ba3c34cc6e98d1f6f4e442a31db9535870f053ac11d496`（283.50 MB）、debug `7add58f027d9d5a5edae6df7f52ad061fcce60b4acc524c057a103b45ef5d67c`（426.99 MB）、debugTest `c7eef951…3218d0`（0.78 MB）、releaseTest `daf1d246…4ff9fd`（0.79 MB）。
- 微基准/画像：NEON LayerNorm vs 标量 Welford：N=320 1.492→0.317 ms（4.71×）、N=560 0.102→0.018 ms（5.79×）、N=1280 0.986→0.195 ms（5.07×），maxAbs≤2.4e-6；设备 per-op（同 T=94/4 线程/3 runs）：LayerNorm **118.2→61.4 ms/run（−48.1%）**，非 Loop 合计 **2417.0→2341.2 ms/run（−3.1%）**；DQMM 1036.7→1032.4、Add 197.4→196.8、Transpose 133.2→134.6、MatMul 107.7→101.1、FusedMatMul 77.5→71.9。
- 真机：新 lib 的 ORT profiler `token_num=30`、logits 1x30x8359；sherpa C API 文本不变，decode 1787/1804→1815/1748 ms（均值 −0.8%，噪声内）；安装最终 kiosk `762dc83d…`（22:39:54，拉回一致），ASR ready 20.3s / TTS ready 38.0s；真实声学 PTT（试听 TTS→真机麦克风→F9 8s）草稿「this is a t t ege in a tall fine speech。」，final `audioMs=7940 decodeMs=2374 punctuateMs=177 chars=40`（旧可比 2515–2608 ms，单次）；草稿撤销为空；设置页审计绿「正常 · 4 条链式记录，2 条设备 MAC 校验通过」；主界面 3 轮 A2UI 对话+17:34、空草稿恢复；main 568+asr 586+tts 600+frpc 636；resumed t188、Kiosk LOCKED、visitor /health ok/v1.2.0；LED pid357 绿色待机；config 原样；审计 43 行/3056B+189B 链未动；boot 221、auto_time=1、时钟 22:44:21；DSH 声谈 44 会话未变；临时研究文件已删。
- 干净克隆（HEAD `55db76f`，mainDirty=False）**首次即全匹配**：`BUILD SUCCESSFUL in 4m 41s`、`BRIDGE 22/22 passed`、`RELEASE GATE: PASS (43/43)`、**`compared=6 mismatches=0 elapsed=311.6s`、exit 0**、`CLEAN-CLONE PASS`；克隆内全量 JVM 单测（48 suites / 218 tests）通过；六项 APK（kiosk `762dc83d…`、standalone `6698c46a…`、release `69f578b0…`、debug `7add58f0…`、debugTest `c7eef951…`、releaseTest `daf1d246…`）逐字节一致。证据：`round82-clean-clone-pass.log`、`round82-clean-clone-build.log`、`round82-clean-clone-gate.json`。
- 边界：LayerNorm 占比小，端到端收益小/部分噪声内；两遍均值/方差 maxAbs≤2.4e-6；仅 test_zh + 一次声学 PTT，无广泛 WER/TTS 听感回归；仅 ARMv7；最大热点仍 DQMM/QGEMM（42.9%）。

### Round 85 验证（0.4.1 / BUILD 38 正式发布 + 真实 37→38 OTA，2026-12-22 23:25–23:55）

- 版本升级：`app/build.gradle` `versionCode 38` / `versionName '0.4.1'`；`build_release.ps1` 复制 `docs/release-notes-$versionName.md`（修正单引号插值 bug）；`verify_clean_clone.ps1` 版本 `0.4.1`；`verify_release_artifacts.py` 文件名/dist/版本断言更新为 0.4.1/38；新增 `docs/release-notes-0.4.1.md`、`deploy/update/update-manifest-0.4.1.example.json`（发布密钥签名，占位主机；旧 0.4.0 示例移除）。
- 构建：首次 `BUILD SUCCESSFUL in 3m26s`，JVM 48 suites / 218 tests（debug & kiosk，0 failures），bridge 22/22，仅因 release-notes 路径单引号 bug 在复制阶段失败；修复后 3s、bridge 22/22、**RELEASE GATE PASS 43/43（versionCode 38/0.4.1）**；强制 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m）→ debug `883e0d51…` 不变（447,729,489 B / 426.99 MB）、debugTest `756242b0…`（820,243 B）；刷新 3s、gate 43/43。
- 最终产物：kiosk `eb1e203de86f2a312682ca2abd2781b06b8c19ea3ef589c356ac3cb7c8e31fe8`（297,268,231 B / 283.50 MB）、standalone `eb3f10667ee68022c3e23ae9f557f5c90e48800f81d671448e95698a5f8559fc`、release `d676b53c3b83bda9e0e5a3780f2635dece934f1e65544b47421076d0e192f7d0`（均 297,268,211 B / 283.50 MB）、debug `883e0d51f4a6f6fa7d9c3e29137140d47a2936ad258f686ba8e2442bc7dccc57`（447,729,489 B / 426.99 MB）、debugTest `756242b00dbd99fe38c4efedf809b4f99ad59c3044f0a33a99b265fcc269001b`（820,243 B / 0.78 MB）、releaseTest `95a24a988e7344110c64671a2dd744d198b7cedb5e3d227e1ca6530514829c0e`（826,819 B / 0.79 MB）。
- **真实 37→38 OTA**：回环 HTTP + `adb reverse tcp:18080 tcp:18080`，发布密钥签名清单（临时导出 PKCS12/OpenSSL 后删除私钥，key_left=0，`--public-key` 自校验）；设备设置页发现「v0.4.1 / 38 / 283.5 MB」→ 下载并安装：23:36:49 `silent session created id=166403558 apkBytes=297268231 target=0.4.1/38 deviceOwner=true` → 23:37:13 `silent session committed` → 23:37:24 换包/自动拉起，82s 内 `versionCode=38 / versionName 0.4.1`，`lastUpdateTime=2026-12-22 23:37:24`、`firstInstallTime=2026-12-21 16:46:50` 不变；无 `PackageInstallerActivity`/`hyst` 白名单。升级后 main 3724+asr 3745+tts 3751+frpc 3809、resumed t190、LOCKED、DO 保留、`/health` ok/v1.2.0、LED 绿色；会话/草稿/agents.xml/conversation.xml/审计 3056B+189B 链/Keystore 三密钥全部保留；设置页 `v0.4.1 / BUILD 38` + 审计绿色。还原原 config（47B）、清 updates 缓存、停 HTTP 服务、移除 reverse、删临时文件后重启：main 4074+asr 4108+tts 4113+frpc 4146、resumed t191、LOCKED、`/health` ok、草稿空、3 轮 A2UI 对话+17:34、boot 221、时钟 23:39:45；拉回 kiosk SHA-256 `eb1e203d…` 与 dist 一致。
- 边界：回环 HTTP 而非真实 HTTPS/CDN/移动网络；失败/PENDING/超时/回滚/断电分支仍未真机演练；非 DO 仍受 OEM 白名单；单设备；未重跑声学 PTT（ASR ready 20.2s/TTS ready 37.9s 日志 + 进程/健康/配置/审计均验证；38 与 37 业务字节相同，仅版本元数据变化）。**干净克隆 HEAD `aafdd6e`（mainDirty=False）首次即全匹配**：BUILD SUCCESSFUL 4m37s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 306.5s、exit 0、CLEAN-CLONE PASS；六项 0.4.1 APK（kiosk `eb1e203d…`、standalone `eb3f1066…`、release `d676b53c…`、debug `883e0d51…`、debugTest `756242b0…`、releaseTest `95a24a98…`）逐字节一致。证据 `verification/audit-2026-12-21/round85-*`。

### Round 86 验证（0.4.1/38 失败分支演练 + OTA 拒绝提示修复，2026-12-23 00:00–00:30）

- 演练 1：临时 release 签名 `0.4.2-ota-fail/39`、minSdk 29（仅 build 目录，非交付）；清单验签/下载后安装前被应用校验拒绝（「更新包不是声谈安装包」），设备保持 38。
- 演练 2：临时 debug 签名 `0.4.2-ota-badsig/39`（非交付）；下载后 `F300Ota: silent install refused: update APK signer does not match installed app`，设备保持 38。**发现 bug**：旧 `TeSettingsActivity.openSystemInstaller` 在 DO 拒绝时回退系统安装器，显示误导性的「系统安装未完成/厂商白名单」。
- 修复：新增 `UpdateStartFailure`（TITLE「更新包无法安装」、BUTTON「重新检查」、`detail(reason)`）；DO 拒绝时清空 `downloadedUpdate`、状态 `ERROR_CHECK`、显示真实原因、按钮「重新检查」，不再回退系统安装器；`DeviceOwnerInstaller` 注释更新；新增 `UpdateStartFailureTest`（2 项）。JVM **52 suites / 233 tests / 0 failures**（debug & kiosk）。
- 重建 0.4.1/38（同 versionCode 38，仅产品修复+测试；kiosk 哈希由 `eb1e203d…` → `2fae64a5…`）：`build_release` 3m12s、bridge 22/22、gate 43/43；强制 `--rerun-tasks` 59s 归一 debug `f77a71c9…`；刷新 3s、gate 43/43。最终：kiosk `2fae64a50e0298312327fae6dbde0b45b5bf4efccf3bd5306bd3334795b2cb5d`（297,268,231 B / 283.50 MB）、standalone `ecd2431a46c02b8c8f9036b8907abfd6b0705dea8df3c2f7c6f4092eaebe2af7`（297,268,211 B）、release `146e4bc027a6708bd9d82d8b2e9c7cb5689da71a0fe1ffc6674ab53418d2b100`（297,268,211 B）、debug `f77a71c9264005405bc4935cf18d309b65b59251658ffd732986f1d9edbabfae`（447,729,489 B / 426.99 MB）、debugTest `756242b0…`（820,243 B）、releaseTest `95a24a98…`（826,819 B）。`deploy/update/update-manifest-0.4.1.example.json` 按最终 kiosk 重新签名（占位主机；canonical payload `68766baa…e689e`）。
- 真机：`adb install -r` 最终 kiosk 覆盖旧 38（`lastUpdateTime=2026-12-23 00:04:58`，`firstInstallTime` 不变）；重跑 badsig 演练：`00:07:13.931 silent install refused`，UI「更新包无法安装 / 已拒绝安装：更新包签名与当前应用不一致。请从官方更新源重新检查更新，或联系管理员确认更新包签名与来源。」+「重新检查」；点「重新检查」重新发现 v0.4.2-ota-badsig，按钮生效；无「系统安装未完成/白名单」文字；设备保持 38/0.4.1，拉回 kiosk SHA-256 `2fae64a5…` 与 dist 一致。
- 清理/最终态：还原原 config 47B、清 updates 缓存 0 文件、停 HTTP 服务 pid 18884、移除 adb reverse、删临时签名密钥/临时包/临时文件；main 6907+6922+asr 6941+tts 6952+frpc 6987、resumed t194、LOCKED、`/health` ok/v1.2.0、审计 3056B+189B 链未动、主界面回复卡+REPLAY+空草稿、boot 221、auto_time=1、时钟 00:08:39。边界：minSdk 包走的是安装前校验而非 PackageInstaller FAILED；真实 commit 失败/PENDING/超时/回滚仍未演练；最终 38 通过 `adb install -r` 安装（37→38 OTA 在旧 38 构建上已验证，最终构建仅多拒绝提示修复+测试）；未重跑声学 PTT。**干净克隆 HEAD `a110736`（mainDirty=False）首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 4m42s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 312.1s、exit 0；六项最终 APK 逐字节一致；克隆内 JVM 52/233 通过。证据 `round86-*`。

### Round 87 验证（签名备用更新源 mirrors + 回退；0.4.1/38 最终重建 `2fae64a5…`，2026-12-23 00:30–01:00）

- 代码：`UpdateSigning.kt` canonicalPayload/verify 增加可选 `mirrors`（非空时追加 `mirrors` 标记行+逐个 URL；旧清单/空数组保持原 v1 payload）；`AppUpdater.kt` `UpdateManifest.mirrors/apkUrls`、parser 校验 1–8 个非空 HTTPS/回环 URL、相对清单解析、去主源/去重、>8/不安全 URL 拒绝；`download()` 主源→备用源顺序尝试，任一失败（连接/超时/TLS/HTTP 非 2xx/大小/SHA/包名/版本）丢弃 `.part` 并切下一源，全部失败报「…（已尝试 N 个更新源）」，取消不切源；`sign_update_manifest.py` 支持 optional mirrors；示例清单占位主源+备用源重新签名（canonical `53d7c166…ed421`；临时私钥删）。
- 测试：`StatusAndUpdateTest` +2 项；JVM **52 suites / 233 tests / 0 failures**（debug & kiosk）；签名工具临时 RSA 验证旧 payload 不变、mirrors 行追加、CLI 自校验通过。
- 构建：`build_release` 2m8s、bridge 22/22、gate **43/43**、JVM 52/233；debug 首轮 `90346a30…`；强制 `--rerun-tasks`（67 tasks，1m2s）→ debug `f77a71c9…`（447,729,489 B / 426.99 MB）、debugTest `756242b0…`（820,243 B）；刷新 3s、gate 43/43。最终：kiosk **`2fae64a50e0298312327fae6dbde0b45b5bf4efccf3bd5306bd3334795b2cb5d`**（297,268,231 B / 283.50 MB）、standalone `ecd2431a46c02b8c8f9036b8907abfd6b0705dea8df3c2f7c6f4092eaebe2af7`（297,268,211 B）、release `146e4bc027a6708bd9d82d8b2e9c7cb5689da71a0fe1ffc6674ab53418d2b100`（297,268,211 B）、debug `f77a71c9264005405bc4935cf18d309b65b59251658ffd732986f1d9edbabfae`（447,729,489 B）、debugTest `756242b0…`、releaseTest `95a24a98…` 未变。
- 真机回环演练：临时清单 v39 `0.4.2-ota-fail`，`apkUrl=http://127.0.0.1:18081/...`（关闭端口），`mirrors=[http://127.0.0.1:18080/...]`；新 kiosk `adb install -r`（`lastUpdateTime=2026-12-23 00:38:48`、`firstInstallTime` 不变）；设置页发现 v0.4.2-ota-fail/39（286.2 MB）→ 下载：主源 18081 拒绝→备用源 18080 于 00:39:52 `GET /F300-ShengTan-0.4.2-ota-fail.apk 200`，下载完成后被安装前校验拒绝，UI「更新下载未完成 / 更新包不是声谈安装包（已尝试 2 个更新源）」+「重新检查」；设备保持 38/0.4.1。证明 mirrors 回退与多源失败提示生效。
- 清理/最终态：还原 config 47B、清 updates 缓存 0、停 HTTP 服务 pid 21392、移除 adb reverse、删临时密钥/文件；旧 R86 进程 6907/6987 在 `adb install -r` 后残留，已显式 kill 并重启；最终单实例 main 8963+asr 8981+tts 8992+frpc 9023、resumed t199、LOCKED、`/health` ok/v1.2.0、LED pid357 绿色待机、审计 3056B+189B 链未动、config 原样、回复卡+REPLAY+空草稿、boot 221、auto_time=1、时钟 00:43:31；拉回 kiosk SHA-256 `2fae64a5…` 与 dist 一致。
- 边界：未实际使用 GitHub Release 镜像（GitHub HTTPS 本轮不可达，本地提交待推）；真实 HTTPS 镜像的 API24 证书链/302/速度待真机验证；无断点续传，切源从头下载；>8 源拒绝；旧清单兼容；临时目标被安装前校验拒绝，未进入 PackageInstaller；未重跑声学 PTT。**干净克隆 HEAD `9fffd6f`（mainDirty=False）首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 4m38s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 307.3s、exit 0；六项最终 APK 逐字节一致；克隆内 JVM 52/233 通过。证据 `round87-*`。

### Round 88 验证（Range 断点续传 + 磁盘空间预检；0.4.1/38 最终重建 `2fae64a5…`，2026-12-23 01:00–01:25）

- 代码：新增 `UpdateDownloadPlan.kt`（`DownloadAction`、`actionFor(existing,total,code,Content-Range)`、`freeSpaceError`、`megabytes`）；`AppUpdater.download()` 增加磁盘预检、`.part.meta`（`sha256:size`）绑定、`Range` 请求、206 严格 `Content-Range` 校验、已有字节重建 SHA-256、200/范围不符重置、416 重置、中途断连同源重试一次、切 mirrors 继续续传、校验失败丢弃完整文件、成功删 meta、全部失败保留有用半成品；`UpdateDownloadPlanTest` 4 项。
- 测试：JVM **52 suites / 233 tests / 0 failures**（debug & kiosk）；`build_release` 2m7s、bridge 22/22、gate **43/43**；强制 `--rerun-tasks`（67 tasks，1m）→ debug `f77a71c9…`（447,729,489 B / 426.99 MB）、debugTest `756242b0…`；刷新 3s、gate 43/43。
- 最终产物：kiosk **`2fae64a50e0298312327fae6dbde0b45b5bf4efccf3bd5306bd3334795b2cb5d`**（297,268,231 B / 283.50 MB）、standalone `ecd2431a46c02b8c8f9036b8907abfd6b0705dea8df3c2f7c6f4092eaebe2af7`（297,268,211 B）、release `146e4bc027a6708bd9d82d8b2e9c7cb5689da71a0fe1ffc6674ab53418d2b100`（297,268,211 B）、debug `f77a71c9264005405bc4935cf18d309b65b59251658ffd732986f1d9edbabfae`（447,729,489 B）、debugTest `756242b0…`、releaseTest `95a24a98…` 未变。`deploy/update/update-manifest-0.4.1.example.json` 按最终 kiosk 重新签名（canonical `ab6262b4…b1a1b0`；临时私钥删）。
- 真机演练：`adb install -r` 最终 kiosk（`lastUpdateTime=2026-12-23 01:02:36`、`firstInstallTime` 不变）；临时清单 v39 `0.4.2-ota-fail`（单源 `http://127.0.0.1:18080/...`，目标 minSdk 29 300,102,651 B，sha `f874ddec…`）；自定义 `range_server.py`：首次无 Range GET 200 发送 8,388,608 B 后断连（01:03:45）→ 01:03:46 `GET apk Range=bytes=8388608- -> 206 bytes 8388608-300102650/300102651 (291714043 bytes)`；App 完整下载通过大小/SHA-256 后被安装前校验拒绝，UI「更新下载未完成 / 更新包不是声谈安装包」+「重新检查」；设备保持 38/0.4.1。
- 清理/最终态：还原原 config 47B、清 updates 缓存 0、停 range server pid 10056、移除 adb reverse、删临时密钥/文件；kill 残留旧进程后重启，最终单实例 main 9634+asr 9653+tts 9664+frpc 9695、resumed t204、LOCKED、`/health` ok/v1.2.0、LED pid357 绿色待机、审计 3056B+189B 链未动、config 原样、回复卡+REPLAY+空草稿、boot 221、auto_time=1、时钟 01:06:05；拉回 kiosk SHA-256 `2fae64a5…` 与 dist 一致。
- 边界：回环 HTTP 自定义服务器验证 Range；真实 HTTPS/CDN/GitHub 的 Range/证书链/302/速度待真机；未在真实满盘/弱网下演练；无并行分块；临时目标被安装前校验拒绝；未重跑声学 PTT。**干净克隆 HEAD `e809a1f`（mainDirty=False）首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 4m41s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 310.5s、exit 0；六项最终 APK 逐字节一致；克隆内 JVM 52/233 通过。证据 `round88-*`。

### Round 90 验证（弱网组合演练：断连同源重试→镜像回退→镜像 Range 续传；纯验证，无产品改动，2026-12-23 01:50–02:05）

- 临时清单 v39 `0.4.2-ota-fail`：`apkUrl=http://127.0.0.1:18081/...`（主源），`mirrors=[http://127.0.0.1:18080/...]`；目标为临时 release 签名 minSdk 29 APK（300,102,651 B，sha `f874ddec…`，非交付）；发布密钥签名（canonical `cd4253f8…`）。自定义 `mirror_resume_server.py`：镜像 18080 提供清单+APK Range/206；主源 18081 无 Range 请求返回 200 发送 8,388,608 B 后断连，带 Range 请求返回 503。设备两端 `adb reverse`（18080/18081）。
- 首轮只 reverse 18080：主源在设备侧连接失败 → 直接走镜像全量（日志 `mirror GET no-range -> 200 full`），证明回退但未续传；补 `adb reverse tcp:18081` 后重试：`01:51:47 primary GET no-range -> 200 then DROP after 8388608 bytes` → `01:51:48 primary GET Range=bytes=8388608- -> 503` → `01:51:48 mirror GET Range=bytes=8388608- -> 206 bytes 8388608-300102650/300102651 (291714043 bytes)`；App 完成下载，通过大小/SHA-256 后被安装前校验拒绝，UI「更新下载未完成 / 更新包不是声谈安装包（已尝试 2 个更新源）」+「重新检查」；设备保持 38/0.4.1。证明「断连同源重试→镜像回退→镜像续传」组合生效。
- 清理/最终态：还原 config 47B、清 updates 缓存 0、停双服务器 pid 10352、移除两个 reverse、删临时密钥/文件；kill 全部旧进程后重启，最终 main 10879+10899+asr 10917+tts 10924+frpc 10984、resumed t209、LOCKED、`/health` ok/v1.2.0、LED pid357 绿色待机、审计 3056B+189B 链未动、config 原样、回复卡+REPLAY+空草稿、boot 221、auto_time=1、时钟 01:53:41；kiosk SHA-256 `2fae64a5…` 与 dist 一致。无产品改动，R89 干净克隆 PASS（`297fcf3`）仍适用。边界：回环 HTTP；真实 GitHub/HTTPS CDN 的 Range/证书链/302/速度未实测；临时目标被安装前校验拒绝；无并行分块；未重跑声学 PTT。证据 `round90-*`。

### Round 89 验证（审计链头外部锚定显示；0.4.1/38 最终重建 `2fae64a5…`，2026-12-23 01:30–01:50）

- 代码：新增 `KioskAuditAnchor.kt`（`shortHead` 8+6 hex 校验/规范化；`statusLine` 仅正常结果追加 `· 链头 <short>`，异常/无链头/旧仅哈希链保持原提示；`contentDescription` 暴露完整 64-hex 链头与 `MAC 起始序号`）；`TeSettingsActivity.renderAuditIntegrity()` 改用上述格式化并设置 contentDescription；新增 `KioskAuditAnchorTest` 3 项。
- 测试/构建：JVM **52 suites / 233 tests / 0 failures**（debug & kiosk）；`build_release` 2m7s、bridge 22/22、gate **43/43**；强制 `--rerun-tasks`（67 tasks，59s）→ debug `f77a71c9…`（447,729,489 B / 426.99 MB）、debugTest `756242b0…`；刷新 3s、gate 43/43。最终：kiosk **`2fae64a50e0298312327fae6dbde0b45b5bf4efccf3bd5306bd3334795b2cb5d`**（297,268,231 B / 283.50 MB）、standalone `ecd2431a46c02b8c8f9036b8907abfd6b0705dea8df3c2f7c6f4092eaebe2af7`（297,268,211 B）、release `146e4bc027a6708bd9d82d8b2e9c7cb5689da71a0fe1ffc6674ab53418d2b100`（297,268,211 B）、debug `f77a71c9264005405bc4935cf18d309b65b59251658ffd732986f1d9edbabfae`（447,729,489 B）、debugTest `756242b0…`、releaseTest `95a24a98…` 未变。示例清单重新签名（canonical `8f8b9f7e…f73888`；临时私钥删）。
- 真机：`adb install -r` 最终 kiosk（`lastUpdateTime=2026-12-23 01:31:18`、`firstInstallTime` 不变）；设置页审计行显示「审计完整性：正常 · 4 条链式记录，2 条设备 MAC 校验通过 · 链头 f28c1d7d…3b35ba」bounds [32,510][448,560]；contentDescription「Kiosk 审计完整性状态：正常 · 4 条链式记录，2 条设备 MAC 校验通过 · 完整链头 f28c1d7df0443e3becd5618829a55b8881087299459361699ff3504aee3b35ba · MAC 起始序号 3」；与链文件 head/macFromSeq=3 一致；审计 43 行/3056B + 189B 链 mtime 21:20 未动。
- 清理/最终态：kill 残留旧进程 9634/9695 后单实例 main 10022+asr 10040+tts 10051+frpc 10082、resumed t208、LOCKED、`/health` ok/v1.2.0、LED pid357 绿色待机、config 原样 47B、回复卡+REPLAY+空草稿、ASR ready 20.1s/TTS ready 39.3s、boot 221、auto_time=1、时钟 01:32:32；拉回 kiosk SHA-256 `2fae64a5…` 与 dist 一致。
- 边界：仅提供显示/人工记录；无自动定期上报/管理端或 OTA 对账；屏上短指纹 14 hex（56 bit）供人工抄录，完整 64-hex 仅在 contentDescription；异常不显示链头；整份数据+Keystore 重建后需靠记录值比对发现；本轮未产生新审计事件、未重跑声学 PTT。**干净克隆 HEAD `297fcf3`（mainDirty=False）首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 4m38s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 307.8s、exit 0；六项最终 APK 逐字节一致；克隆内 JVM 52/233 通过。证据 `round89-*`。

### Round 100 验证（TTS 客观听感/OOV 初测 + 设备 instrumentation 事故；纯验证，无产品改动，2026-12-23 04:30–05:00）

- 安装 release 测试 APK（`com.f300.aiptt.test`，release 签名），运行既有 instrumentation：
  - `PronunciationProbeInstrumentedTest`：OK（1 test，73.6 s）；生成 13 个 WAV 到 `/sdcard/Android/data/com.f300.aiptt/files/tts-probes/`。该测试用 `VoiceEngine.ensureTts()`（原始 Matcha，非生产 Piper 路由）。Whisper base.en/tiny 转写：AI→Only soda / Don't leave me, Xiao Yan；hello→Hello talk / Hello Jo；Hello F300, this is an offline English test.→Hello, have some practices and offer your English test. / Hello, I'm Sunba, this is an official English test.；Agent WiFi→Go chintweisa / Go to the外 side.；not AI content→Not your easy account intent. / Let's go inside Conan tent.；混合句 tiny→本机测试回复不是OV小艺人内容。小模型+孤立短词有局限，但提示 Matcha 英文 OOV 弱。
  - `TtsQualityInstrumentedTest`：OK（1 test，56.3 s）；生产 TtsClient 路由 + PcmPlayback 处理；中文 3 句生产 ASR 回读 **3/3 准确**（zh_check 仅问号/句号差异）；生产英文 `quality-en_hello.wav` 4.88 s → base.en「Hello, welcome to SHENGTAN, this is our Flying English Test.」、tiny「Hello, welcome to S-H-E-N-G-T-A-N. This is AirFline English Test.」——品牌与句式可辨，offline 被误听为 Flying/AirFline（需人工/更大模型确认）。
- **设备事故**：TtsQuality 结束（04:36:27）后设备从 ADB/USB 消失；`adb devices` 空、重启 adb server 无效、无 DOSMONO USB PnP 设备、`fastboot devices` 空；持续轮询 >10 分钟未恢复。与 Round 58 记录一致：该 DOSMONO Android 7 ROM 上 instrumentation 触发 InstrumentationWatcher NPE/system_server 崩溃。**当前设备不可达，最终 app/审计/健康状态未核验，需物理断电/重新插拔恢复**；测试包 `com.f300.aiptt.test` 与 `/sdcard/Android/data/com.f300.aiptt/files/{tts-probes,benchmark}/` 测试 WAV 仍在设备上，恢复后需 `adb uninstall com.f300.aiptt.test` 并清理测试 WAV、复核审计/配置/健康；**后续避免在该 ROM 上运行 app instrumentation**。
- 证据：`round100-tts-whisper-quality.json`、`round100-whisper-probe-results.json`、`round100-whisper-production-en-quality.json`、`round100-tts-quality.json`、`round100-pronunciation-instrument.log`、`round100-ttsquality-instrument.log`、`round100-tts-wavs/`（17 WAV）。无产品代码/APK 改动；R91 干净克隆 PASS（`542b1f1`）仍适用。

### Round 99 验证（单次连续 75 轮声学长稳 28 分 39 秒；纯验证，无产品改动，2026-12-23 03:56–04:36）

- 方法同 R97，75 轮连续执行（03:56:44→04:25:23，每轮约 22–23s），每 5 轮采 PSS/堆/温度/电量/PID；本轮跳过逐轮撤销，草稿累积后统一清理。
- 采样：PSS 46,419（start）→44,410→47,782→50,943→51,289→48,793→51,896→48,582→**52,591（after40 峰值）**→50,698→47,350→49,950→46,441→47,825→52,017→**52,173（after75）** KB；44.4–52.6 MB 锯齿波动，无单调上升；Native 13,705→15,321（峰值 17,633）、Dalvik 8,507→12,583、Java 9,360→13,440 KB；zone0 29,975→37,825 m°C（+7.85°C）、zone1 30,956→38,996 m°C（+8.04°C）；电池 100%/20.0°C；PID 15600,15619,15631,15663 全程稳定。
- 日志：`F300AsrPerf` 179 行（final=true 5、预览 54、partialUi 51），FATAL 0、E AndroidRuntime 0、ANR 0、F300Ota 0。
- 草稿：跳过撤销后累积 186 字（短/填充词）；结束后 63 次撤销（首轮 45 次至 58 字 + 18 次至 0）清空；最终主界面回复卡+REPLAY+空草稿+「已撤销上一步，草稿仍未发送。」；审计 3056B+189B 链 mtime 21:20 未变、config 原样、`/health` ok/v1.2.0、Kiosk LOCKED、LED pid357 绿色待机、boot 221、auto_time=1、时钟 04:31:06。
- 边界：单次 28 分 39 秒（略不足 30 分钟）；累计 R95+R96+R97+R99 = 135 轮约 55 分钟；未含 OTA/审计事件风暴/重启/弱网/飞行模式；草稿非准确率测试；温度升至 37.8/39.0°C 无热节流/崩溃，非热箱测试；无产品代码/APK 改动，R91 干净克隆 PASS（`542b1f1`）仍适用。证据 `round99-*`。

### Round 98 验证（模型/数据集许可复核；文档，无产品代码改动，2026-12-23 03:50–04:05）

- 新增 `docs/model-license-review-0.4.1.md`：核对生产实际打包的 ASR/标点/Matcha/Vocos/Piper 模型 SHA-256 与随包 README/MODEL_CARD；更新 `THIRD_PARTY_NOTICES.txt`。
- 关键发现：Piper `en_US-lessac-low` 的随包 MODEL_CARD 写明 Dataset=Blizzard 2013 lessac、License=`https://www.cstr.ed.ac.uk/projects/blizzard/2013/lessac_blizzard2013/license.html`（未复核；Blizzard 数据常带研究/非商业限制）→ 公开/商业分发前视为潜在 blocker；ASR（ModelScope crazyant）、标点（iic）、Matcha/Vocos 均无随包许可文本，上游条款未复核；软件组件许可文本（ORT MIT、kaldi-native-fbank Apache-2.0、sherpa-onnx Apache-2.0、Material Icons Apache-2.0）已齐。
- 判定：内部受控试点可带记录风险继续；公开/商业分发许可未通过，需法务/负责人复核或替换英文声音。
- 附：尝试用 `app_process` AudioRecord（root 与 setuid 10092 包装）采集 TTS 外放供 Whisper base.en 转写；两种方式均 segfault，未取得音频，助手/临时文件已删，**未形成 TTS 听感结论**。无产品代码/APK 改动，R91 干净克隆 PASS（`542b1f1`）仍适用。证据：`docs/model-license-review-0.4.1.md`、`THIRD_PARTY_NOTICES.txt`、`THIRD_PARTY_ONNXRUNTIME_LICENSE.txt`、`THIRD_PARTY_KALDI_NATIVE_FBANK_LICENSE.txt`。

### Round 97 验证（第三轮声学压力采样 30 轮 + 许可清单更新；纯验证/文档，无产品代码改动，2026-12-23 03:28–03:48）

- 方法同 R96，30 轮每轮约 23–28s；每 5 轮采 PSS/堆/温度/电量/PID；本轮跳过逐轮撤销，草稿累积后统一清理。
- 采样：PSS 45,700（start）→51,012→51,235→51,959→**52,357（after20 峰值）**→51,922→**49,911 KB（after30）**；Native 15,299→16,545（峰值 17,657）、Dalvik 6,515→9,111（峰值 12,311）、Java 7,368→9,964（峰值 13,164）；zone0 30,760→36,255 m°C（+5.50°C）、zone1 31,760→37,388 m°C（+5.63°C）；电池 100%/20.0°C；PID 15600,15619,15631,15663 稳定。首 5 轮 +5.3 MB 后进入 51–52.4 MB 平台期，末次回落至 49.9 MB，非单调增长。
- 日志：`F300AsrPerf` 169 行（final=true 5、预览 final=false 54、partialUi 36→实际 40），FATAL 0、E AndroidRuntime 0、ANR 0、F300Ota 0。
- 草稿：跳过撤销后累积 85 字（多为「没的。嗯。嗯。没的o的。…」短/填充词）；结束后 27 次撤销（84→…→0）清空；最终主界面回复卡+REPLAY+空草稿+「已撤销上一步，草稿仍未发送。」；审计 3056B+189B 链 mtime 21:20 未变、config 原样、`/health` ok/v1.2.0、Kiosk LOCKED、LED pid357 绿色待机、boot 221、auto_time=1、时钟 03:43:23。
- 许可清单：`THIRD_PARTY_NOTICES.txt` 刷新为 0.4.1/38 实际资产（INT8 声学/Vocos；Piper FP32；ASR/标点模型 SHA-256/大小；本地修改的 ORT 1.28.2 MIT、kaldi-native-fbank Apache-2.0 说明）；新增 `THIRD_PARTY_ONNXRUNTIME_LICENSE.txt`（1,073 B）与 `THIRD_PARTY_KALDI_NATIVE_FBANK_LICENSE.txt`（11,358 B）；模型再分发条款仍未独立确认。
- 边界：累计 60 轮约 26.5 分钟跨三轮（R97 单独 30 轮约 11.5 分钟），仍非单次连续 30–60 分钟长稳；未含 OTA/审计事件风暴/重启/弱网；草稿非准确率测试；许可更新为来源说明/文本补齐，非法律放行。无产品代码/APK 改动，R91 干净克隆 PASS（`542b1f1`）仍适用。证据 `round97-*`。

### Round 96 验证（扩展声学压力采样：20 轮约 9.5 分钟；纯验证，无产品改动，2026-12-23 03:06–03:22）

- 方法同 R95；20 轮每轮 28s；每 2 轮采 PSS/堆/温度/电量/PID（`round96-soak20-samples.txt`）。
- 采样：PSS 40,493（start）→42,170→43,349→46,205→47,417→48,763→**50,104（after12 峰值）**→**44,508（after14 回落）**→44,868→46,655→47,593 KB（after20）；Native 12,761→15,339、Dalvik 4,048→7,359、Java 4,900→8,212 KB；zone0 31,545→36,255 m°C、zone1 32,564→37,388 m°C；电池 100%/20.0°C 全程不变；PID 15600,15619,15631,15663 全程稳定。
- 日志：`F300AsrPerf` 155 行（final=true 5、预览 final=false 50、partialUi 36），FATAL 0、E AndroidRuntime 0、ANR 0、F300Ota 0。
- 草稿：本轮逐轮 uiautomator dump 在负载下多数失败（脚本记录 draftLen=0）且撤销点未命中，草稿累积为「嗯嗯。没的。嗯。嗯。嗯。」（13 字，含撤销提示）；结束后手动 6 次撤销（12→10→8→6→3→0）清空；最终主界面回复卡+REPLAY+空草稿+「已撤销上一步，草稿仍未发送。」。
- 完整性/最终态：审计 43 行/3056B+189B 链 mtime 21:20 未动、config 原样 47B、`/health` ok/v1.2.0、Kiosk LOCKED、LED pid357 绿色待机、boot 221、auto_time=1、时钟 03:17:23。无产品改动，R91 干净克隆 PASS（`542b1f1`）仍适用。边界：20 轮约 9.5 分钟（累计 30 轮约 15 分钟）仍非 30–60 分钟长稳；PSS 峰值后回落提示 GC/分配器释放而非单调泄漏，但需更长 soak 确认；未含 OTA/审计事件风暴/重启/弱网；草稿非准确率测试。证据 `round96-*`。

### Round 95 验证（短时声学压力/稳定性演练；纯验证，无产品改动，2026-12-23 02:56–03:15）

- 方法：最终 0.4.1/38 设备（main 15600/asr 15619/tts 15631/frpc 15663）；每轮：设置页试听 TTS（427,77→240,483，等 4.5s）→ 回主界面 → 临时 KeyHold（F9 按住 5000ms key 139）→ 等 5s → dump 草稿 → 动态点「撤销上一步」→ 等 0.9s；10 轮，每轮 27–28s，共约 5 分钟；开始前 `logcat -c`，结束删 helper/临时文件。
- 结果：10 轮草稿 7 非空/3 空（含「嗯。」「对对嗯。」「没的。」等短句；第 1 轮为混杂长句），非准确率测试；`F300AsrPerf` 187 行（final=true 5、预览 decode final=false 61、partialUi 45）；FATAL 0、E AndroidRuntime 0、ANR 0、F300Ota 0。
- 资源：温度 zone0 30760→33115 m°C（30.76→33.12°C）、zone1 32564→33368 m°C（32.56→33.37°C）；电池 100%→100%、20.0°C→20.0°C；Native Heap 7035→12725 KB、Dalvik 1761→6476 KB、Java 2504→7328 KB；末次 `TOTAL 40537` KB（未采基线总 PSS，堆增长可能含 JIT/缓存，需更长 soak 复核）；进程 PID 不变。
- 完整性：审计 43 行/3056B + 189B 链 mtime 21:20 未变、head `f28c1d7d…` 未变；config 原样 47B；MainActivity resumed t222、Kiosk LOCKED、`/health` ok/v1.2.0、LED pid357 绿色待机、回复卡+REPLAY+空草稿、提示「已撤销上一步，草稿仍未发送。」；boot 221、auto_time=1。
- 边界：仅 10 轮约 5 分钟短时压力，非 30–60 分钟长稳；未采基线总 PSS；未含 OTA/审计事件风暴/重启/弱网混合；TTS 预览音量/输出不稳导致部分草稿为空/填充词；无产品改动，R91 干净克隆 PASS（`542b1f1`）仍适用。证据 `round95-*`。

### Round 94 验证（GitHub Release 直连真机尝试；阴性，纯验证，无产品改动，2026-12-23 02:50–03:10）

- 主机：公开 `cli/cli` v2.62.0 release asset `gh_2.62.0_checksums.txt`（1856 B，sha `89dc6f52…`）curl HTTP 200 获取成功；`gh_2.62.0_windows_amd64.zip` HEAD 显示 302→release-assets、200、Content-Length 13,139,194、Accept-Ranges: bytes，但主机下载在 1,077,504 B 中断（missing close_notify）。
- 清单：临时签名 v39 `0.4.2-github-transport`，`apkUrl` 直指 GitHub checksums.txt URL，sha256/size 为该 1856 B 资产；canonical `3d2c0468…`；本地 18080 提供清单 + adb reverse 18080。设备发现「v0.4.2-github-transport / 39」。
- 设备：两次点「下载并安装」→「正在下载 v0.4.2-github-transport… / 取消下载」→ 约 30s（首次）/23s（重试）后 UI「更新下载未完成 / 网络超时，请检查 WiFi 后重试」；updates 目录为空；设备保持 38/0.4.1；未进入 SHA/归档校验。本机清单服务两次 GET 200。结论：当前设备 Wi-Fi 直连 GitHub 连 1.8 KB 都超时，不宜作直连/唯一更新源；GitHub 仅可考虑作经稳定代理/网络的备用镜像。
- 清理/最终态：还原 config 47B、清 updates 缓存 0、停清单服务器 pid 24704、移除 reverse、删临时密钥/文件；kill 旧进程后单实例 main 15600+asr 15619+tts 15631+frpc 15663、resumed t221、LOCKED、`/health` ok/v1.2.0、LED pid357 绿色待机、config 原样、审计 3056B+189B 链未动、回复卡+REPLAY+空草稿、boot 221、auto_time=1、时钟 02:50:25；kiosk SHA-256 `2fae64a5…` 与 dist 一致。无产品改动，R91 干净克隆 PASS（`542b1f1`）仍适用。证据 `round94-*`。

### Round 93 验证（取消 + 强停 + 重启后 Range 续传；纯验证，无产品改动，2026-12-23 02:40–03:10）

- 限速服务器 `slow_range_server.py`（18080）：无 Range 200 慢流（64KiB/20ms）；Range 请求 206 快速剩余。清单 v39 `0.4.2-ota-fail`（单源，临时 minSdk 29 目标 300,102,651 B，sha `f874ddec…`；发布密钥签名 canonical `82a881ee…`）。
- 过程：02:40:52 清单 GET → 02:41:10 无 Range 慢流开始；约 10s 后取消（UI「已取消下载 / 更新包尚未安装，可以重新下载。」+「重新下载」）；`updates/` 保留 `update.apk.part` 104,988,672 B 与 `update.apk.part.meta` 74 B（`f874ddec…:300102651`）。`am force-stop` 后重启，重开设置页检查更新（02:42:30 清单 GET）→ v0.4.2-ota-fail/39 → 点下载 → 服务器 `02:42:50 GET Range=bytes=104988672- -> 206 bytes 104988672-300102650/300102651 (195113979 bytes), fast`；App 续传完成，通过大小/SHA-256 后被安装前校验拒绝，UI「更新下载未完成 / 更新包不是声谈安装包」+「重新检查」，设备保持 38/0.4.1，updates 缓存清空（0）。
- 另：尝试真实 GitHub Release 传输（`https://github.com/cli/cli/releases/download/v2.62.0/gh_2.62.0_windows_amd64.zip`，13,139,194 B；主机 HEAD 302→release-assets、200、Accept-Ranges: bytes），但主机 curl 下载在 1,077,504 B 中断（`schannel: server closed abruptly`），后续 checksums 多次 curl 35/28 失败；**未在设备上执行 GitHub 下载，GitHub 真机传输结论不成立**；部分 gh.zip 未使用。
- 清理/最终态：还原 config 47B、清 updates 缓存 0、停服务器 pid 20904、移除 reverse、删临时密钥/文件；kill 旧进程后单实例 main 14973+asr 14991+tts 15002+frpc 15026、resumed t220、LOCKED、`/health` ok/v1.2.0、LED pid357 绿色待机、config 原样、审计 3056B+189B 链未动、回复卡+REPLAY+空草稿、boot 221、auto_time=1、时钟 02:44:46；kiosk SHA-256 `2fae64a5…` 与 dist 一致。无产品改动，R91 干净克隆 PASS（`542b1f1`）仍适用。证据 `round93-*`。

### Round 92 验证（大字体退出 PIN 弹窗；纯验证，无产品改动，2026-12-23 02:35–02:50）

- `ui.xml` 已有 `font_scale=xlarge`；备份原 config 47B；写临时 config 仅含预计算 `kioskExitPinHash`（PBKDF2-HMAC-SHA1 30000 次、16B salt、32B hash；PIN 1234；无明文 → 无 `pin_migrated` 审计事件）；重启打开设置页滚动到底；审计/链 mtime 21:20 未变。
- 点「退出 Kiosk」[349,370][448,431] → 弹窗节点：标题「退出 Kiosk」[63,293][416,332]；说明「请输入 4–8 位管理员 PIN 以解除单应用锁定。连续 5 次错误将锁定 30 秒。」[32,332][447,415]（3 行完整）；EditText「输入退出 PIN」[32,415][447,488]（73px 高，数字密码输入）；Button「取消」[244,493][326,554]（82×61）；Button「确认退出」[326,493][432,554]（106×61）。全部在 480×800 屏内、无截断/重叠；弹窗底约 554。
- Back 取消：`kiosk_audit.log/chain` mtime 仍 21:20（3056B/189B 未变）；`kiosk_guard.xml` 仍 65B mtime 06:35（无错误次数/锁定）；无新审计事件。恢复原 config 47B、kill 旧进程重启；最终单实例 main 14160+asr 14178+tts 14183+frpc 14213、resumed t218、LOCKED、`/health` ok/v1.2.0、LED pid357 绿色待机、config 原样、审计 3056B+189B 链未动、guard 65B 未动、回复卡+REPLAY+空草稿、boot 221、auto_time=1、时钟 02:36:04；kiosk SHA-256 `2fae64a5…` 与 dist 一致。
- 边界：仅验证布局/触控目标/取消安全性；未做错误/锁定/正确退出流程（会改审计/guard/Kiosk 状态）；TalkBack 仍无包未测；候选卡 xlarge/对比度仍待；无产品改动，R91 干净克隆 PASS（`542b1f1`）仍适用。证据 `round92-*`。

### Round 91 验证（真实 PackageInstaller 失败 + 持久失败提示修复；0.4.1/38 最终重建 `2fae64a5…`，2026-12-23 02:00–02:30）

- 演练：临时 release 签名 v39 `0.4.2-ota-missinglib`（297,268,279 B，sha `6bd1f2a5…`；临时 `app/build.gradle` version 39/0.4.2-ota-missinglib + AndroidManifest 加不存在的必需 `uses-library com.f300.ota.missinglib.drill`，构建后均 `git checkout` 还原；非交付）；清单发布密钥签名（单源 18080，canonical `708cc0b7…`）；`adb install -r` 前设备为最终 38。
- 结果：`02:03:21.124 silent session created id=1460809233 apkBytes=297268279 target=0.4.2-ota-missinglib/39 deviceOwner=true` → `02:03:45.041 silent session committed id=1460809233` → 系统重启 HOME（旧进程 10879 `Invalid task, not in foreground`，新进程 12609）→ `02:03:57.217 session result status=7 phase=FAILED message=INSTALL_FAILED_MISSING_SHARED_LIBRARY: ... requires unavailable shared library com.f300.ota.missinglib.drill`；`UpdateInstallReceiver` 写 `update_install_result.xml`（status=7、原始消息、version 0.4.2-ota-missinglib/39、at=1797962637196）；包保持 38/0.4.1。**这是首个真实 PackageInstaller FAILED 结果（此前 minSdk 29 包在安装前即被应用校验拒绝）。**
- 发现 bug：失败安装重启 HOME 导致原 Settings 轮询随进程销毁，重开设置页显示默认状态，已持久化失败结果未展示。修复：`UpdateInstallResult.kt` 新增 `PersistedInstallNotice`/`UpdateInstallNotice.forPersisted`；`TeSettingsActivity.onResume` 调 `showPersistedInstallNoticeIfAny()` 一次性显示并清空 prefs；`pollSilentInstall` 消费后也清空；新增 `UpdateInstallNoticeTest` 4 项。
- 测试/构建：JVM **52 suites / 233 tests / 0 failures**（debug & kiosk）；`build_release` 2m8s、bridge 22/22、gate **43/43**；强制 `--rerun-tasks`（67 tasks，59s）→ debug `f77a71c9…`（447,729,489 B / 426.99 MB）、debugTest `756242b0…`；刷新 3s、gate 43/43。最终：kiosk **`2fae64a50e0298312327fae6dbde0b45b5bf4efccf3bd5306bd3334795b2cb5d`**（297,268,231 B / 283.50 MB）、standalone `ecd2431a46c02b8c8f9036b8907abfd6b0705dea8df3c2f7c6f4092eaebe2af7`（297,268,211 B）、release `146e4bc027a6708bd9d82d8b2e9c7cb5689da71a0fe1ffc6674ab53418d2b100`（297,268,211 B）、debug `f77a71c9264005405bc4935cf18d309b65b59251658ffd732986f1d9edbabfae`（447,729,489 B）、debugTest `756242b0…`、releaseTest `95a24a98…` 未变。示例清单重新签名（canonical `789121d4…`；临时私钥删）。
- 真机验证修复：安装新 kiosk（`lastUpdateTime=2026-12-23 02:12:55`、`firstInstallTime` 不变）；打开设置页（persisted prefs 仍为 status=7 记录）→ UI 显示「后台安装未完成」/「更新包与当前系统不兼容：INSTALL_FAILED_MISSING_SHARED_LIBRARY: Package couldn't be installed in /data/app/com.f300.aiptt-1: Package com.f300.aiptt requires unavailable shared library com.f300.ota.missingl」+「更新包仍保存在本机；可点「重新检查」重新获取更新后重试，或联系管理员。」/「重新检查」；审计行仍「… · 链头 f28c1d7d…3b35ba」；随后 `update_install_result.xml` = `<map />`（已消费不重复）。
- 清理/最终态：还原 config 47B、清 updates 缓存 0、停服务器 pid 25088、移除 reverse、删临时密钥/文件；kill 全部旧进程（12609/12678 等）后单实例 main 13343+asr 13361+tts 13373+frpc 13404、resumed t216、LOCKED、`/health` ok/v1.2.0、LED pid357 绿色待机、审计 3056B+189B 链未动、config 原样、回复卡+REPLAY+空草稿、boot 221、auto_time=1、时钟 02:15:30；拉回 kiosk SHA-256 `2fae64a5…` 与 dist 一致。
- 边界：真实 FAILED（status 7）已演练；PENDING/90s 超时/commit 前失败/断电/回滚仍未演练（PENDING/SUCCEEDED 仅 JVM 测试）；原始详情按 180 字符截断；未重跑声学 PTT。**干净克隆 HEAD `542b1f1`（mainDirty=False）首次即 CLEAN-CLONE PASS 6/6**：BUILD SUCCESSFUL 4m43s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 312.9s、exit 0；六项最终 APK 逐字节一致；克隆内 JVM 52/233 通过。证据 `round91-*`。

### Round 122（goal round 113）：Agent 侧 frpc 管理器 + 产品化缺口评估（纯主机工具/文档，无 APK 改动，2026-12-23 17:20–18:10）

- 事件与恢复：用户误删主机 `C:\workspace\software\frp`（含 Agent 侧 frpc.exe）→ F300 内置 frpc 完好但 UI「0 在线」。从回收站恢复 `frpc.exe`（17,434,624 B，`-v` 0.72.1，SHA-256 `2963409d1b4cdc60b00b36993fae695b2de2c5bebeafec6fdafc7b2c57094583`）到 `C:\workspace\software\frp\frpc.exe`，以 `.cache\frp\frpc-agent-dsh.toml` 重启主机代理（`f300-dsh-local` → 127.0.0.1:11435），日志 login/proxy success，隧道 `/health` HTTP 200，UI「1 个已绑定 Agent · 1 个在线 / 在线 · 隧道与 DSH 桥健康」。
- 新工具 `tools/agent-pairing/agent_frpc_manager.ps1`：`Status/Install/Start/Stop/Restart/InstallAutoStart/RemoveAutoStart/Help`。`Install` 校验 exe/zip 固定哈希（exe `2963409d…` 17,434,624 B / 官方 zip `a84999c4…`，来源 upstream `frp_sha256_checksums.txt`）、大小与 `-v` 版本后才复制；`Start` 拒绝未验证二进制，经 WMI `Win32_Process.Create` + `cmd` 重定向分离启动（避免后台 frpc 继承调用方管道导致 PowerShell 管道挂起），等待 `login to server success` + `start proxy success` 后写 `.cache\frp\agent-frpc-state.json`；`Stop` 仅停受管实例；`InstallAutoStart` 仅在显式调用时写每用户 Startup 文件夹 `.cmd`（本脚本不注册计划任务/服务）。
- 测试：Status 对原手工实例（pid 26576）exit 0；篡改 exe（同大小翻末字节 sha `985945ff…`）→ exit 3 不创建目标；16 B 假文件 → exit 3；沙箱安装 → OK，启动 pid 11472（3s 内 login+proxy success，管道正常返回），隧道 200，Stop 后 0 个 frpc；自启 `.cmd`（778 B）在沙箱 StartupDir 生成/删除，真实 Startup 未触碰；生产实例 Stop 手工 pid 26576 → Start pid 28096 → Restart pid 27708，Status exit 0（matchedBy=state），隧道 200 v1.2.0，UI 在线。
- 产品化发现：DSH 插件/桥接不随附 frpc，主机侧需用户自行下载/启动/保活；**Microsoft Defender 将官方 `frp_0.72.1_windows_amd64.zip` 判为威胁**（17:26:09 threatId 2147939874；12-17 还检测过 Downloads 下 `frpc.exe` threatId 335323），对外分发需代码签名/AV 白名单或自研隧道 SDK；无默认托管 frps/租户/计费。`docs/production-readiness-0.4.1.md` 新增 **4.1 产品化缺口** 表（Agent 侧分发守护、默认 frps 托管/租户/计费、信任与合规、模型许可/签名），并将过时 R100 设备可用性 OPEN 行更新为 R105 已关闭。被 Defender 标记的测试 zip 已删除；测试私钥未归档。
- 最终态：主机 frpc pid 27708 受管运行（state/log 见 `.cache\frp`）；F300 boot 225、frpc pid 15886、main 13934/asr 13955/tts 13968、MainActivity t90、LOCKED、无新崩溃；最终构建仍 `b3972946…`；R121 干净克隆 PASS（`2ccc6d4`）适用。证据 `round122-*`。

### Round 121（goal rounds 110–111）：FRP 隧道可选 TLS 证书固定；最终构建 `b3972946…`（2026-12-23 15:25–16:35）

- 背景：生产就绪 P1「frpc `transport.tls.enable=true` 但未校验证书」；R121 在内置 frpc 0.72.1 上实测 legacy 配置会与私有测试 CA 签发的服务器证书成功握手（MITM 风险），并实现可选固定。
- 生成器 `tools/agent-pairing/issue_invite.py`：可选配置 `frpTlsCa`（1+ PEM CERTIFICATE 块，≤16384 字符，CRLF 规范化）与 `frpTlsServerName`（DNS 主机名），须同时配置；URI 仅配置时追加 `frpTlsCa`/`frpTlsServerName`（旧 URI 逐字节不变）；Agent 侧 frpc 配置输出 `transport.tls.trustedCaFile` + `transport.tls.serverName`，`main()` 在 `--agent-frpc-out` 同目录写 `frps-ca.pem`（0600）；summary 加 `frpTlsPinned`/`frpTlsServerName`（不含 PEM）。新增 `tools/agent-pairing/test_issue_invite.py` 4 项（unittest）OK。
- F300：`FrpTlsPin`（`normalizeCaPem`/`isValidCaPem`/`isValidServerName`/`isValidCaFilePath`）；`AgentInvite.frpTlsCaPem/frpTlsServerName` + codec 编解码/严格校验；`AgentRecord`/`AgentRegistry` 字段与 toJson/fromJson（损坏 pin 失败关闭丢弃、保留 Agent）；`FrpClientSettings.trustedCaPem/tlsServerName`；`FrpConfigBuilder.build(settings, agents, trustedCaFilePath)` 仅固定时输出两行；`EmbeddedFrp.launch` 写 `no_backup/frp/frps-ca.pem`（属主可读写）并传绝对路径，`deleteConfig` 同时删除 CA。JVM 测试 +5（`FrpPairingTest` 7、`AgentInviteGeneratorCompatTest` 2、`AgentRegistryTest` 5）；JVM **55 suites / 260 tests / 0 failures**，bridge 22/22，gate 43/43。
- 真机（kiosk `b3972946…`，297,268,291 B，lastUpdateTime 16:08:45，boot_count 225 未变）：既有配对（无 pin）`frpc.toml` SHA-256 `c2e8fe60…` 安装前后一致、0 行 `trustedCaFile`、frpc pid 13990 运行、main 13934/asr 13955/tts 13968、MainActivity t90、LOCKED、`/health` ok/v1.2.0、LED 绿色、空草稿。内置 frpc 0.72.1 `verify -c`：legacy 与 pinned 配置均 `syntax is ok`。主机假 TLS frps（`ca2.pem` 测试 CA 签发 `server2.pem`，CN/SAN `frps.example.test`）+ `adb reverse tcp:17443`，设备内置 frpc 4 种测试配置（各 6s）：pinned-ok → TLSv1.3 握手成功、收到 12 B 登录前导 `0001000100000001005c0000`、frpc 报 `session shutdown`（假服务器关闭，预期）；pinned-badca → `x509: certificate signed by unknown authority`，服务器 `handshake-failed bad certificate`；pinned-badname（wrong.example.test）→ `x509: certificate is valid for frps.example.test, not wrong.example.test`；legacy → 与私有测试 CA 仍握手成功并发送 12 B（证实未校验证书风险）。
- 清理/最终态：停假服务器、移除 reverse、删 `/data/local/tmp/r121-*`；应用/隧道/审计/config 未动（frpc.toml 仍 `c2e8fe60…`、frpc 13990、boot 225、时钟 16:25:13、无新崩溃）。私钥未归档，仅归档测试证书公钥与配置（`round121-frp-tls-certs/`）。
- 最终产物（0.4.1/38）：kiosk `b39729466b1165a103611b403023c03d030c0dcc80048a71f7cdc1d0963cee85`（297,268,291 B）；standalone `1ab8c54332d2fa69b6479454c7e9ae5443c2a875146aba1ba1b097aa5eba2415`（297,268,271 B）；release `4296813061f95ca362c7227ad7f31cc6b2d64cd65d7da49c5387a13d1fdacc63`（297,268,271 B）；debug `3294075eca3fc608ac8994f20893169974ea73ca8602a39775528a89d586e654`（447,745,929 B）；debugTest `91ec4cb75a5a337baacd45bb69059ca8f2f608d7164b41eac44bbe0d0cf0382c`（820,291 B）；releaseTest `fb0358758ad303dc2999c509492c69c6e309d05eeaa75068d283032f3403e466`（1,031,619 B）。示例清单重签 canonical `eaba72b286557c4023205ea71ca7d7da942377080b9c8fafd69b6bba77867195`；旧 `bb1d6c23…` 被取代。证据 `round121-*`；边界：生产 frps 未部署受控证书；未真机重新配对/连真实 pinned frps；Agent 侧需用新配置部署；新构建 clean clone 见补记。

### Round 120（goal round 109）：审计锚点定时巡检/告警脚本（纯工具，无产品改动，2026-12-23 15:00–15:14）

- 新增 `tools/release/audit_anchor_watch.ps1`：参数 `-IntervalSeconds`（默认 60）、`-MaxCycles`（0=无限）、`-Ledger`、`-Alerts`、`-Adb`、`-Serial`、`-AnchorFile`、`-StopOnAnomaly`、`-Quiet`。每周期调用 `collect_audit_anchor.ps1`，把 `AUDIT-WATCH cycle=N at=… exit=… status=…` 写入 `.cache/audit-anchor-watch.log`；exit 3/4 追加告警行到 `-Alerts`（默认 `.cache/audit-anchor-alerts.log`），`-StopOnAnomaly` 立即结束；exit 2 记 WARN 继续。退出码：0=全部健康；3/4=本次运行记录过异常（取最近异常码，即使后续周期恢复健康）；2=无异常但结束时设备/锚点不可用。**不自行注册计划任务**；头部注释给出 `schtasks /Create /SC MINUTE /MO 5 ... -MaxCycles 1 -IntervalSeconds 0` 单周期触发与 MDM 使用示例。
- 真机（3 周期、间隔 2s、独立台账 `r120-watch-real-ledger.jsonl`、告警 `r120-watch-alerts.log`）：cycle1 `FIRST_SEEN`（07:09:18.750Z）、cycle2 `UNCHANGED_OK`、cycle3 `UNCHANGED_OK`（serial 2435319090000740、seq 4、head `f28c1d7df044…`、exportedAt 1798008080804）；台账 3 条；无告警文件；**exit 0**。
- 合成（本地锚点文件/test serial；未改设备审计）：fork + StopOnAnomaly → cycle1 `FORK_SUSPECTED` exit 3、1 条告警、cycles=1 anomalies=1、最终 exit 3；rollback → `ROLLBACK_SUSPECTED` exit 3、1 条告警、exit 3；ok=false → `VERIFICATION_FAILED` exit 3、1 条告警、exit 3；fork 后健康 2 周期（未 Stop）→ 告警 1 条、anomalies=1、最终 **exit 3**；adb 不存在 2 周期 → 两次 WARN、无告警文件、最终 exit 2。
- 设备未改动（仅 adb pull 读取）：boot_count 225、时钟 15:09:22、kiosk `bb1d6c23…`、审计 3056B+189B 链（mtime 13:36）、config 47B、锚点 exportedAt 1798008080804。无产品改动；R119 干净克隆 PASS（`1ea465b0`）仍适用。证据 `round120-*`。

### Round 119（goal round 108）：审计锚点持久待发队列 + JobScheduler 指数退避补发；最终构建 `bb1d6c23…`（2026-12-23 14:20–14:58）

- 功能：新增 `AuditAnchorOutbox.kt`（`AuditAnchorOutbox` + `AuditAnchorRetryJobService`）：`audit-anchor-pending.json` 原子写（temp+rename、重置 attempts）、`audit-anchor-pending.attempts` 计数、`MAX_JOB_ATTEMPTS=5`、`RETRY_MIN_LATENCY_MS=5000`、`RETRY_BACKOFF_MS=10000`、`JOB_ID=0x46533001`；JobInfo persisted + NETWORK_TYPE_ANY + exponential backoff；成功清空待发并 `jobFinished(false)`，失败且未达上限 `jobFinished(true)` 重新调度，达上限放弃（待发保留到下次恢复覆盖）。`MainActivity.exportAuditAnchor` 接入成功/失败分支；有效配置中移除上报地址时清理旧待发；`AndroidManifest.xml` 声明服务（`BIND_JOB_SERVICE`）。新增 `AuditAnchorOutboxTest` 3 项；JVM **55 suites / 255 tests / 0 failures**，bridge 22/22，gate 43/43。
- 真机（kiosk `bb1d6c23…`，297,268,291 B，lastUpdateTime 14:35:07，boot_count 225 未变；原 47B config 备份；临时 config `auditAnchorUrl=http://127.0.0.1:18086/audit-anchor`，服务器/反向隧道均未启动）：强停/启动应用 → `/data/data/com.f300.aiptt/files/audit-anchor-pending.json` **400 B** + `audit-anchor-pending.attempts`=`0`；`dumpsys jobscheduler`：`JOB #u0a92/1179856897: f8e63d1 com.f300.aiptt/.AuditAnchorRetryJobService`，**PERSISTED**，Network type: 1（ANY）。约 14:38:57 启动主机回环服务器 18086 + `adb reverse tcp:18086 tcp:18086`；服务器 **14:39:19 收到 POST 200 / 400 B / exportedAt=1798007880237 / X-F300-Audit-Anchor: f300-audit-anchor/1**；本地 `audit-anchor.json` exportedAt 同为 **1798007880237**（期间未重新打开应用）。JobScheduler 历史 START/STOP：`-4m56.958s`、`-4m46.601s`（+10.36s）、`-4m26.149s`（+20.45s）、`-3m45.712s`（+40.44s）≈ 14:38:08 / 14:38:18 / 14:38:39 / 14:39:19 → 前三次因端点/隧道未就绪失败，第四次成功（指数退避 10s/20s/40s 真机可见）；送达后待发文件与任务均清除（`JOB #u0a92/1179856897` 无待执行项，仅历史）。
- 清理/最终态：恢复原 47B config、停服务器 pid 21284、移除 reverse、kill 旧进程重启；无待发文件/任务残留；外部文件 `audit-anchor.json` + `updates/`（空）；锚点 exportedAt 刷新为 1798008080804（无上报地址）；审计字节不变（sha `def85c96…`/`0d3cdf4f…`，mtime 13:36）、config 47B、`/health` ok/v1.2.0、LED 绿色、空草稿；main 12861/asr 12879/tts 12890/frpc 12913、MainActivity t87、LOCKED、boot 225、时钟 14:42:05；无新崩溃（最后 04:36:27）。
- 最终产物（0.4.1/38）：kiosk `bb1d6c23a36c7263c1a721f502836d755c9bd54b1512e939f781cf27a49ea090`（**297,268,291 B**，较 R118 +60 B：manifest 新增 service）；standalone `672b6b6c23b19e32024ca5cdd90b3c29cc9e7c6bcecd8fcf57a0db0db9b659c8`（297,268,271 B）；release `8cc1b85c8d3267f8f3c86bfa6763303bd0c7d776f9b487934eb304ebd56321ed`（297,268,271 B）；debug `bfe866f7aa181297bc89595c3e525b95c31910a23c6d8cf8d8ea4399cdf76ed7`（447,745,929 B）；debugTest `2ce35dbd…`（820,259 B）；releaseTest `ec3efa62…`（826,819 B）。示例清单重签（size 修正为 297,268,291）canonical `2b6c95bb998227d4619a238d78e0ceda443406aaf85597a36c0c22a353da83da`；旧 `db2c592b…` 被取代。证据 `round119-*`；边界：最多 5 次后台尝试（实测 4 次）；超限后待发保留到下次恢复；跨重启持久任务未单独演练（仅 PERSISTED 标志）；设备实测回环 HTTP（无令牌）；新锚点覆盖旧待发；新构建 clean clone 见补记。

### Round 118（goal round 107）：审计锚点上报单次瞬时失败重试；最终构建 `db2c592b…`（2026-12-23 13:58–14:22）

- 功能：`AuditAnchorReporter.post` 对瞬时失败（I/O 异常/超时、HTTP 5xx、408、429）在 300ms 后重试一次（MAX_ATTEMPTS=2）；其他 4xx 立即返回 false；每次尝试新建连接并带相同头。`AuditAnchorReporterTest` 扩至 5 项（URL 策略；POST 头/正文/令牌；500×2→false 且 2 请求；500→204→true 且 2 请求；401 仅 1 次、429→204 重试成功）。JVM **54 suites / 252 tests / 0 failures**，bridge 22/22，gate 43/43。
- 真机（kiosk `db2c592b…`，lastUpdateTime 14:02:54，boot_count 225 未变；临时 config `auditAnchorUrl=http://127.0.0.1:18085/audit-anchor`；回环服务器首次 POST 500、之后 200）：seq1 14:03:10 status=500 exportedAt=1798005787527 → seq2 14:03:10 status=200 同一 exportedAt（约 300ms 后重试成功）→ seq3 14:03:14 status=200 exportedAt=1798005791948；锚点 ok=true、seq=4、head `f28c1d7d…3b35ba`、exportedAt=1798005791948 与最新接受 POST 一致。
- 清理/最终态：恢复原 47B config、停服务器 pid 18812、移除 reverse、kill 旧进程重启；审计字节不变（sha `def85c96…`/`0d3cdf4f…`，mtime 13:36）、config 47B、`/health` ok/v1.2.0、LED 绿色、空草稿；main 12146/asr 12164/tts 12176/frpc 12205、MainActivity t82、LOCKED、boot 225、时钟 14:04:28；无新崩溃（最后 04:36:27）。
- 最终产物（0.4.1/38）：kiosk `db2c592b3c521929f3c2986ddc4366180ebfc7c3c5e29d35fbb0885800e2801a`（297,268,231 B）；standalone `85dfd4112cdf62d7790c40c314e1b1818064b2f0e6332863bc65e9ddb9a487e3`；release `92e44c7a4594f5a886ff99c0d5559a3a03c96cb4ea2a586de99922005b7c068e`；debug `9806a5daff0b69fa96c7388944c7e6c654687c9890f7ca0db4532499dd90ed2a`（447,745,873 B）；debugTest `2ce35dbd…`（820,259 B）；releaseTest `ec3efa62…`（826,819 B）。示例清单重签 canonical `49a0ba7e6cbcfc22e6b9c95c3fb75c2c9800fa916e7abaa3db685317938b2af8`；旧 `10a81cc6…` 被取代。证据 `round118-*`；边界：仅单次重试/固定 300ms，无持久重试队列；设备实测回环 HTTP；生产 HTTPS 管理端未真机验证；新构建 clean clone 见补记。

### Round 117（goal round 106）：审计锚点远程上报支持 Bearer 令牌；最终构建 `10a81cc6…`（2026-12-23 13:42–13:58）

- 功能：`AppConfig.auditAnchorToken`（仅私有 config.json）；`AuditAnchorReporter.post(url,json,token)` 非空时加 `Authorization: Bearer <token>`，空令牌不加；`MainActivity.exportAuditAnchor` 传入。`AuditAnchorReporterTest` 扩展：令牌头正确送达、正文不含令牌、空令牌无 Authorization 头。JVM **54 suites / 250 tests / 0 failures**，bridge 22/22，gate 43/43。
- 真机（kiosk `10a81cc6…`，lastUpdateTime 13:44:18，boot_count 225 未变；临时 config `auditAnchorUrl=http://127.0.0.1:18084/audit-anchor`、`auditAnchorToken=s3cr3t-demo-token`；回环服务器要求 Bearer 否则 401）：收到 2 次 POST（13:44:32/13:44:36），`Authorization: Bearer s3cr3t-demo-token`、accepted=true、各 400 B、`X-F300-Audit-Anchor: f300-audit-anchor/1`、正文不含令牌、exportedAt 1798004670267/1798004673478（与最新锚点一致）；锚点 ok=true、seq=4、head `f28c1d7d…3b35ba`。
- 清理/最终态：恢复原 47B config（无 URL/令牌）、停服务器 pid 3148、移除 reverse、kill 旧进程重启；审计字节不变（sha `def85c96…`/`0d3cdf4f…`，mtime 13:36）、config 47B、`/health` ok/v1.2.0、LED 绿色、空草稿；main 10185/asr 10204/tts 10214/frpc 10240、MainActivity t77、LOCKED、boot 225、时钟 13:45:52；无新崩溃（最后 04:36:27）。
- 最终产物（0.4.1/38）：kiosk `10a81cc6ab7d0e6ba7e1e7315b8f097ce53d080f6fe691477a59cae5bce857be`（297,268,231 B）；standalone `c89c0ed488da0d02f2c73184c121125ba768dc73754154b11437b6d89d6ff8f1`；release `af623a4d2eec966c085509566a33c092d340deb23c00139389d4ccdb0026670b`；debug `5aa6df990990e417deaa7e9515c4e5e902579f49555bf4051d4ea8c522b52102`（447,745,873 B）；debugTest `2ce35dbd…`（820,259 B）；releaseTest `ec3efa62…`（1,031,619 B）。示例清单重签 canonical `4f9a1a4c922d526de2b9b5e41f3a75a63e8b62dd795372d46112c99bffa5f7d0`；旧 `d191bdbc…` 被取代。证据 `round117-*`；边界：设备实测回环 HTTP + 演示令牌；生产 HTTPS/鉴权仅策略/JVM；无重试队列/令牌轮换；新构建 clean clone 见补记。

### Round 116（goal round 105）：审计链篡改异常路径真机演练（纯验证，无产品改动，2026-12-23 13:35–13:44）

- 备份：log 3056 B sha `def85c9668fe4071…`；chain 189 B sha `0d3cdf4f2aa7aea7…`（seq=4、head `f28c1d7d…3b35ba`、mac `ff304130…`、macFromSeq=3）。
- 篡改：仅链头 `f28c1d7d…`→`e28c1d7d…`（log 未动）；重启应用 → 锚点 `ok=false`、reason「日志末尾 seq/哈希与链头文件不一致（尾部被截断、追加或链头被替换）」、head/shortHead/macFromSeq=null、macVerified=false、chainedLines=4、totalLines=43、exportedAt=1798004172687；收集器（临时台账）→ `VERIFICATION_FAILED` exit=3 + ALERT。
- 恢复：备份 push 回设备（`cp -p`、chown/chmod 0600）、清理临时文件、重启应用；log/chain SHA-256 与备份完全一致（`def85c96…`/`0d3cdf4f…`），mtime 变为 13:36。锚点恢复 `ok=true`、seq=4、head `f28c…`、macVerified=true、macFromSeq=3、exportedAt=1798004199046；主台账收集器 → `UNCHANGED_OK` exit=0。
- 最终：boot 225、main 9582/asr 9600/tts 9611/frpc 9634、MainActivity t72、LOCKED、config 47B、`/health` ok/v1.2.0、LED 绿色、空草稿、时钟 13:37:07、无新崩溃（最后 04:36:27）；kiosk `d191bdbc…` 未变；无产品改动，R114 干净克隆 PASS（`b86732d`）仍适用。证据 `round116-*`。

### Round 115（goal round 104）：真实公网 HTTPS + 预置分片续传演练（纯验证，无产品改动，2026-12-23 13:32–13:44）

- 目标：临时签名清单 v39 `0.4.2-https-transport`（canonical `321d81596e0afacec33a8e7a6fd0fd2a01c53910e7309626844ef9f37e7db5b6`）`apkUrl=https://mirrors.aliyun.com/ubuntu/dists/noble/Release`（公开 254,968 B 文本，sha `26758a13cecfaff9ff274d31ea9a4633674a999bd130c09f6ecd66a4b8071184`，非 APK）。主机 curl：HTTPS 200 / 254,968 B / 0.99s；`-r 0-65535` → 206 / 65,536 B。
- 设备：临时 config updateUrl 回环（清单服务器 18080 + adb reverse）；预置 `updates/update.apk.part`=前 65,536 B、`.meta`=`26758a13…:254968`（71 B，u0_a92 sdcard_rw）。重启应用 → 13:33:11 清单 GET 200 →「发现新版本 v0.4.2-https-transport」；点下载约 **4.6s** → UI「更新下载未完成 / 更新包不是声谈安装包」+「重新检查」；updates 清空、包保持 38/0.4.1 lastUpdateTime 13:18:28、boot_count 225、无新崩溃。
- 解读：真实公网 HTTPS（Android 7.1 系统 CA）下载+大小/SHA-256/归档校验通过（65,536 B 分片不可能通过 254,968 B/哈希校验）；Range 续传与 R88 逻辑/主机 206 一致，但阿里云无服务端日志，设备实际 Range 头为推断（若被忽略则从零下载仍可通过；回环 R93/R109 已直接观测 206）。
- 清理/最终态：恢复原 47B config、清 updates、停清单服务器 pid 23920、移除 reverse、kill 旧进程重启；boot_count 225、main 9208/asr 9226/tts 9235/frpc 9260、MainActivity t70、LOCKED、审计 3056B+189B 链、config 47B、`/health` ok/v1.2.0、LED 绿色、空草稿、时钟 13:34:43；安装 kiosk sha `d191bdbc…` 与 dist 一致；模块保留。证据 `round115-*`；无产品改动，R114 干净克隆 PASS（`b86732d`）仍适用。

### Round 114（goal round 103）：带分隔符号码整号识别；最终构建 `d191bdbc…`（2026-12-23 13:10–13:36）

- 问题：`138-0013-8000` 被拆成基数部分 → small.en「138-00-138-thou-der」；`400-830-9418` →「400-839-408」。修复：`expandPhoneNumbers` 先 `matchFormattedPhone`（单个 `-`/空格连接的 2–4 组，总 7–12 位，组形白名单：7:3-4/4-3；8:4-4；10:3-3-4/3-4-3/4-3-3；11:3-4-4/3-3-5/4-4-3/3-8/4-7/1-3-3-4；12:4-8/4-4-4），整段逐位分组并沿用 `. ` 引导停顿；`spokenDigitGroups` 补 9/10/12 位；日期 `2026-12-23`（4-2-2）、`2026 12 23`、`3-4`、`1-2` 不匹配。新增 2 项 JVM 测试（`PiperNumberReadingTest` 12 项；JVM **54 suites / 250 tests / 0 failures**），bridge 22/22，gate 43/43。
- 真机（kiosk `d191bdbc…`，lastUpdateTime 13:18:28，boot_count 225 未变，探针 before 68s / after 70s，OK）：small.en before→after：01 dash「Call us at 138-00-138-thou-der」→「Call us at 138-0013-8000」✅；02 space「138-0013-8000.」→同；03 landline「010-1234-5678」→同；04 400「Service 400-839-408」→「Service 400-830-9418.」✅；05 date-range before「We need 3-4 agents on 2026-12-22.」after「We need 3-4 agents on 2026-12.」（base.en 修复前后同样在日期/尾段截断或误听；展开未改、时长 5.20→5.26s，按 ASR 不稳定记录，非回归）。
- 清理/最终态：测试 APK 卸、`tts-formatted-phone-probes` 等清理；外部文件仅 `audit-anchor.json` + `updates/`（空）；app main 8431/asr 8450/tts 8455/frpc 8483、MainActivity t68、LOCKED、审计 3056B+189B 链、config 47B、`/health` ok/v1.2.0、LED 绿色、boot_count 225、时钟 13:21:58；安装 kiosk sha `d191bdbc…` 与 dist 一致；模块保留；无新崩溃（最后 04:36:27）。
- 最终产物（0.4.1/38）：kiosk `d191bdbc8cf7d44ddd2f59cbd90b8f815bf89851860136ed0850416338a808d4`（297,268,231 B）；standalone `2adf9d60ed370f77dce1743d35ab106d3bd37d468cc9378fb391fa9ceeedfd7b`；release `65b4d3fa86d1dbde34dffb1d39e933232cca1daf108c58d499c0d0059e648e33`；debug `5ad323a6bbf4bc5473e7079ec181d616f7cec46f5a8e8f38c7121c3130bd0e90`（447,745,873 B）；debugTest `2a3cf1fa…`（820,243 B）；releaseTest `42414886…`（826,819 B）。示例清单重签 canonical `90f331343871e6c296f1c30248116e63cdb3e2f4d7b2bf57e184df95a87ab920`；旧 `a0f97358…` 被取代。证据 `round114-*`；边界：暂不支持 `+86`/括号格式；仅 5 条短语声学筛查；日期尾段 ASR 不稳；新构建 clean clone 见补记。

### Round 113（goal round 102）：审计锚点可选 HTTPS 远程上报；最终构建 `a0f97358…`（2026-12-23 12:50–13:10）

- 功能：`AppConfig.auditAnchorUrl`（默认空=关闭）；`AuditAnchorReporter`（`urlError`：HTTPS 或回环 HTTP；`post`：POST 同一 JSON，`Content-Type: application/json; charset=utf-8`、`X-F300-Audit-Anchor: f300-audit-anchor/1`、4s 连接/5s 读取、仅 2xx 成功、不抛异常）；`MainActivity.exportAuditAnchor` 本地写文件后若启用则守护线程上报。新增 `AuditAnchorReporterTest` 3 项（URL 策略；原始 `ServerSocket` 回环服务器校验 POST 方法/头/400 B 正文；500/端口关闭/策略拒绝返回 false）。JVM **54 suites / 248 tests / 0 failures**，bridge 22/22，gate 43/43。
- 真机（kiosk `a0f97358…`，lastUpdateTime 12:55:22，boot_count 225 未变；临时 config `auditAnchorUrl=http://127.0.0.1:18083/audit-anchor`，主机 Python 回环服务器）：收到 **2 次 POST**（12:55:52、12:55:56），路径 `/audit-anchor`，`Content-Type: application/json; charset=utf-8`，`X-F300-Audit-Anchor: f300-audit-anchor/1`，各 400 B；正文：schema `f300-audit-anchor/1`、ok true、reason「链完整：4 条链式记录；设备 MAC 校验通过（2 条）」、totalLines 43、chainedLines 4、seq 4、head `f28c1d7df0443e3becd5618829a55b8881087299459361699ff3504aee3b35ba`、shortHead `f28c1d7d…3b35ba`、macProtectedLines 2、macVerified true、macFromSeq 3、exportedAt 1798001753509（与最新锚点一致）。
- 清理/最终态：恢复原 47 B config、停服务器 pid 29088、移除 reverse、重启应用；锚点 exportedAt 刷新为 1798001787370（无 URL 不再上报，服务器日志仅 2 条）；审计 3056B+189B 链 mtime 21:20、config 47B 未动；`/health` ok/v1.2.0、LED 绿色、空草稿；main 6319/asr 6337/tts 6348/frpc 6373、MainActivity t61、LOCKED、boot_count 225、时钟 12:57:12；无新崩溃。
- 最终产物（0.4.1/38）：kiosk `a0f973587881ec82710b6d75ab5c7f08f02c7c1482541dd44ce72d5041449f2c`（297,268,231 B）；standalone `73f245cdab2177205e1e1769ff9bb17d634496f36c75bf081baa04bd086a4e08`；release `bc38704540cf4148714397dc2fc9891f45a0137ffd85a3e6ded5e4ebb92f9a4b`；debug `91b195d5ac014d1621fccc8546fcbebe3ad398d54bccf308449852ea3b5a4b9a`（447,745,873 B）；debugTest `2a3cf1fa0341fbca5d8f8eeaaf66bec424f4a64cbc6ccd0cd297a1492cfe11b4`（1,022,341 B）；releaseTest `42414886ee14d73b958a0b3fd12acd451080ed48e39b27025405666d45b3af7b`（1,031,619 B）。示例清单重签 canonical `4c91431595f6aa12a895d91a7660a178cf8bfeeb47822dcbf78b5c5e3492ab03`；旧 `8085c566…` 被取代。证据 `round113-*`；边界：设备实测回环 HTTP，生产 HTTPS 仅策略测试；无重试队列/鉴权令牌；管理端需去重；新构建 clean clone 见补记。

### Round 112（goal round 101）：审计锚点启动/恢复自动刷新；最终构建 `8085c566…`（2026-12-23 12:30–12:45）

- 功能：`MainActivity.onResume()` 调 `exportAuditAnchor()`：`KioskAuditLog.verify(filesDir log/chain, AndroidKeyStoreAuditSigner, requireMac=hasKey())` 后 `runCatching` 写 `audit-anchor.json`（外部目录）；设置页 `renderAuditIntegrity` 仍即时导出。JVM 53 suites / 245 tests，bridge 22/22，gate 43/43。
- 真机（kiosk `8085c566…`，lastUpdateTime 12:34:41，boot_count 225 未变）：安装前 exportedAt=1797999355196；安装新包后应用自动启动（main 4354/asr 4375/tts 4388/frpc 4408、MainActivity t56、LOCKED），**未打开设置页**，锚点 exportedAt 自动更新为 **1798000483587**，ok=true、seq=4、head `f28c1d7d…3b35ba`、totalLines 43、chainedLines 4、macVerified true、macFromSeq 3；审计 3056B+189B 链 mtime 21:20、config 47B 未动；无新 system_server_crash（最后 04:36:27）；`/health` ok/v1.2.0、LED 绿色、空草稿。收集器再跑 `UNCHANGED_OK` exit=0（exportedAt=1798000483587）。
- 最终产物（0.4.1/38）：kiosk `8085c5665771e1b2f6e87f0ce73f7eedce000bb5b541db06a495352f37135482`（297,268,231 B）；standalone `75a96e67834d360c0cd082938fde019e16939402bd2a3cffb313d388a846e3ee`；release `d0c2f0542636f70d72f4ae91c5fe58fe6c8abc1ae1d589ae8810a9a09a533838`；debug `b8eaa89ebb84d648e12ed7a7d5dcc72229402084e948844487eee075400c53a5`；debugTest `756242b0…`；releaseTest `95a24a98…`。示例清单重签 canonical `0b5f773a4b31fb2796efb597d04d4478956cc8741b12f33d4d91be188c919a9d`；旧 `52d6cc35…` 被取代。证据 `round112-*`；边界：非后台定时/远程 HTTPS 推送，需 MDM 定期拉取保管；新构建 clean clone 见补记。

### Round 111（goal round 100）：审计锚点外部保管/对账工具（纯工具，无产品改动，2026-12-23 12:35–12:45）

- 新增 `tools/release/collect_audit_anchor.ps1`：默认 `adb pull /sdcard/Android/data/com.f300.aiptt/files/audit-anchor.json`（或 `-AnchorFile` 本地文件）；校验 schema `f300-audit-anchor/1`、ok、64-hex head、shortHead 一致性；追加离机 JSONL 台账（默认 `..\.cache\audit-anchor-ledger.jsonl`，可用 `-Ledger` 指定）并比对同 serial 上一条：`FIRST_SEEN/UNCHANGED_OK/ADVANCED_OK` exit 0；`ROLLBACK_SUSPECTED`（seq 变小）、`FORK_SUSPECTED`（同 seq 不同 head）、`VERIFICATION_FAILED`（ok=false）exit 3；无效锚点/台账写失败 exit 4；设备/锚点不可用 exit 2。
- 实测（输出见 `round111-audit-anchor-collector.log`）：真机 2435319090000740：首次 `FIRST_SEEN` exit 0（seq=4、head `f28c1d7d…3b35ba`、chainedLines=4、macVerified=True）；第二次 `UNCHANGED_OK` exit 0（previousSeq=4/previousHead 相同）。合成（离机文件、test-fork/test-rollback 序列）：分叉 seq=4 不同 head → `FORK_SUSPECTED` exit 3；回滚 seq=3 → `ROLLBACK_SUSPECTED` exit 3；ok=false → `VERIFICATION_FAILED` exit 3；head=z×64 → `ANCHOR_INVALID` exit 4。
- 工作流：应用打开设置页写锚点（R110）→ 管理员/MDM 定时运行收集脚本 → 离机台账保管 → 异常退出码告警。仍非后台自动推送；需调度与保管；工具信任应用 `ok`，不自行复算 Keystore MAC。
- 无产品改动；kiosk `52d6cc35…` 未变；R110 干净克隆 PASS（`d5d9e04`）仍适用。证据 `round111-*`。

### Round 110（goal round 99）：审计锚点 JSON 导出；最终构建 `52d6cc35…`（2026-12-23 12:10–12:32）

- 功能：`KioskAuditAnchor.EXPORT_FILE_NAME='audit-anchor.json'`；`exportJson(result: AuditChainVerification, exportedAt)` 输出 schema `f300-audit-anchor/1`（ok/reason/totalLines/chainedLines/seq/head/shortHead/macProtectedLines/macVerified/macFromSeq/exportedAt；仅 ok=true 导出 head，异常时 head/shortHead/macFromSeq=null；JSON 转义）；`writeExport` temp+rename；`TeSettingsActivity.renderAuditIntegrity()` 在校验后 `runCatching` 写外部文件目录（MDM/adb pull/工单附件采集，无需 root）。新增 2 项 JVM 测试（`KioskAuditAnchorTest` 5 项；总 **53 suites / 245 tests / 0 failures**），bridge 22/22，gate 43/43。
- 真机（kiosk `52d6cc35…`，lastUpdateTime 12:15:32，boot_count 225 未变）：打开设置页 → `/sdcard/Android/data/com.f300.aiptt/files/audit-anchor.json` 400 B：ok=true、reason「链完整：4 条链式记录；设备 MAC 校验通过（2 条）」、totalLines 43、chainedLines 4、seq 4、head `f28c1d7df0443e3becd5618829a55b8881087299459361699ff3504aee3b35ba`、shortHead `f28c1d7d…3b35ba`、macProtectedLines 2、macVerified true、macFromSeq 3、exportedAt 1797999355196；审计 3056B+189B 链 mtime 21:20、config 47B 未动；无新 system_server_crash（最后 04:36:27）。返回主界面：main 3922/asr 3966/tts 3980/frpc 4019、MainActivity t53、LOCKED、`/health` ok/v1.2.0、LED 绿色、空草稿。
- 最终产物（0.4.1/38）：kiosk `52d6cc3528cf7af4185a2fe1ac41e04d2d14d598f85e6a32816228cc77ec4049`（297,268,231 B）；standalone `c78fc1c5c22ec2744581ea9d791b1d56bf00b7bff6631b3b1e91ad80d9423dde`；release `023bcb7b586769e77078482a706b485da32bdd8b27f47c12a8278832f0550298`；debug `45f9fe3ba7ba5a5077b345906e5d5730192a31953e2d2f29ecb02974e06ee97d`（447,745,873 B）；debugTest `756242b0…`（820,243 B）；releaseTest `95a24a98…`（826,819 B）。示例清单重签 canonical `3aa9a539a05893b4ad06537b05dfe73178fa2b3669d7e66b5362e6a50ea6b733`；旧 `6afe8ad0…` 被取代。证据 `round110-*`；边界：非后台/远程上报，外部文件需管理端取走保管；新构建 clean clone 见补记。

### Round 109（goal round 98）：真实 `adb reboot` 中断 OTA 下载后 Range 续传（纯验证，无产品改动，2026-12-23 11:57–12:10）

- 环境：`slow_range_server.py` 18080（无 Range 慢流/有 Range 206 快流），临时 config `updateUrl=http://127.0.0.1:18080/update-manifest.json`（原 47B 备份），目标 `0.4.2-ota-fail`（300,102,651 B，sha `f874ddec…`，minSdk29 非交付）。
- 过程：12:00:12 无 Range 慢流开始；`.part` 29,163,520 B + meta 74 B（`f874ddec…:300102651`）；**12:00:31 `adb reboot`** → 12:01:24 boot_completed，boot_count 224→225，app 自动恢复 main 1197/asr 1460/tts 1472/frpc 1519、MainActivity t0、LOCKED；重启后 `.part` **56,754,176 B** + meta（关机前短暂继续写入）；12:02:06 manifest 200；12:02:24 下载 → 服务器 `Range=bytes=56754176- -> 206 bytes 56754176-300102650/300102651 (243,348,475 bytes), fast`；续传完成、通过大小/SHA-256 后被安装前校验拒绝（UI「更新下载未完成 / 更新包不是声谈安装包」+「重新检查」）；updates 清空、包保持 38/0.4.1 lastUpdateTime 11:42:15。
- 清理/最终态：还原 config 47B、清 updates、停服务器 pid 26224、移除 reverse、kill 旧进程重启；boot_count 225、单实例 main 3432/asr 3450/tts 3462/frpc 3486、MainActivity t50、LOCKED、审计 3056B+189B 链、`/health` ok/v1.2.0、LED 绿色、空草稿、时钟 12:04:03；无新增 system_server_crash（最后仍 04:36:27）。
- 备注：约 11:57–11:58 与 11:19–11:20 两次瞬时 ADB no-devices，设备未重启、uptime 连续、无崩溃记录；重试后继续。证据 `round109-*`；无产品改动，R108 干净克隆 PASS（`60b59af`）仍适用。

### Round 108（goal round 97）：号码前引导停顿；最终构建 `6afe8ad0…`（2026-12-23 11:35–11:58）

- 诊断（临时 `ProductionPhoneSentenceProbeInstrumentedTest`，已删；探针 APK 已卸）：R107 构建上：`call. one three eight. …` → small.en「…or call **138-0013-8000**」完美；`call:` → 「…call 0013-8000」漏首组；`call,` → 「…call 10013-8000」；原始句（R107）→「13-00-13-8000」。
- 修复：`expandPhoneNumbers` 在号码前（忽略空格）为 ASCII 字母/数字时，去尾部空格并补 `. ` 再输出分组；句首/标点/中文后不变。新增 1 项 JVM 测试（`PiperNumberReadingTest` 共 10 项）；JVM **53 suites / 243 tests / 0 failures**，bridge 22/22，gate 43/43。
- 真机最终构建（kiosk `6afe8ad0…`，lastUpdateTime 11:42:15，boot_count 224 未变；探针 OK 93.784s）：`call. one three eight…` → 「…or call 138-0013-8000」✅；**原始句 `We need 3 or 4 agents online, or call 13800138000.` →「…or call 138-001-38000.」**（首组 138 正确；第二组 0013 听成 001，共 10 位 vs 11）；中文夹号码 small.en 识别数字 13800138000（尾随中文被误识为 12/2,3/Thank you!）；tiny.zh 只部分识别中文（混合 ASR 限制）。无新增 system_server_crash（最后仍 04:36:27；计数 47 因 48 条环形缓冲淘汰最旧一条）。
- 清理：测试包卸、`tts-phone-sentence-probes/tts-number-probes/tts-prod-probes` 删、`updates/` 空；app main 10050/asr 10069/tts 10080/frpc 10111、MainActivity t79、Kiosk LOCKED、审计 3056B+189B 链、config 47B、`/health` ok/v1.2.0、LED 绿色、boot_count 224；安装 kiosk sha `6afe8ad0…` 与 dist 一致；模块保留。
- 最终产物（0.4.1/38）：kiosk `6afe8ad00e8ec49eb79c90ca2ebb3e725fdf78caeee67ac448919ccd69ba6efe`（297,268,231 B）；standalone `c99bde4352f9ced2518618999862e16c1943c0208f3c0e0ecf95806b5d6b0edb`；release `aa50dcffd0f0fb31d2446a439b8256381a02922bfd4e000d2d8979128134b49e`；debug `a0ed7eae63eca4fab78759e10181ded80cd80d708e10965f752ad9b257c36a29`（447,745,873 B）；debugTest `756242b0…`（820,243 B）；releaseTest `95a24a98…`（826,819 B）。示例清单重签 canonical `a7445e5fcc3e532d61159837c6bbd36712fd9ebab196549bb0ac615fa17c1cc2`；旧 `58cb11c8…` 被取代。证据 `round108-*`；新构建 clean clone 见补记。

### Round 107（goal round 96）：长号码播报二次修复——`expandPhoneNumbers` 逐位+句号分组；最终构建 `58cb11c8…`（2026-12-23 11:05–11:32）

- 诊断（临时 `ProductionNumberProbeInstrumentedTest`，已删；r107 探针 APK 已卸）：生产 TTS 合成 8 条号码诊断 WAV。修复前：纯 `13800138000` → Whisper「You're some balingling, you're some balinglingling.」（2.57s，纯数字走 Matcha）；慢速同样乱读；`one three eight. zero zero one three. eight zero zero zero.`（原始带句号文本）→ 完整「1 3 8 0 0 1 3 8 0 0 0」；逗号文本→「1-38-0013-800」；R106 句内→「…call 1-3-A」。
- 修复：`LanguageSegments.expandPhoneNumbers()`（≥7 位或前导零多位数字→英文数字词，11 位 3-4-4 / 8 位 4-4 / 7 位 3-4 / 其余 >4 位每 3 位一组，组间 `. `；≤4 位单组）；`TtsEngineService.runOrderedPipeline` 先展开再 `split()`，`splitEnglish` 按句号拆成独立短句；`PiperEnglishTokenizer` 原逐位+逗号回退保留。新增 4 项 JVM 测试（`PiperNumberReadingTest` 共 9 项）。JVM **53 suites / 242 tests / 0 failures**，bridge 22/22，gate 43/43。
- 最终构建真机复测（kiosk `58cb11c8…`，lastUpdateTime 11:18:36，boot_count 224 未变，dropbox system_server_crash 仍 48 条，ROM 修复模块生效）：纯号码 →「1 3 8 0 0 1 3 8 0 0 0」（4.21s）✅；慢速同样 ✅；整句 →「We need 3 or 4 agents online, or call 13-00-13-8000.」（6.52s，首组漏一个 8，其余全对）；group1/2/3 →「1 3 8」/「0-0-1-3.」/「8000.」。探针结束时 adb 短暂断开（~11:19:56–11:20:04，exit 255），但 boot_count 224、uptime 58min、无 system_server/app 崩溃记录，8 个 WAV 完整，app 自动恢复 main 7603/asr 7621/tts 7627/frpc 7663、MainActivity t72、Kiosk LOCKED。
- 清理：测试包卸载、`tts-number-probes` 删除、`updates/` 空；审计 3056B+189B 链、config 47B、`/health` ok/v1.2.0、LED 绿色；安装 APK sha `58cb11c8…` 与 dist 一致；模块保留。
- 最终产物（0.4.1/38）：kiosk `58cb11c80ad9a3543e805df7859d4ac680a4016d5ef15a276a8319615ab46655`（297,268,231 B）；standalone `368834ffee4d91cd4ec3189c12785a6c2d379a1b91c69631bd23f4a1296a4f14`；release `bce5838835cc9d2a7cc7a7c08c3770e84064b2a49a44101585d83a66ef44e95e`；debug `23a4ba22f45cf1299b130fe90e882e3245dde5d418d9f38440abc1d29567930f`（447,745,873 B）；debugTest `756242b0…`（820,243 B）；releaseTest `95a24a98…`（826,819 B）。示例清单重签 canonical `972b5c74ed2157fab8b5bc32b488332fbe5282c6cf12f47e7938e7c6ffedf506`；旧 `4173df21…`/`2fae64a5…` 被取代。证据 `round107-*`；边界：Whisper 筛选非人工听感、仅一个 11 位号码声学验证；新构建 clean clone 见后续补记。

### Round 106（goal round 95）：生产英文 OOV 实测 + 长号码播报修复；新最终构建 `4173df21…`（2026-12-23 10:30–11:05）

- 探针：临时 `ProductionEnglishProbeInstrumentedTest`（已删；临时测试 APK 仅本地），用生产 `TtsClient`（英文段→Piper）合成 8 条英文 WAV 到 `tts-prod-probes`，本机 Whisper small.en/base.en 转写。
- 修复前 small.en：01 A.I.；02 Hello!；03 Agent Wi-Fi；04 Not AI content.；05 Hello F-300, this is an offline English tech；06 The battery is at 45% and the Wi-Fi is offline.；07 Please send an email to the AI agent and check the Wi-Fi.；**08 We need 3 or 4 agents online, or call 13-duh-uh-uh-uh-uh-uh-uh-uh-uh.**（base.en：…or call 13.）→ 长号码被读成巨大基数。
- 修复：`LanguageSegments.kt` `PiperEnglishTokenizer.appendWord`：≥7 位或前导零多位数字逐位读 `zero..nine`；长号码加逗号停顿（11 位 3-4-4，8 位 4-4，7 位 3-4，其余 >4 位每 3 位一组）；短数字仍 `numberToWords`。新增 `PiperNumberReadingTest` 5 项（JVM 53 suites / 238 tests / 0 failures）。
- 真机复测（最终 kiosk `4173df21…`，lastUpdateTime 10:52:37，boot_count 224 未变，dropbox 崩溃仍 48 条，ROM 修复模块保持生效）：08 WAV 200,748 B/6.27s；small.en「We need 3 or 4 agents online, or call **138.**」；base.en「We need three or four agents online, or call **1-3-8.**」→ 不再基数乱读、首组 138 可辨；后两组（zero zero one three, eight zero zero zero）Whisper 仍未完整转写，需人工听感/更大模型确认。其他探针 small.en：01 AI；02 Hello!；03 Agent Wi-Fi；04 not AI content.；05 Aloh F-300, this is an offline English tater.（小模型噪声）；06 The battery is at 45% and the Wi-Fi is off.（截断）；07 Please send an email to the AI agent and check the Wi-Fi.。
- 构建：`build_release`（debug/kiosk/release/standalone + tests）两次（先逐位版 87ec14ef…，后加逗号分组版为最终）；最终 JVM 53/238、bridge 22/22、gate 43/43。**最终产物**：kiosk `4173df215492fb81766ceb48e8782367c35f4663cd5b2e02cbe7e53f6bcaefea`（297,268,231 B）、standalone `af1a060e41938f32b0072205370207a892620f4f337aefc0f311a808eeaba841`、release `4990a18640230d14f3c07ffe390ab75d50e24692590a86f8e7338a133244b052`、debug `32541f9bac826ece34b43f3c8108d6347cb58e4e62eeada5d13648e5c1ad9ecb`（447,729,489 B）、debugTest `756242b0…9001b`（820,243 B）、releaseTest `95a24a98…29c0e`（826,819 B）；旧 `2fae64a5…` 被取代。
- 示例清单 `deploy/update/update-manifest-0.4.1.example.json` 按新 kiosk 重签，canonical `96bbb069fd487cfdf34ff14dd2377aa23f8ea1e3603f204fb33e1aa31124bfdf`；临时签名密钥已删。
- 设备清理：测试 APK 已卸、`tts-probes/benchmark/benchmark-models/tts-prod-probes` 已删；最终 app main 6514/asr 6532/tts 6544/frpc 6573、MainActivity t65、Kiosk LOCKED、审计 3056B+189B 链、config 47B、`/health` ok/v1.2.0、LED 绿色、boot_count 224、安装 APK sha `4173df21…` 与 dist 一致。证据 `round106-*`。边界：Whisper 非人工听感；仅测一个长号码；旧干净克隆记录属于旧构建，新构建 clean clone 见后续补记。

### Round 105：方案 C ROM 修复部署 + 真机验证（2026-12-23 10:20–10:27）

- 设备恢复：用户物理重启后 10:20:06 `adb devices` 可见（serial 2435319090000740，boot_count 223）；`recover_after_instrumentation.ps1 -Apply`（已修复无 `sha256sum` 问题：改用 `/data/adb/magisk/busybox sha256sum`）卸载 `com.f300.aiptt.test`、删除 `tts-probes/benchmark/benchmark-models/`、移除遗留 `otaprobe.apk`；核验安装 APK sha `2fae64a5…`、Kiosk LOCKED、审计 3056B+189B 链、config 47B、`/health` ok/v1.2.0、LED 绿色。
- 部署：`deploy_magisk_module.ps1 -Action Apply`（修复 `$ErrorActionPreference` 对 adb push stderr 的处理）→ `/data/adb/modules/f300_services_instrumentation_fix`；`adb reboot` 10:22:48 → 10:23:47 `boot_completed=1`，`boot_count` 223→224（仅 +1），未 bootloop；`/system/framework/services.jar` sha `e9cd5b2e…def442` = 模块 jar；原只读 `services.odex` 仍 `b1091de9…`；app 自动恢复 main 1201/asr 1587/tts 1594/frpc 1646、MainActivity t0、Kiosk LOCKED。
- 基线 dropbox：`system_server_crash` 48 条，最后一条 2026-12-23 04:36:27（725 B，`InstrumentationInfo.targetPackage ... onInstrumentationFinished(InstrumentationWatcher.java:229)`）。
- 验证：最小 `WavListeningInstrumentedTest -e play 0` → OK (1 test) 4.093s；`TtsQualityInstrumentedTest`（当初 04:36:27 崩溃的同一测试）→ **OK (1 test) 57.774s，exit 0**；10s 后设备在线、boot_count 224 未变、dropbox 仍 **48** 条无新增；app 自动重启 main 3722/asr 3741/tts 3754/frpc 3783、MainActivity t53、Kiosk LOCKED；logcat 仅正常 `InstrumentationWorkaround: starting, instr not matched ...` 日志。
- 清理：10:27 再次 `recover_after_instrumentation.ps1 -Apply` 卸载测试包/删 WAV；`/health` ok/v1.2.0；boot_count 224；模块保留。证据 `round105-*`、`round105-rom-fix-verified.json`。残留：仅两次 instrumentation 验证；其他 ROM 路径/长稳未穷尽；重刷 system 后需重装模块；异常时 `-Action Rollback` 或 fastboot 回刷 clean boot/system。

### 方案 C：ROM instrumentation 修复（准备，2026-12-23 09:30–10:00；已于 Round 105 部署验证）

- 环境：`dist\F300-ShengTan-flash-kit`/`F300-ShengTan-kiosk-kit`（`images\system.img` = T2 `system_clean.img`，sha `f2a6919a…`；`images\boot.img` sha `8d0e08d2…`；`tools\fastboot.exe` 28.0.2；`payload\Magisk-v28.1.apk`）；`..\F300-research`（T2 参考镜像/研究记录/`ext4_readonly.py`）；设备为 Magisk 28.1 root、SELinux Permissive。
- 根因：`/framework/oat/arm/services.odex`（23,220,704 B）内嵌 dex（偏移 `0x18ac`，7,245,300 B）的 `InstrumentationWatcher$InstrumentationWorkaround.onInstrumentationFinished` 在 `mPackageName` 非空后直接 `iget-object iInfo.targetPackage`，`iInfo==null` 时 NPE（Round58 dropbox 明确）。
- 补丁：两方法 code offset `0x0004` 的冗余 `iget-object v0,v3,mPackageName`（dex 文件偏移 `0x1389fc`/`0x138ad4`，`5430d20d`）原位替换为 `if-eqz v4, +0x5e`（`38045e00`，跳 `0x0062 return-void`）；等长无重定位；重算 DEX SHA-1/Adler-32；`dexdump -d` exit 0 并核对反汇编。
- 产物（`..\.cache\r104-rom\`，不入库）：`services-patched.dex`（sha `93170241…`）、`services-patched.jar`（3,210,880 B，sha `e9cd5b2e…`）、`magisk-module\f300_services_instrumentation_fix\`（`module.prop` + `system\framework\services.jar`）。
- 脚本：`tools/release/rom_instrumentation_fix/build_patch.py`（可复现构建，已运行）；`deploy_magisk_module.ps1 -Action Check|Apply|Rollback`（无设备 Check exit 2 已验证；不自动重启）。文档：`docs/rom-instrumentation-fix-plan.md`（部署/验证/风险/回退）。
- **状态**：设备 09:42 仍 `adb devices` 为空、fastboot 无设备；未部署、未真机验证。需物理恢复后先清理测试残留，再按文档部署并观察 boot/dropbox，失败按回退方案处理。无产品 APK 改动；R91 干净克隆 PASS（`542b1f1`）仍适用。

### Round 102（TTS 英文听感 small.en 复核 + 可复现筛选脚本；主机侧，2026-12-23 04:50–05:15）

- 本机下载/运行 faster-whisper **small.en**（`.cache/whisper`，加载 81.3s 含下载；CPU int8 4 线程；soundfile 解码），复测 R100 WAV：生产路由 `quality-en_hello.wav` →「Hello, welcome to S-H-E-N-G-T-A-N. This is our flying English test.」；base.en/tiny 同样把 offline 听成 flying/Flying/AirFline（三模型一致）。Matcha 探针 small.en：01-ai→Oh, you saw that.；02-hello→Hello, Joe；03→Hello, I'm Samba. This is an official in English test.；05-agent-wifi→거치 와와；06-ai-content→Now to use the accounting tent.。
- 静态定位：`app/src/main/assets/models/tts-piper-en/english_lexicon.tsv` 含 `offline ˈɔflaɪn`、`ai ˌeɪˈaɪ`、`agent ˈeɪdʒənt`、`wifi wˈaɪfaɪ`；`PiperEnglishTokenizer`（LanguageSegments.kt）小写查表、逐音素输出——不是缺词/逐字母拼读 bug（Round59 类）；疑为 Piper lessac-low 声学音质或 Whisper 偏差，需人工听感确认。
- 新增 `tools/release/whisper_tts_screen.py`（主机侧，不联网 ASR；`--model base.en|small.en`、`--wav-dir`、`--quality-wav`、`--out`）；已用 base.en 复跑并核对与 R100 文本完全一致。注意：**不要在 DOSMONO 设备上跑 instrumentation 重新生成 WAV**。
- 设备仍 `adb devices` 为空、无 DOSMONO USB PnP（04:50/05:05 检查）；事故第 2 轮，最终状态未核验；待物理恢复后运行 `recover_after_instrumentation.ps1 -Apply`。证据 `round102-*`；无产品代码/APK 改动，R91 干净克隆 PASS（`542b1f1`）仍适用。

### Round 101（设备 instrumentation 事故恢复工具与事件记录；纯文档/工具，2026-12-23 04:50–05:20）

- 新增 `docs/incident-2026-12-23-instrumentation-crash.md`：完整时间线、根因（DOSMONO Android 7 ROM 的 InstrumentationWatcher NPE/system_server 崩溃；Round 58 已有记录但本轮低估风险）、影响（设备 ADB/USB 失联 >12 分钟、最终状态未核验；测试包 `com.f300.aiptt.test` 与 WAV 残留）、恢复步骤与预防措施（禁止在该设备跑 instrumentation）。
- 新增 `tools/release/recover_after_instrumentation.ps1`：设备可见后 `-Apply` 卸载测试包、删除 `tts-probes/benchmark/benchmark-models`、核对 0.4.1/38 与 kiosk SHA-256 `2fae64a5…`、检查 Kiosk/Activity/进程、审计 3056B+189B 链、config、boot/时钟、visitor `/health`。当前无设备时 dry-run 返回 `DEVICE_NOT_CONNECTED`（exit 2），已验证。
- 无产品代码/APK 改动；R91 干净克隆 PASS（`542b1f1`）仍适用；设备恢复后优先执行清理脚本并回填状态。

- **R106 干净克隆补记**：`verify_clean_clone.ps1` 对 HEAD `1efbe74`（mainDirty=False）克隆构建 7m12s、bridge 22/22、gate 43/43；克隆产物 debug `32541f9b…`/debugTest `756242b0…`/releaseTest `95a24a98…` 为未受临时探针污染的干净输出；主树首次比较因增量 androidTest 残留临时探针类而不一致，删除探针源 + `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks）+ `build_release` 后 dist 六项与克隆完全一致。

- **R107 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `126a02f`（mainDirty=False）首次比较即 **PASS 6/6**：BUILD SUCCESSFUL 5m17s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 347s；六项 APK 与 dist 逐字节一致。

- **R108 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `60b59af`（mainDirty=False）首次比较即 **PASS 6/6**：BUILD SUCCESSFUL 5m33s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 363.5s；六项 APK 与 dist 逐字节一致。

- **R110 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `d5d9e04`（mainDirty=False）克隆构建 5m1s、bridge 22/22、gate 43/43、compared=6、elapsed 334.1s；仅 debug APK 主树增量输出 `ff5475aa…` 与克隆 `45f9fe3b…` 不一致，其余 5 项一致；`:app:packageDebug --rerun-tasks`（39 tasks，51s）+ `build_release` 后 dist 六项与克隆全部一致。

- **R112 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `bcd90af`（mainDirty=False）克隆构建 5m9s、bridge 22/22、gate 43/43、compared=6、elapsed 337.7s；仅 debug APK 主树增量输出 `97723dfb…` 与克隆 `b8eaa89e…` 不一致，其余 5 项一致；`:app:packageDebug --rerun-tasks`（39 tasks，58s）+ `build_release` 后 dist 六项与克隆全部一致。

- **R113 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `b6dba61`（mainDirty=False）克隆构建 4m55s、bridge 22/22、gate 43/43、compared=6、elapsed 333.9s；production 3 项一致；debug/debugTest/releaseTest 增量输出与克隆不一致，`:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m26s）+ `build_release` 后六项与克隆全部一致。

- **R114 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `b86732d`（mainDirty=False）首次比较即 **PASS 6/6**：BUILD SUCCESSFUL 4m53s、bridge 22/22、gate 43/43、compared=6 mismatches=0、elapsed 318.7s；六项 APK 与 dist 逐字节一致。

- **R117 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `2891ac8`（mainDirty=False）克隆构建 5m10s、bridge 22/22、gate 43/43、compared=6、elapsed 339.2s；production 3 项一致；debug/debugTest/releaseTest 增量输出与克隆不一致，`:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m14s）+ `build_release` 后六项与克隆全部一致。

- **R118 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `d9a7c87`（mainDirty=False）克隆构建 5m58s、bridge 22/22、gate 43/43、compared=6、elapsed 389s；仅 debug APK 主树增量输出 `3c4cdaa1…` 与克隆 `9806a5da…` 不一致，其余 5 项一致；`:app:packageDebug --rerun-tasks`（39 tasks，1m17s）+ `build_release` 后 dist 六项与克隆全部一致。

- **R119 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `1ea465b0`（mainDirty=False）克隆构建 4m31s、bridge 22/22、gate 43/43、compared=6、elapsed 295.9s；仅 debug APK 主树增量输出 `2684a3e0…` 与克隆 `bfe866f7…` 不一致，其余 5 项一致；`:app:packageDebug --rerun-tasks`（39 tasks，43s）+ `build_release` 后 dist 六项与克隆全部一致。

- **R121 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `2ccc6d4`（mainDirty=False）克隆构建 6m36s、bridge 22/22、gate 43/43、compared=6、elapsed 427s；production 3 项一致；debug/debugTest/releaseTest 增量输出与克隆不一致，`:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m31s）+ `build_release` 后六项与克隆全部一致。

- **静默安装进行中状态持久化 + 跨 Settings 重建/进程重启的 90 秒超时恢复（R131，2026-12-24 19:00–19:15，产品改动）**：修复「Device Owner 静默安装期间离开 Settings/Activity 被销毁 → 进行中状态与 90 s 超时随 Activity 丢失；若结果迟到/不来，重开设置页无任何提示」。新增 `UpdateInstallInFlight`（纯策略：`TIMEOUT_MS=90_000L`、严格 `>` 判定、`remainingMs`、统一安装中文案/超时标题与按钮）+ `UpdateInstallInFlightStore`（私有 prefs `update_install_inflight` 仅存 `startedAtWallMs`/`versionName`/`versionCode`）；`TeSettingsActivity` 启动静默安装时保存标记，`onResume` 顺序为「消费持久化结果（任意结果均清 marker）→ 否则恢复等待或立即超时 → 轮询」；`pollSilentInstall` 消费结果/超时均清 marker；超时改用墙钟 `currentTimeMillis` 以跨进程/重启；`onDestroy` 故意保留 marker。新增 `UpdateInstallInFlightTest` 5 项；JVM **59 suites / 288 tests / 0 failures**，bridge 22/22，gate 43/43。**真机故障注入验证**（R131 kiosk `d663d050…`，installed 19:06:27，base SHA 与 dist 一致，boot 226；root 直接写入私有 prefs 注入 marker/结果，非真实 PackageInstaller 会话）：① 新 marker（`0.4.2-self-test`/39）冷启动后设置页显示 **`正在后台安装更新…`** + 详情「静默安装 v0.4.2-self-test（BUILD 39）…保留本机数据…」+ 按钮 `正在安装…` disabled，marker 保留；② 同一会话等待跨过 90 s（host 计时 98.9 s 时检查）→ UI 自动变为 **`后台安装未完成` / `后台安装等待超时（90 秒）；更新包仍保存在本机，可点右侧按钮重新尝试。` / 按钮 `再次尝试` enabled**，marker 清空为 `<map />`；③ 95 s 前开始的过期 marker 冷启动打开 → **立即**显示同一超时提示并清空；④ 注入持久化 `STATUS_PENDING_USER_ACTION(-1)`（`0.4.2-pending-test`/39）+ 新 marker → UI **`需要确认安装` / 「系统要求手动确认本次安装（v0.4.2-pending-test / BUILD 39）。请点『重新检查』重新获取更新后再次安装。」 / 按钮 `重新检查`**，结果与 marker 均清空；⑤ 注入 `STATUS_SUCCESS(0)` + 新 marker → 正常更新区 `v0.4.1 / BUILD 38` + `检查更新`，无过期等待/超时/失败提示，两者清空。清理后：boot 226、kiosk `d663d050…` 未变、main 9390/asr 9409/tts 9420/frpc 9451、MainActivity t63、LOCKED、锚点 exportedAt 1798110739509、审计 3056B+189B 链 mtime 13:36、config 47B、无待发、外部文件仅 `audit-anchor.json`+`updates/`（空）、隧道 `/health` 200 v1.2.0、LED 绿色、无新崩溃、host frpc 20888；次晨 08:36 设备仍同构建/同 boot 在线。**新最终产物**：kiosk `d663d050f6b691cd830b42f4441786ef99e49c6e4d8ff6710375147743931891`（297,284,675 B）、release `c99ab8d8…`、standalone `41f2f53d…`（297,284,655 B）、debug `803b0f9b…`（447,762,313 B）、debugTest `8af23e54…`（823,847 B）、releaseTest `6b432e57…`（830,915 B）；旧 R126 `1ec61b2f…` 被取代；示例清单重签 canonical `4a88d7b9…1a135321`。**边界**：本轮为 **SharedPreferences 故障注入**，未触发真实 PackageInstaller 会话/真实 APK 安装/系统 PENDING/真实安装 90 s；真实 PENDING/超时/断电回滚仍开放；超时用墙钟，人工改时/NTP 跳变会影响窗口；Settings 关闭期间无通知；延迟消费的 PENDING 结果只给「需要确认安装/重新检查」引导，不自动重开安装器（无下载文件）；marker 清空后文件保留为空 `<map />`（同原结果存储）；R131 干净克隆待跑。证据 `round131-*`。

- **host-ci 供应链加固：Actions 锁定不可变 commit SHA、禁持久化凭证、增加语法检查、Dependabot 仅提议非主版本更新（R130，2026-12-24 19:00–19:10，工程/发布就绪）**：`.github/workflows/host-ci.yml`（提交 `c6df410`）将三方 Actions 由浮动主标签改为**不可变 commit SHA 固定**：`actions/checkout@11d5960a…`（v4，Dependabot 识别 4.4.0）、`actions/setup-python@a26af69b…`（v5，5.6.0）、`actions/setup-node@49933ea5…`（v4，4.4.0）；checkout 增加 `persist-credentials: false`；新增步骤 `Python syntax compile (first-party tools)`（`python -m compileall -q tools/agent-pairing tools/eval tools/release`）与 `Node syntax check (bridge sources)`（`node --check index.js`、`node --check client.js`）；原有 invite 4 项/scorer 6 项/bridge 22 项测试不变。新增 `.github/dependabot.yml`（weekly、github-actions、limit 5、commit prefix `ci`；在观察到 Dependabot 立即开出 3 个主版本升级 PR 后于 `eb273e3` 追加 `ignore: * / version-update:semver-major`，只提议当前主版本线内的非主更新，主版本须人工评审后同步更新 SHA pin 与注释）。本地校验：两份 YAML 解析 OK、compileall exit 0、node --check 均 0；R128 测试基线仍适用。托管运行（GitHub REST API 本轮限流，改用公开 Actions HTML 内嵌运行数据 + badge SVG 核对）：badge `host-ci - passing`；加固提交 **run 51569537501**（head `c6df410`）`WORKFLOW_RUN_STATUS_COMPLETED / WORKFLOW_RUN_CONCLUSION_SUCCESS`；Dependabot 配置微调 **run 51570543841**（head `eb273e3`）同样 completed/success；Dependabot 开出的 3 个 PR（checkout 4.4.0→7.0.1、setup-python 5.6.0→7.1.0、setup-node 4.4.0→7.2.0）其 pull_request 运行（如 51569896014、51570034375、51570043165）亦 completed/success（PR CI 生效；**均未合并**，主版本升级未验证）。→ host-ci 现为 SHA 固定 + 最小权限 + 语法检查 + Dependabot 周维护。**边界**：API 限流故无本轮 job/step 级 API 明细（以公开 HTML 运行结论 + badge + 本地语法检查为证）；action 固定在较旧主版本线，主版本升级需单独评审；3 个 Dependabot 主版本 PR 仍待仓库管理员关闭/处理；未配置 branch protection；托管 CI 仍仅主机侧。无产品/APK 改动；kiosk `1ec61b2f…` 未变，R126 干净克隆 PASS（`8086063`）仍适用。证据 `round130-*`。

- **公网 HTTPS 更新运输端到端自检：公网清单验签 → 公网资产下载 → 存档拒绝；镜像回退成功（R129，纯验证，2026-12-24 18:40–18:55）**：在 R126 kiosk `1ec61b2f…`（boot 226）上以两份**发布密钥签名的非生产自检清单**（提交 `f196d95`，`deploy/update/test-manifests/`；`versionCode=39`，`versionName` `0.4.2-https-public` / `0.4.2-https-mirror`；目标为 `mirrors.aliyun.com/ubuntu/dists/noble/Release` 公开文本 **254,968 B**、SHA-256 `26758a13…`，非 APK）实测：① `updateUrl` 指向 jsDelivr 公网 HTTPS 的 public 清单（`@f196d95` 固定）→ 设置页「检查更新」显示 **`发现新版本 v0.4.2-https-public`** 及清单 notes（清单经公网 HTTPS 获取且签名校验通过）→ 点「下载并安装」→ 首次轮询（4s 内）显示 **`更新下载未完成` / `更新包不是声谈安装包`**；`updates/` 为空、版本仍 38/0.4.1、`lastUpdateTime` 不变 → 说明公网 HTTPS 下载 254,968 B、大小与 SHA-256 校验通过后由存档校验拒绝（非 APK），未安装。② mirror 清单（`apkUrl` 为 jsDelivr 上不存在的 `missing-primary.bin`，主机 curl **404**；`mirrors=[Aliyun Release]`）：首次「检查更新」遇公网 CDN 瞬时失败，UI「暂时无法检查更新 / 无法连接更新服务器，请检查 WiFi 或稍后重试」，立即重试成功显示 **`发现新版本 v0.4.2-https-mirror`**；点下载 → UI **`更新包不是声谈安装包（已尝试 2 个更新源）`** → 证明主地址失败后回退到 Aliyun 镜像、公网 HTTPS 下载+大小/SHA 通过、再被存档校验拒绝；`updates/` 为空、版本/安装时间/base SHA 不变。清理：恢复原 47 B config、清 `updates/`、删 `/data/local/tmp/r129-*`、强停重启；最终 boot 226、kiosk `1ec61b2f…` 未变、main 5570/asr 5588/tts 5600/frpc 5623、MainActivity t53、LOCKED、锚点 exportedAt 1798109401098、审计 3056B+189B 链未动、config 47B、外部文件仅 `audit-anchor.json`+`updates/`（空）、隧道 `/health` 200 v1.2.0、LED 绿色、无新崩溃。**结论**：无需改产品代码，公网 HTTPS 清单+资产直连与镜像回退两条运输路径均已在真机端到端验证；主机侧 jsDelivr 对两份清单 HTTP 200、缺失主地址 404。**边界**：清单为发布密钥签名的测试专用非生产清单，目标是第三方公开文本而非 APK，未触发真实 37→39 安装/DO 会话；jsDelivr 为第三方 CDN（GitHub 源、按 commit 固定），第二次清单首次检查曾瞬时失败、重试成功，UI 仅给通用连接错误；未做密钥轮换/生产托管源/CDN 对比（`raw.githubusercontent.com` 为 Let's Encrypt YR2/ISRG X1，设备不信任）；运行环境同前，无产品/APK 改动，kiosk `1ec61b2f…` 未变，R126 干净克隆 PASS（`8086063`）仍适用。证据 `round129-*`、`deploy/update/test-manifests/`。

- **托管 CI：GitHub Actions host-ci 上线并首次运行成功（R128，2026-12-24 18:20–18:27，工程/发布就绪）**：新增 `.github/workflows/host-ci.yml`（`push main` / `pull_request` / 手动触发；`permissions: contents: read`；ubuntu-latest，timeout 10min）：Python 3.12 跑 `tools/agent-pairing/test_issue_invite.py`（4 项，含 FRP TLS pinning）与 `tools/eval/test_score_counting_asr.py`（6 项 DP 评分器），Node 22 跑 `node tools/dsh-a2ui-bridge/scripts/bridge-unit.mjs`（22/22）。本地等价复跑 4 OK / 6 OK / 22/22 passed。推送工作流提交 `3ed90e4` 后 GitHub 自动触发 **run 51564912233（host-ci #1，run_number 1）**：`status=completed, conclusion=success`（10:23:33Z→10:23:57Z，约 24s；runner GitHub Actions 1000007692）；API 核对 job「Host unit tests (Python + DSH bridge)」及全部步骤（checkout、Python/Node setup、invite 测试、scorer 测试、bridge 测试、post steps）均 success。→ 主机侧工具链现有托管 CI 自动回归；Android 构建/JVM/干净克隆/真机仍由本地 gate 流水线负责（GitHub runner 无 F300/SDK/模型资产）。**边界**：runner 原始日志 ZIP 需仓库 admin 权限（API 403），以公开 run/job/step 结论 + 本地等价输出为证；actions 按主版本 tag 引用未锁 SHA；未改 branch protection。无产品/APK 改动；最终 kiosk `1ec61b2f…` 未变，R126 干净克隆 PASS（`8086063`）仍适用。证据 `round128-*`、`.github/workflows/host-ci.yml`。

- **审计锚点待发队列跨真实重启自动补发演练（R127，纯验证，2026-12-24 18:06–18:15）**：R126 构建 `1ec61b2f…` 上，临时 `auditAnchorUrl=http://127.0.0.1:18086/audit-anchor` 且服务器/隧道均不可达时启动应用 → 锚点 `exportedAt=1798106806375`，私有 `audit-anchor-pending.json` 400 B 保留，`JOB #u0a92/1179856897 .AuditAnchorRetryJobService` **PERSISTED**（min latency 5s、backoff 10s），logcat 两次 `ConnectException: Connection refused`。**18:07:19 `adb reboot` 真实重启** → 18:08:13 boot_completed，`boot_count 225→226`，Kiosk/应用自动恢复（pid 1170、MainActivity t0、LOCKED）。重启后在端点仍不可达时 onResume 产生新锚点 `exportedAt=1798106888357` 并覆盖待发；logcat 显示 18:08:16/18:08:26 JobScheduler 自动重试 `Connection refused`。18:08:42 启动主机回环服务器、18:08:43 `adb reverse` → **18:08:47 `F300AuditAnchor: post ok host=127.0.0.1 http=200 attempt=1`；18:08:49 服务器收到 POST 200 / 400 B / `exportedAt=1798106888357`**（与待发/本地锚点一致）→ 待发文件消失、任务不再调度；全程无用户打开应用。清理后最终 `boot_count=226`、kiosk `1ec61b2f…` 未变、main 3263/asr 3281/tts 3294/frpc 3320、MainActivity t50、LOCKED、锚点 exportedAt 1798106959501、无待发/任务、审计 3056B+189B 链 mtime 13:36、config 47B、外部文件仅 `audit-anchor.json`+`updates/`、隧道 `/health` 200 v1.2.0、LED 绿色、dropbox `system_server_crash` 最新仍 04:36:27。**边界**：重启前待发的 `1798106806375` 版本被启动后新锚点覆盖，实际送达的是重启后的 `1798106888357`；Kiosk 自动启动并重新调度同一任务 ID，因此验证的是「待发+重试链跨重启恢复并自动送达」而非「重启前的旧锚点原样送达/未被应用重排的持久任务独立触发」；有意正常重启非断电；回环 HTTP。无产品/APK 改动；kiosk `1ec61b2f…` 未变，R126 干净克隆 PASS（`8086063`）仍适用。证据 `round127-*`。

- **审计锚点上报可选 CA 固定 + 失败诊断日志（R126，2026-12-24 17:35–17:55，产品改动）**：承接 R125「Android 7.1 系统库不信任 Let's Encrypt 新链」——`AppConfig` 新增私有配置 `auditAnchorCaPem`（可选 PEM CA 包，空=系统信任库）；`AuditAnchorReporter` 新增 `caError/isActive` 与 `post(url,json,token,trustedCaPem)`：HTTPS 且 CA 非空时用**仅含该 PEM 证书的 TrustManager** 建 SSLContext（不加入系统根，主机名校验保持），空白 CA 仍走系统库；PEM 无效/配置无效直接返回 false 且不建连接（上报视为关闭、不入待发）；`post` 新增 `F300AuditAnchor` 诊断日志（成功：host/http/attempt/pinnedCa；失败：HTTP 码/retryable 或异常类+截断 message，绝不打印 token/正文/PEM，JVM 单测下安全）。`MainActivity.exportAuditAnchor` 与 `AuditAnchorRetryJobService` 传入 `auditAnchorCaPem`。新增 `AuditAnchorTlsPinnedTest` 5 项（真实 TLS：自签测试 CA/服务器证书 SAN `localhost,127.0.0.1`，测试专用资源 `app/src/test/resources/audit-tls/`）：CA 策略、CA 固定后 TLS 送达（正文/Bearer/头/正文无 token）、错误 CA 拒绝且 0 请求、默认系统库拒绝自签 CA、无效 CA 不建连接；JVM **58 suites / 283 tests**，bridge 22/22，gate 43/43。**真机**（最终 kiosk `1ec61b2f…`，installed 17:43:23，base SHA 与 dist 一致，boot 225 未变；主机 Python HTTPS 服务 127.0.0.1:18443 + adb reverse，测试 CA 签发 server.pem，SAN 含 IP 127.0.0.1；临时 config 含 URL、`auditAnchorToken=r126-demo-token`、`auditAnchorCaPem=ca.pem`）：**两次 POST**（17:44:07/17:44:10）到达 TLS 服务器，各 **400 B**、`Authorization: Bearer r126-demo-token`（tokenOk=true）、`Content-Type: application/json; charset=utf-8`、`X-F300-Audit-Anchor: f300-audit-anchor/1`、正文不含 token、`exportedAt` 1798105444594/1798105448406 与最新本地锚点一致；设备无待发文件、无重试任务；logcat `I F300AuditAnchor: post ok host=127.0.0.1 http=200 attempt=1 pinnedCa=true`。**阴性**：同 URL/token 去掉 CA → 服务器请求数保持 2（无请求发出），设备保留 `audit-anchor-pending.json` 400 B + attempts=1、`JOB #u0a92/1179856897` 待执行；logcat `W F300AuditAnchor: post error … pinnedCa=false SSLHandshakeException: java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.`（attempt 1/2 各两次）→ 直接证实 R125 根因与新增诊断。清理：恢复原 47 B config、清待发、删 `/data/local/tmp/r126-*`、停 TLS 服务器 pid 31620、移除 reverse、杀旧进程重启；最终 boot 225、main 18817/asr 18835/tts 18846/frpc 18870、t145、LOCKED、锚点 exportedAt 1798105518456（ok/seq4/head `f28c1d7d…3b35ba`）、无待发/任务、审计 3056B+189B 链、config 47B、外部文件仅 `audit-anchor.json`+`updates/`（空）、隧道 `/health` 200 v1.2.0、LED 绿色、无新崩溃。**新最终产物**：kiosk `1ec61b2f21c200642dca582c9b249b2145e251d5dc69ccd5a23a1f78bb8de9c0`（297,284,675 B）、release `1c6eb4ea…`、standalone `efd6ac9d…`（各 297,284,655 B）、debug `1aefc4c8…`（447,762,313 B）、debugTest `8af23e54…`（823,847 B）、releaseTest `6b432e57…`（830,915 B）；旧 R124 `bccfd8ce…` 被取代；示例清单重签 canonical `3454bcdb…f9672059`。**边界**：设备实测为本机 TLS 服务+私有测试 CA（非公网 CA/生产管理端）；仅信任锚固定（非叶证书固定、无 CRL/OCSP/自定义 TLS 版本）；CA/token 仅私有 config.json，无设置 UI；无效 CA 视为关闭上报；诊断仅 logcat；测试私钥只在测试资源，不进 APK。

- **审计锚点真实公网 HTTPS 上报验证（R125，纯验证，2026-12-24 17:05–17:25）**：在已装 R124 kiosk `bccfd8ce…` 上以临时 `auditAnchorUrl` 指向公网 HTTPS 服务，验证管理端 TLS 信任边界。**成功**：`https://echo.zuplo.io/post`（证书链 zuplo.io ← Google Trust Services WE1 ← GTS Root R4（由 GlobalSign Root CA 交叉签名）；主机 POST 200）→ 两次启动应用后本地锚点 `exportedAt=1798103522769/1798103606592`，`audit-anchor-pending*` **不存在**、无待执行 JobScheduler 任务 → 真实公网 HTTPS POST 2xx 成功并清空待发/取消重试。**失败（有意义）**：`https://ntfy.sh/<topic>` 与 `https://httpbin.org/post` 主机 curl 用应用同款头/正文均 200（httpbin 回显正文与 `X-F300-Audit-Anchor: f300-audit-anchor/1` 完整；ntfy 回显消息正常），但设备 DNS 已解析（logcat httpbin.org→54.172.45.38/44.209.237.184）后 POST 失败：待发 `audit-anchor-pending.json` 400 B + attempts=1/待发保留，持久任务 `JOB #u0a92/1179856897 .AuditAnchorRetryJobService` 保持调度；ntfy 主题轮询只有主机探针消息、无设备锚点。**根因**：两端点使用 Let's Encrypt 新链（YE1/YE2 → Root YE → ISRG Root X2，由 X1 交叉签名）；拉取设备 `/system/etc/security/cacerts` 共 **148** 个根，含 GlobalSign Root CA `b0f3e76e.0`、DigiCert、USERTrust 等，但**无 ISRG/Let's Encrypt、无 GTS/Google Trust、无 Amazon/ZeroSSL/Sectigo** → 旧 Android 7.1 系统库不信任该链；zuplo 链最终回到 GlobalSign Root CA 因而成功。→ 应用 outbox/重试按设计失败关闭保留待发（非静默成功）；**生产管理端必须使用 Android 7.1 信任库可验证的证书链（GlobalSign/DigiCert/USERTrust 等），或后续给 AuditAnchorReporter 增加可配置的 CA 固定**；另建议增加失败原因日志/指标（当前静默 best-effort，仅能通过待发/任务状态观测）。清理：恢复原 47 B config、清待发、删 `/data/local/tmp/r125-*`、杀旧进程重启；最终 boot 225、main 17138/asr 17156/tts 17167/frpc 17193、t139、LOCKED、锚点 exportedAt 1798103643671（无上报地址）、无待发/任务、审计 3056B+189B 链、config 47B、外部文件仅 `audit-anchor.json`+`updates/`（空）、隧道 `/health` 200 v1.2.0、LED 绿色、无新崩溃。无产品/APK 改动；kiosk `bccfd8ce…` 未变，R124 干净克隆 PASS（`83e8e62`）仍适用。证据 `round125-*`。

- **R124（2026-12-24）**：长语音有界预览分段（`StreamingSegmentPolicy`；预览 >4.5 s 在真实停顿提交 ≤3.5 s 段，final 保持 10 s 规则；真机同音频配对 A/B：预览 decode 最高 8414/3888 ms → **1742/1959 ms**、最大间隔 8430/3923 → **1767/1991 ms**、均值约 1.0 s；最终判分连读 27 vs 28（弱「七」clip）、暂停 26 vs 26、oneShot 均 28/30；边界 3260/6760/10080/13580/17080/20580 ms 全部 RMS<0.012 静音窗）。新增 `StreamingSegmentPolicyTest` 7 项（JVM 57/278）、`tools/eval/score_counting_asr.py` + 6 项测试；新最终产物 kiosk `bccfd8ce…`（297,284,675 B）、release `5df5d267…`、standalone `8fca5bf0…`（297,284,655 B）、debug `dcc65694…`、debugTest `9debcf43…`、releaseTest `8c329c35…`；设备安装 16:32:27、测试包已卸、benchmark 已清、boot 225、LOCKED、审计/config 未动；示例清单 canonical `c995e3e9…d677dae`。证据 `round124-*`。

- **R123（2026-12-24）**：① 新最终产物 kiosk `a237bebf9af75c68166ab9c2bbfb76489682602637f2954e50165b55a351cc5b`（297,268,291 B；设备已装并核对 SHA）、release `c5740812…`、standalone `f37b4bcd…`、debug `07cb0681…`、debugTest `9debcf43…`、releaseTest `8c329c35…`；JVM **56 suites / 271 tests / 0 failures / 0 skipped**、bridge 22/22、gate PASS 43/43（归一化后 `.cache/release-gate-current.json`）。debug/debugTest/releaseTest 三项由主树增量构建时与克隆不同，经 `:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m39s）+ `build_release.ps1` 归一后与克隆逐字节一致（见末尾干净克隆条目）。② `deploy/update/update-manifest-0.4.1.example.json` 按新 kiosk 重签：diff 仅 sha256/notes/signature 三行，canonical_payload_sha256 `80b254a4959c2ce3a7dc3f9a2cec794437274e4bec0f38efe150155f2031dc5a`、signature_base64_len 344、RSA-2048/SHA256withRSA 验签通过；临时签名私钥/导出公钥已删、仓库无密钥。③ `tools/release/recover_after_instrumentation.ps1 -Apply` 的已知边界：只清理测试包/残留并核验版本与 SHA，**不重开 Kiosk**（instrumentation 后 `kiosk_enabled=false`、`mLockTaskModeState=NONE`，须手工设置页开启并确认 LOCKED）；`DeleteRepeatInstrumentedTest` 在本机因 `MainActivity` 无法由 instrumentation 启动而 `Assume` 跳过（`OK (2 tests)`，见上方警告块）。④ 干净克隆校验结论见本轮末尾追加。

- **R123 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `adfbf05`（mainDirty=False；已推送 `origin/main`）克隆构建 10m 2s、bridge 22/22、gate 43/43、compared=6、elapsed 635.1s；克隆输出 kiosk `a237bebf…`（297,268,291 B）、release `c5740812…`（297,268,271 B）、standalone `f37b4bcd…`（297,268,271 B）、debug `07cb0681…`（447,745,929 B）、debugTest `9debcf43…`（823,855 B）、releaseTest `8c329c35…`（830,915 B）。**production 3 项首次一致**；主树增量输出 debug `88de1b0f…`、debugTest `2337e1d5…`、releaseTest `bf0bf7d7…` 与克隆不一致（老问题），`:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，1m39s）→ 中间产物与克隆一致 → `build_release.ps1`（BRIDGE 22/22、gate PASS 43/43）重签并生成 dist → **六项与克隆全部一致**（最终见 `dist/F300-ShengTan-0.4.1/SHA256SUMS.txt`）。设备已装 kiosk 仍为 `a237bebf…`（生产产物未变）。

- **R124 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `83e8e62`（mainDirty=False）克隆构建 8m4s、bridge 22/22、gate 43/43、compared=6、elapsed 561.8s；production 3 项首次一致（kiosk `bccfd8ce…`、release `5df5d267…`、standalone `8fca5bf0…`）；debug/debugTest/releaseTest 增量输出与克隆不一致，`:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，2m10s）+ `build_release` 后六项与克隆全部一致（debug `dcc65694…`、debugTest `9debcf43…`、releaseTest `8c329c35…`）。

- **R126 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `8086063`（mainDirty=False）克隆构建 5m44s、bridge 22/22、gate 43/43、compared=6、elapsed 371.9s；production 3 项首次一致（kiosk `1ec61b2f…`、release `1c6eb4ea…`、standalone `efd6ac9d…`）；debug/debugTest/releaseTest 增量输出与克隆不一致，`:app:packageDebug :app:packageDebugAndroidTest --rerun-tasks`（67 tasks，52s）+ `build_release` 后六项与克隆全部一致（debug `1aefc4c8…`、debugTest `8af23e54…`、releaseTest `6b432e57…`）。

- **R131 干净克隆**：`verify_clean_clone.ps1` 对 HEAD `d079ce1`（mainDirty=False）：克隆 Gradle 构建 `BUILD SUCCESSFUL in 12m19s`、bridge 22/22、gate 43/43、compared=6；五项首次一致（kiosk `d663d050…`、release `c99ab8d8…`、standalone `41f2f53d…`、debugTest `8af23e54…`、releaseTest `6b432e57…`）；仅 debug 主树增量 `481e5ad3…` 与克隆 `803b0f9b…` 不一致，`:app:packageDebug --rerun-tasks`（39 tasks，3m20s）+ `build_release` 后六项全部匹配。**注意**：本轮新启动的克隆 Gradle daemon（pid 9560）及 worker（23408）继承重定向输出句柄，verify 包装器在构建完成后等待管道 EOF 停滞；手动终止这两个克隆进程后脚本继续并完成比较/清理（wrapper elapsed 1727s 含约 15 分钟停滞，构建 12m19s；日志已归档）。后续可改进 verify 脚本/构建调用方式避免新 daemon 持有句柄。
