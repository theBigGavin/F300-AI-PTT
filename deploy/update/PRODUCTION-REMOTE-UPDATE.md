# F300 远程升级静态源（生产 HTTPS，仅升级）

- URL: `https://f300.hermes.cc.cd/update-manifest.json`
- DNS: `f300.hermes.cc.cd A 28.0.1.183`，Cloudflare 灰云（仅 DNS）。
- VPS: `tokvault`，Ubuntu 24.04 x86_64，已运行 Caddy v2.11.9。R198 只追加 f300 静态站点块，备份 `/etc/caddy/Caddyfile.bak-r198-*`，`caddy validate` 通过后 reload；原有 tokvault.stream/www 规则未改动。
- 静态根: `/opt/f300`，只读浏览器不启用目录列表，不代理 DSH/API。
- 已部署: `update-manifest.json` 764 B SHA256 `34fd0a808a3d495b21a6650891def05c3672b70b5b3a45a7d751c0d80c7601e8`；`F300-ShengTan-0.4.1-kiosk.apk` 297448723 B SHA256 `610795209fea5b66d89fc228552cf4cd313fb7f4c55bd4d937be7ef1c430a8d0`。
- 公网 HTTPS 检查：manifest 200 application/json，APK HEAD 200 application/vnd.android.package-archive Content-Length297448723；证书由 Caddy 自动签发。根/其他路径不发布 API。
- Manifest versionCode38 与当前已装 R197 build38 相同，是当前可下载基线，不会触发“升级到更高版本”的提示。已装旧配置若 updateUrl 仍为本地回环，必须一次性改为生产 HTTPS URL 或安装带生产默认更新源的 bootstrap 新 BUILD，然后以后才可全远程升级。Android覆盖升级必须保持同一签名密钥。
- 后续发版：在本地构建并验签、生成更高versionCode manifest（apkUrl绝对HTTPS）、用正式发布密钥签名，分别上传临时名后原子 mv manifest 最后发布；不要上传私钥或keystore.properties。
