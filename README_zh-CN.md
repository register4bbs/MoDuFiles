# MuDoFiles

[English](README.md)

> **Fork 声明**：MuDoFiles 是张海（Hai Zhang）[Material Files](https://github.com/zhanghai/MaterialFiles) 的复刻，由 [register4bbs](https://github.com/register4bbs) 维护，遵循 [GPL-3.0](LICENSE) 分发，原项目版权声明与许可证保持不变。请支持原作者。

一个开源的 Material Design 安卓文件管理器。除上游 Material Files 的全部能力（Root、压缩包、FTP/SFTP/SMB/WebDAV、面包屑、Linux 权限与 SELinux 等）之外，MuDoFiles 新增以下特色功能。

## MuDoFiles 新增特性（上游没有的）

### 看得见、断不掉的传输
- **应用内传输进度条**（固定在文件列表上方，**占据布局空间把内容顶下去，不再遮挡列表**）：已传/总量、实时速度（3 秒滑动窗口混合）、平滑 ETA。
- **结果常驻**：传输完成后保留结果行 `N 个目录、M 个文件 · 大小 · 用时 · 平均速度`，点 ✕ 才关闭（参考 MoDuFTP）。
- **掉线自动重连 + 中途断点续传**：FTP/SFTP/SMB/WebDAV 传输被掐断后自动重连（最多 3 次，2s/4s/6s 退避），从隐藏的 `.mudopart` 分片继续传；传满未改名的分片直接改名收尾。
- **传输期间列表不刷新**：文件行不会跳来跳去，最后一个任务结束后统一刷新一次。

### 网络可靠性（源自 MoDuFTP 的设计）
- **域名解析 IPv4 优先**，可切换模式：IPv4 优先 / 仅 IPv4 / 仅 IPv6 / 系统默认（设置页），作用于 FTP/SFTP 建连与 WebDAV DNS。
- **FTP PASV 内网地址回退**：服务器回报不可达内网地址时自动改用控制连接对端 IP。
- **会话保留**：FTP 全部 socket 开 TCP keep-alive；SFTP 开 60 秒 SSHJ 传输层心跳，空闲不掉线（绿点=已连接）。
- **连接诊断**：服务器条目 ⋮ →「连接诊断」：DNS → TCP → 服务标识 → 认证 → 目录访问逐段计时并给出结论。
- **SFTP 主机指纹 TOFU**：首次连接记住指纹，指纹变化直接阻断，需重新确认（上游是无条件信任）。

### 抽屉菜单增强
- 服务器连接中显示**绿色圆点**；⋮ 菜单可**断开连接**、**连接诊断**。
- **已打开的本地文件夹**进入抽屉（最近优先，最多 10 个），⋮ 可「关闭」；退后台回前台保留，冷启动清空。
- **服务器列表导入/导出 JSON**：重装免重填（密码需显式勾选包含；私钥永不导出）。
- 常用文件夹精简为**相片、图片、文档、下载**，这 4 个默认**按时间倒序**（新的在最上）。
- **根目录默认隐藏**（无 root 只会报错），可在「添加存储空间 → 根目录」找回。
- **退出**按钮：停传输、断服务器、清状态、杀进程——下次打开必定冷启动。

### 工具箱（源自 MoDuBox 的设计）
- **应用管理**：已装应用列表（图标/版本/APK 大小），一键**备份 APK** 到 `backups/apps`（按 `应用名-v版本名.apk` 命名）、卸载、打开。
- **APK 按应用信息重命名**：`应用名-v版本名.apk`，非法字符清洗、超长截断、重名追加 (2)。
- **APK 安装确认框**：显示应用名、版本、大小、包名，并与已安装版本比对给出提示。

### 工程化
- Release 由 CI 自动构建为 **100% F-Droid 纯净包**（按官方 F-Droid 配方剥离全部非自由依赖），用维护者密钥签名，命名为 `MuDoFiles-v1.0.x-release.apk`（x = 编译次数），自动发布并附**相对上一版的 Changelog**。
- 上游更新**每周一 02:00（北京时间）自动合并**，MuDoFiles 新功能全部保留；冲突时同步任务显式失败而非静默覆盖。
- 每次推送自动跑**模拟器启动冒烟测试**（安装→启动→抓崩溃），闪退类问题会被流水线直接拦下。

## 下载与构建

正式包见 [Releases](https://github.com/register4bbs/MuDoFiles/releases)。构建需要 JDK 17+ 与 Android SDK（compileSdk 37、NDK 30）；release 签名读取 `STORE_FILE`/`STORE_PASSWORD`/`KEY_ALIAS`/`KEY_PASSWORD`（参考 `signing.properties.example`）。

## 许可证

    Copyright (C) 2018 Hai Zhang
    Copyright (C) 2026 register4bbs（MuDoFiles 修改部分）

本项目遵循 GNU GPL v3（或更新版本），完整原文见 [LICENSE](LICENSE)。按照上游 README 的建议，使用自有证书签名的复刻已重命名应用与软件包名（`io.github.register4bbs.modufiles`），避免与原版冲突。
