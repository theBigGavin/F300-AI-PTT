# 公网 HTTPS 更新运输自检清单（非生产更新，测试专用）

这里的两份文件是用**发布密钥**签名的自检清单，只用于 R129 真机验证「公网 HTTPS 取清单 → 验签 → 公网 HTTPS 下载 → SHA-256 → 存档校验拒绝」和「主地址失败 → `mirrors` 回退」两条运输路径。它们**不是可安装的更新**，也不会触发真实安装：

- `versionCode = 39`、`versionName` 分别为 `0.4.2-https-public` / `0.4.2-https-mirror`（仅用于让 updater 认为有更新）。
- 目标资产是 `https://mirrors.aliyun.com/ubuntu/dists/noble/Release` 这份公开的 Ubuntu 元数据文本（254,968 B，SHA-256 `26758a13cecfaff9ff274d31ea9a4633674a999bd130c09f6ecd66a4b8071184`），不是 APK；下载并校验通过后会被 `PackageManager.getPackageArchiveInfo` 判为「更新包不是声谈安装包」并删除。
- `0.4.2-https-public.json`：`apkUrl` 直接指向上述 Aliyun 文本。
- `0.4.2-https-mirror.json`：`apkUrl` 指向 jsDelivr 上不存在的 `missing-primary.bin`（预期 404），`mirrors` 仅含 Aliyun 文本，用于验证回退。
- 签名：`tools/release/sign_update_manifest.py`（canonical payload `f300-update-v1`；`mirrors` 非空时追加 `mirrors` 段并参与签名）。canonical SHA-256：public `303be46a4f963c754bf6c82d0b85624a067d90c39a8584ec6797206f9bafc30f`，mirror `c15ab71d2a173f2a2a9c753f64eb2002ce4b450097e34f1768a4488887996c18`。
- 设备侧验证方法：把私有 `config.json` 的 `updateUrl` 临时指向 jsDelivr 上本目录清单的 commit-SHA 固定地址（`https://cdn.jsdelivr.net/gh/theBigGavin/F300-AI-PTT@<commit>/deploy/update/test-manifests/<file>`），在设置页点「检查更新」→「下载并安装」；预期最终显示「更新下载未完成 / 更新包不是声谈安装包」。验证后恢复原配置、清理 `updates/` 缓存。**不要把这两个 URL 留在生产配置**。
- 私钥从未进入仓库；清单中的 `signature` 可由内置发布公钥验证。

## keyId / v2 签名轮换就绪自检（R134，2026-12-25）

以下两份同样仅用于公网 HTTPS 更新自检，不下载、不安装：

- `0.4.2-https-keyid.json`：`keyId = "release-2026"`（当前内置发布公钥的 id），由 `sign_update_manifest.py --key-id release-2026` 生成；签名载荷为 `f300-update-v2` + keyId + 原字段（canonical SHA-256 `8ecc8b19bc2bc56c8963c70346e6a1487a7252dfdc5e9cafbfe9e5e69506c054`）。预期应用在设置页显示「发现新版本 v0.4.2-https-keyid」即证明 v2/keyId 验签通过。
- `0.4.2-https-badkeyid.json`：`keyId = "release-2099"`（此版本内置 keyring **没有**的 id），仍用发布密钥签名（canonical SHA-256 `8ffc9101c26fa6a7d02bc3155ee188f1975aa3474bc2932eeebb59cf69398157`）。预期应用拒绝并提示「更新清单使用了当前版本尚未支持的签名密钥（keyId=release-2099）；请先升级到支持该密钥的版本」，不显示可下载版本。
- 旧的 `0.4.2-https-public.json` / `0.4.2-https-mirror.json` 保持无 `keyId` 的 v1 格式，用于证明旧签名格式仍被接受（向后兼容）。
- 轮换流程见 `docs/release-key-rotation-runbook.md`；本仓库不包含任何未来发布私钥。
