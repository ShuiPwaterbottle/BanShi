# BanShi — Android 多平台视频与 GIF 动图搬运工具

**BanShi**（原名 VidGif / ClipVault）是一款基于 **Kotlin + Jetpack Compose + Material 3** 构建的现代 Android 视频下载与 GIF 动图转运工具，支持 **X (Twitter)**、**Instagram** 和 **哔哩哔哩 (Bilibili)** 的公开视频与 X GIF 动图解析保存，支持自托管云端 FFmpeg 高清音视频合并与双遍调色板 GIF 生成，并内置纯离线 **MP4 转 GIF** 转换器与 GitHub Releases 自动检查更新。

---

## 核心功能

1. **三平台链接智能识别与提取 (`UrlExtractor`)**
   - **X (Twitter)**：支持 `x.com`、`twitter.com`、`t.co` 短链接及推文分享文案，支持多视频推文、引用推文视频以及多清晰度 MP4 选择。
   - **Instagram**：支持 `/reel/`、`/reels/`、`/p/`、`/tv/`、`instagr.am` 链接；内置公开页面元数据提取，同时支持在「设置」中配置自托管解析服务（兼容 Cobalt / `yt-dlp` JSON API）以提升受限区域成功率。
   - **哔哩哔哩 (Bilibili)**：支持直接粘贴 B站 App 完整分享文案（如 `【标题】 https://b23.tv/xxxx`）、标准 `BV` / `AV` 链接、纯 `BV` 号，自动展开 `b23.tv` 短链，支持 **多P分集切换**、自动携带 `Referer` 请求头及备用 CDN 故障切换。

2. **无缝系统分享集成 (`ACTION_SEND`)**
   - 在 X、Instagram 或哔哩哔哩中点击「分享」→ 选择 **BanShi**，自动填入链接并开始解析。
   - 支持一键从剪贴板粘贴，以及可选的「启动时自动读取剪贴板」。

3. **可靠流式下载与相册入库 (`VideoDownloader`)**
   - 实时进度条（已下载大小 / 总大小 / 百分比）与随时取消下载。
   - 遵循 Android 10+ Scoped Storage 规范，通过 `MediaStore` 写入公共目录 `Movies/BanShi` 与 `Pictures/BanShi`（无需危险存储权限），下载完成即刻出现在系统相册中；同时兼容 Android 8–9。

4. **本地下载记录与设置**
   - 下载历史按平台筛选（全部 / X / Instagram / 哔哩哔哩），支持直接调用系统播放器播放、分享视频文件、复制原链接或清理记录。
   - 支持偏好画质（最高画质 / 720p 均衡 / 480p 省流）与自托管解析服务连通性测试。

---

## 技术栈与目录结构

- **语言 / UI**：Kotlin 2.0.21、Jetpack Compose (BOM 2024.12.01)、Material 3
- **网络与图片**：OkHttp 4.12、Kotlinx Serialization 1.7、Coroutines Flow、Coil 2.7
- **最低 / 目标 SDK**：`minSdk = 26` (Android 8.0)，`targetSdk = 35` (Android 15)

```text
app/src/main/java/com/clipvault/app/
├── ClipVaultApplication.kt       # 应用入口与依赖容器初始化
├── MainActivity.kt               # 主 Activity、Share Intent 与旧版存储权限适配
├── di/AppContainer.kt            # 轻量级依赖注入容器
├── domain/
│   ├── model/                    # Platform, VideoInfo, DownloadRecord, AppSettings
│   └── parser/UrlExtractor.kt    # 多平台分享文案与链接智能提取器
├── data/
│   ├── network/                  # OkHttpClient 与 JSON 配置
│   ├── resolver/                 # X / Instagram / Bilibili / CustomApi / Composite 解析器
│   ├── download/                 # 流式下载器与 MediaStore 写入
│   └── storage/                  # 历史记录与设置持久化仓库
└── ui/
    ├── theme/                    # Material 3 浅色/深色主题与平台色板
    ├── state/ & viewmodel/       # MainUiState 与 MainViewModel
    ├── components/               # 平台标签、视频预览卡片、历史卡片
    └── screens/                  # 下载页、历史页、设置页与主导航框架
```

---

## 构建与运行

1. 使用 **Android Studio (Ladybug 2024.2 或更高版本)** 打开项目根目录 `ClipVault/`。
2. 等待 Gradle Sync 自动下载依赖并初始化 Android SDK (API 35) 与 JDK 17。
3. 连接 Android 真机或启动模拟器，点击 **Run (`app`)** 即可安装运行。
4. 运行单元测试：在 Android Studio 中右键 `app/src/test` 选择 **Run Tests**，或在配置好 Android SDK 后执行：
   ```bash
   ./gradlew testDebugUnitTest
   ./gradlew assembleDebug
   ```

---

## 合规与使用说明

- 本应用仅面向公开可访问、无 DRM 保护的视频链接，不提供绕过私密账号、登录墙、大会员付费限制或 DRM 加密的功能。
- 请仅将本应用用于个人合法的离线保存用途，尊重原作者版权并遵守 X、Instagram 及哔哩哔哩的服务条款。
