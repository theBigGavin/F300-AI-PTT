# R201 远程 OTA 真机通过（BUILD 43 -> 44）
- F300 从直连 VPS 公网 HTTPS 更新站下载 `F300-ShengTan-0.4.2-kiosk.apk`（297,466,911 B，SHA-256 `219da24ed1213698ed564f90d48ce818cd83947de8fc3622e9f761494e7a80ce`）。
- `SegmentedUpdateDownloader`：8 个独立 Range 分段并行；每段独立持久化并仅续传未完成尾段；网络异常自动退避重试并轮换更新源；旧单文件 `.part` 同 SHA/大小可迁移为第0段；全部齐全后顺序合并、SHA-256/包名/versionCode 校验，再交既有设备所有者静默安装。
- 14:17 下载启动，约一分钟内所有分段达到目标长度；14:18 合并校验，14:19:06 界面显示“正在后台安装更新”，14:19:29 `lastUpdateTime` 更新且安装版本 **versionCode=44 / versionName0.4.2**，主界面 t127 Kiosk LOCKED，保留数据。
- 测试：`UpdateSegmentPlanTest` 3/3通过；release gate43/43、BRIDGE46/46。自动化集成仍需持续重试/杀进程续传专项；但本次真实远程完整下载、校验、安装已通过。
