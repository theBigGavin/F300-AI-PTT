# 发布更新清单签名工具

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
  --public-key deploy/update/release-public.pem \
  --out deploy/update/update-manifest.json
```

`--public-key` 可选用发布公钥（`.cache/release-pub.pem` 或从证书导出）自校验签名。成功后把**已签名清单**与 APK 上传到 HTTPS 更新源，并在设备私有 `config.json` 填 `updateUrl`（首次可用外部 `config.json` 导入，导入后外部副本被删除）。

## 已入库示例

- `deploy/update/update-manifest-0.4.0.example.json`：用真实发布密钥签名的格式示例；`apkUrl` 主机为占位 `updates.example.invalid`，`sha256`/`size` 为 0.4.0 kiosk 实际值，**不是可用更新源**。
- `app/src/test/resources/update-manifest-0.4.0.example.json`：同一文件的测试副本；`StatusAndUpdateTest.productionReleaseKeyVerifiesManifestSignedByMaintainerTool` 用内置生产公钥验证该签名，并断言篡改 `versionCode` 后拒绝。

## 当前边界

- 已实现并单测：清单签名验证、嵌入真实发布公钥、拒绝未签名/篡改/错误密钥/非 HTTPS（回环除外）、下载后哈希/大小/版本检查代码保留。
- **未做**：真实 HTTPS 更新服务器与 OTA 下载/安装端到端实测；当前更新源仍为空；旧版本 App（<0.4.0 Round 6）不验证签名，升级到本版前无法靠签名防旧清单；发布私钥备份/移交/轮换流程仍为运维待办。

## 发布物门禁脚本（verify_release_artifacts.py）

在把 `dist/F300-ShengTan-<version>/` 交给任何人之前运行：

```powershell
python tools\release\verify_release_artifacts.py --json-out verification\audit-2026-12-21\round31-release-gate.json
```

脚本只依赖 Python 标准库、`.toolchain/android-sdk/build-tools/35.0.0/{aapt.exe,lib/apksigner.jar}` 与 `.toolchain/jdk17/bin/java.exe`（可用 `--dist/--sdk/--java` 覆盖）。35 项检查（全部通过才 exit 0）：

1. `SHA256SUMS.txt` 与目录内实际 APK 集合完全一致，且每个 APK 哈希匹配（6 个 APK）。
2. kiosk/standalone/release/debug 均为 `com.f300.aiptt` versionCode `32` / versionName `0.4.0`（`aapt dump badging`）。
3. 签名（`apksigner verify --print-certs`）：kiosk/standalone/release 与 release-signed androidTest 证书 SHA-256 必须为发布证书 `238906f6…c252ed`（DN `CN=F300 ShengTan Release`）；debug 与 debug androidTest 必须为 Android Debug 证书 `0a33c978…fcb2db`。
4. Manifest 分层（`aapt dump xmltree`）：三个生产变体不得 `android:debuggable=true`、不得包含 `TePreviewActivity`；debug 必须 debuggable 且包含 `TePreviewActivity`。
5. 资产分层：三个生产变体不得包含任何 debug-only 资产（`tts-matcha/lexicon-en-us.matcha.txt`、`tts-matcha/model-steps-3.onnx`、`tts-matcha/vocos-16khz-univ.onnx`、`tts-piper-streaming-a12/{encoder,decoder}.onnx`）；debug 必须包含全部 5 项；三个生产 APK 资产集合相同且为 debug 子集。

Round 31 实测：当前 dist **PASS 35/35**（`round31-release-gate.json`）。负向测试：把 debug APK 换到 kiosk 槽位后 **FAIL 29/35**（哈希不匹配、签名变成 Android Debug、debuggable、TePreviewActivity、候选/基准资产泄漏、生产资产集合不一致），exit 1（`round31-release-gate-negative.json`）。边界：这是本地 dist/构建产物校验，不替代干净克隆构建、CI、真机安装或 OTA 端到端；`verification/audit-*` 为本地证据不入库。

## 一键本地发布构建脚本（build_release.ps1）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\build_release.ps1 `
  -GateReport verification\audit-2026-12-21\round33-release-build-gate.json
```

阶段：读取 `app/build.gradle` 的 versionName/versionCode → 设置 `JAVA_HOME=.toolchain/jdk17` → `gradlew testDebugUnitTest testKioskUnitTest assembleDebug assembleKiosk assembleRelease assembleStandalone assembleDebugAndroidTest` → 运行 DSH 桥单测（默认 16/16；`-SkipBridgeUnit` 可跳过）→ 用 `keystore.properties` 的发布密钥重签 `app-debug-androidTest.apk`（密码只读入内存并传给 apksigner，不打印）→ 复制 6 个 APK 与 `docs/release-notes-0.4.0.md` 到 `dist/F300-ShengTan-<version>/` → 重新生成 `SHA256SUMS.txt` → 调用 `verify_release_artifacts.py`（35 项，失败即抛错）→ 输出 `RELEASE BUILD COMPLETE ... gate=PASS`。支持 `-SkipTests`、`-SkipBridgeUnit`、`-GateReport`、`-BridgeReport`。

Round 33 实测（Windows PowerShell 5.1）：`BUILD SUCCESSFUL in 12s`（增量；单测 up-to-date）、`BRIDGE 16/16 passed`、gate **PASS 35/35**、exit 0；日志 `round33-build-release.log`、报告 `round33-release-build-gate.json`。随后把脚本产出的 kiosk 安装到测试机：`lastUpdateTime=2026-12-21 22:13:12`，拉回 SHA-256 `990051a0…de2d4ba` 与 dist 一致；主界面、Kiosk `LOCKED`、配置/三进程 + frpc/vaults 保持。

**注意（可复现性边界）**：脚本为本地流水线，不是托管 CI；仍依赖本地 `.toolchain` SDK/JDK 与 Gradle/模型缓存，干净克隆构建未验证。相同源码下 Gradle 重新 `packageKiosk/packageRelease/packageStandalone` 及重签测试 APK 后，APK **字节哈希会变化**（Round 33 实测 kiosk 由 `90a57a96…` 变 `990051a0…`，debug 未变）；因此以脚本刷新后的 `SHA256SUMS.txt`、release notes 与 gate 报告为准，不要沿用旧哈希。`verify_release_artifacts.py` 当前硬编码 0.4.0 文件名与 versionCode 32，升级版本需同步更新门禁常量。
