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
