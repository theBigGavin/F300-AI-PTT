# 更新清单签名密钥轮换 Runbook（R134 起）

> 适用版本：0.4.1 / BUILD 38（自 R134 起支持 `keyId` 绑定的 v2 清单签名）。本文件是操作程序与边界说明；**本仓库不包含任何未来发布私钥**，当前构建的 keyring 只有 `release-2026`（即自带 `CN=F300 ShengTan Release` 公钥的别名）。

## 1. 已实现的机制

- **旧格式（v1，无 `keyId`）**：`f300-update-v1` + 原字段（+ 可选 `mirrors` 段）；用内置 `RELEASE_PUBLIC_KEY_PEM` 验签。所有旧清单（示例清单、R129 自检清单）保持可用。
- **轮换就绪格式（v2，带 `keyId`）**：清单 JSON 增加 `"keyId":"release-2026"` 等；签名载荷为 `f300-update-v2` + `keyId` + 原字段（+可选 `mirrors` 段）。应用在 `UpdateSigning.RELEASE_KEYS`（keyId→公钥 PEM）中查找该 id 并只用该公钥验签。
- **拒绝规则**：
  - `keyId` 存在但格式无效（非 `[A-Za-z0-9._-]{1,64}`）→「更新清单中的签名密钥标识无效」；
  - `keyId` 不在当前构建 keyring →「更新清单使用了当前版本尚未支持的签名密钥（keyId=…）；请先升级到支持该密钥的版本」，不会回退到默认公钥或 v1；
  - v2 清单被篡改任一字段/`keyId`/镜像，或去掉 `keyId` 冒充 v1，或 v1 签名冒充 v2，均验签失败；
  - 未知 id 的清单即使由当前发布密钥签名也被拒绝（先查 keyring，再验签）。
- **签名工具**：`tools/release/sign_update_manifest.py --key-id <id> ...`；不带 `--key-id` 仍生成 v1 清单。`--public-key` 可用对应公钥自校验。
- **自检清单**：`deploy/update/test-manifests/0.4.2-https-keyid.json`（`release-2026`）与 `0.4.2-https-badkeyid.json`（`release-2099`，预期被拒）。

## 2. 关键约束（切换前必读）

1. **旧版本客户端只懂 v1/当前公钥**：`keyId` 一旦进入清单就是 v2 载荷；未升级到含新 keyring 的客户端会把它当作未知 `keyId` 拒绝（或旧于本机制的版本按 v1 验签失败）。因此必须**先让机队装上带下一把公钥的版本，再切换签名钥**。
2. **keyring 编译内置**：不支持远程下发/热更新密钥；每次增删 key 都需要发一个应用版本。
3. **私钥离线保管**：下一把私钥只在离线签名环境/备份介质中存在，不进仓库、不进 CI、不进设备；生成与备份建议双人/双控并记录公钥 SHA-256 指纹。
4. **没有 CRL/OCSP/吊销列表**：泄露时只能通过紧急发版移除/替换 keyring 中的 id；在无法推送新版的设备上需人工侧载。
5. **签名不绑定渠道**：任何拿到合法发布私钥的人都能为任意合规清单签名；keyId 只负责选钥与版本化，不提供额外权限分级。

## 3. 分阶段轮换程序

### 阶段 0：生成下一把密钥（离线）

```powershell
# 在离线签名机执行；私钥不得入库/上传/贴聊天
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out f300-release-2027.key.pem
openssl pkey -in f300-release-2027.key.pem -pubout -out f300-release-2027.pub.pem
openssl pkey -pubin -in f300-release-2027.pub.pem -outform DER | openssl dgst -sha256
```

登记：keyId（建议按年份 `release-2027`）、公钥 PEM、SHA-256 指纹、生成日期、保管人；私钥离线备份（至少两份、异地/保险柜）。

### 阶段 1：发布同时内置旧钥+新钥的版本（仍用旧钥签清单）

- 在 `UpdateSigning.kt` 的 `RELEASE_KEYS` 追加 `"release-2027" to NEXT_PUBLIC_KEY_PEM`（保留 `release-2026`）。
- 新增/更新 JVM 测试：用测试密钥对验证 keyId 选择、错钥拒绝、未知 id 拒绝、v1↔v2 不可互换（参考 `StatusAndUpdateTest` 的 `keyIdManifestVerifiesWithMatchingEmbeddedKeyAndBindsKeyIdAndPrefix`、`unknownKeyIdIsRejectedWithUpgradeGuidanceAndInvalidIdsAreRejected`）。
- 发布构建、真机验证：旧 v1 自检清单仍显示新版本；新的 `release-2026` v2 自检清单可显示；未知 `release-2099` 被拒并提示升级；镜像回退等既有路径不回归。
- 通过现有更新通道分发该版本（仍用旧私钥 + 旧 v1 清单）；**此阶段不要用新私钥签生产清单**。确认机队完成升级（受控试点可人工确认；规模化后需接入版本统计或分批灰度）。

### 阶段 2：切换签名钥

- 用新私钥生成带 `--key-id release-2027` 的 v2 清单；将发布源切到该清单，先小范围/灰度验证：设备「检查更新」→ 发现新版本 → 下载 → SHA/存档/安装（真实安装包仍需按发布流程构建并签名）。
- 旧版客户端仍应通过旧 v1 清单获得更新，直到全部升级；**不要同时把旧 v1 清单指向新钥签名**（旧客户端只信旧公钥）。
- 观察窗口内保留旧私钥仅用于未升级客户端的 v1 清单；记录最后一次使用时间。

### 阶段 3：退役旧钥（可选，后续版本）

- 当确认没有任何受支持客户端依赖 `release-2026` 后，在下一个版本从 `RELEASE_KEYS` 移除该 id（并可更新 `RELEASE_PUBLIC_KEY_PEM` 为主钥），跑完整测试 + 干净克隆 + 真机自检。
- 旧设备若仍停留旧版本，不受影响（它们继续用自带旧钥验证旧 v1 清单）；但一旦新清单只用新 id，它们会收到「尚未支持的签名密钥」提示，需要经旧通道升级。

## 4. 回退/泄露处置

- **切换前发现新私钥泄露**：不发布含该公钥的版本（或发布新版本移除该 id）；生成另一把新钥重新走阶段 0。
- **切换后发现新私钥泄露**：立即用另一把新钥发布带新 keyring 的紧急版本；用旧通道/人工侧载分发；接受新钥签名的版本只信任新 keyring。
- **旧私钥泄露**：持有者能给仍信任 `release-2026`/旧公钥的客户端签任意清单；只能尽快推进机队升级到移除旧钥的版本。没有远程吊销机制。

## 5. 当前缺口（如实）

- 本构建仍只内置 `release-2026` 一把钥；**实际生成/登记/切换下一把私钥属于发布管理与密钥保管决策，尚未执行**。
- 无 HSM/签名服务、无密钥使用审计日志、无远程 keyring/吊销、无灰度发布平台；阶段 2/3 的机队就绪度统计需运营侧数据。
- 真实 0.4.2 更新包（versionCode 39）与新钥签名的真实 APK 尚未存在；R134 真机使用测试清单（目标非 APK，不安装）验证了 `release-2026` v2 路径与未知 id 拒绝。
