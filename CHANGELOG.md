# 更新日志 (Changelog)

## [v1.0.3] - 2026-12-14
### 修复与改进
- **彻底修复更新包签名不一致问题**：引入永久固定签名密钥（通过 GitHub Actions Secrets 安全管理）并切换为正式签名 Release 构建，确保从 `v1.0.3` 起之后的所有版本均使用同一证书签名，永久支持直接覆盖升级。
- **包含 v1.0.2 全部修复**：支持无需自托管即可直连解析下载 B站公开视频（已修复 `HTTP 412` 与 `JsonNull is not a JsonArray` 问题）。

### 安装提示（仅本次）
- 由于此前 `v1.0.0`～`v1.0.2` 使用的是 CI 临时随机调试签名，**请先卸载手机上的旧版 ClipVault 一次**，再安装 `ClipVault-v1.0.3.apk`；从本版本起，后续所有更新均可直接覆盖安装、保留历史记录与设置。

---

## [v1.0.2] - 2026-12-14
### 修复与改进
- **修复 Bilibili 内置直连解析崩溃（`JsonNull is not a JsonArray`）**：当 B站 `/x/player/playurl` 接口返回 `"backup_url": null` 时不再抛出异常，现在**无需开启自托管服务**即可直接解析并下载 B站公开视频。
- **全面增强 JSON 空值容错**：为 Bilibili、X (Twitter) 及自定义接口解析器统一引入 `JsonNull` 安全访问扩展方法，避免接口返回 `null` 字段时导致闪退或解析报错。
- **补充回归测试与版本发布说明**：新增 `"backup_url": null` 单元测试，并改进 CI 发布流程，使每个 GitHub Release 自动附带对应版本的清晰更新日志。

### 安装说明
- 支持 Android 8.0+ (API 26)，下载下方 `ClipVault-v1.0.2.apk` 可直接覆盖安装。

---

## [v1.0.1] - 2026-12-14
### 修复与改进
- **修复 Bilibili 接口 `HTTP 412` 风控报错**：自动从 B站公开会话接口 `/x/frontend/finger/spi` 获取并缓存匿名 `buvid3`/`buvid4` Cookie，随请求附带标准请求头。
- **优化短链展开逻辑**：解析 `bili2233.cn` / `b23.tv` 短链时直接读取 `302 Location` 跳转目标，避免拉取完整网页触发 `HTTP 412`。
- **增加 412 自动降级兜底**：当 `/x/web-interface/view` 仍遇限流时，自动刷新 Cookie 重试并降级至 `/x/player/pagelist` 获取分P与 MP4 视频流。

---

## [v1.0.0] - 2026-12-14
### 首个可用版本（基础功能）
- **三平台视频链接解析与本地下载**：支持 **X (Twitter)**、**Instagram** 与 **哔哩哔哩 (Bilibili)** 公开视频链接提取（含 B站完整分享文案、短链、BV/AV 号与多P分集切换）。
- **系统分享菜单直达**：支持从各平台 App 点击「分享 → ClipVault」自动填入并解析。
- **相册直存与下载进度**：Android 10+ 通过 `MediaStore` 直接保存至系统相册 `Movies/ClipVault`，支持实时进度条与取消下载。
- **本地下载记录与设置**：支持按平台筛选历史记录（播放/分享/复制原链接）、清晰度偏好设置以及可选的自托管解析服务（兼容 Cobalt / `yt-dlp` JSON API）。
