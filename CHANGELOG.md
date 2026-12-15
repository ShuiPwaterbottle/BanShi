# 更新日志 (Changelog)

## [v1.1.3] - 2026-12-15
### 修复与改进
- **彻底修复 X (Twitter) `ftypiso5` 非 16 像素对齐动图（如 270×270 含 B 帧与 edit list 的 MP4）解码失败问题**：
  - **新增 `ftypiso5` 容器头原地标准化**：针对 Twitter/X 动图非分片 MP4 却标记为 `ftypiso5`/`iso6` 导致部分安卓机型 Stagefright 提取器拒读的问题，自动原地标准化为通用 `ftypisom`/`iso2`（保持文件长度与 `stco` 偏移完全不变），兼容所有原生组件。
  - **新增离屏 `EGL14 + OpenGL ES 2.0 SurfaceTexture` 渲染抽帧引擎**：优先让 `MediaCodec` 解码到标准 `Surface`，由 GPU 自动处理任意厂商私有 YUV/UBWC 像素格式、非 16 对齐裁剪、旋转矫正与双线性缩放，解决部分机型 ByteBuffer/Image 模式解码返回空帧或抛出无消息 `IllegalStateException` 的问题。
  - **新增纯 Kotlin MP4 轨道解复用器（`Mp4SampleDemuxer`）**：完全绕过系统 `MediaExtractor`，直接解析 `stsd/avcC/stts/ctts/stss/stsc/stsz/stco/elst` 并将 AVCC 样本转换为标准 Annex-B 码流直喂 `MediaCodec`，作为系统解复用器异常时的终极兜底。
  - **修复 `MediaCodec` 多项底层兼容性隐患**：不再在收到 `INFO_OUTPUT_FORMAT_CHANGED` 之前提前访问 `codec.outputFormat`；为每个候选解码器构造独立 `MediaFormat` 避免污染；完善多引擎级联与失败诊断信息输出。

### 安装说明
- 已安装 `v1.0.3` 及以上版本的用户可直接下载 `VidGif-v1.1.3.apk` **覆盖升级**（无需卸载）。

---

## [v1.1.2] - 2026-12-15
### 修复与改进
- **重构 GIF 抽帧解码引擎（彻底解决部分设备解码空帧问题）**：新增基于 Android 底层 `MediaExtractor` + `MediaCodec` 通用软件解码器（优先调用标准软解并直接读取 YUV420 帧）的抽帧管线，完整支持非 16 像素对齐尺寸、`ftypiso5` 封装及含 B 帧的 MP4 视频，同时将原 `MediaMetadataRetriever` 保留为备用回退方案。
- **大幅提升 MP4 转 GIF 速度与流畅度**：顺序流式解码替代逐帧随机 seek，转码耗时显著降低，并完整支持 0°/90°/180°/270° 旋转矫正。

### 安装说明
- 已安装 `v1.0.3` 及以上版本的用户可直接下载 `VidGif-v1.1.2.apk` **覆盖升级**（无需卸载）。

---

## [v1.1.1] - 2026-12-15
### 修复与改进
- **修复部分机型转换 X GIF 动图报「无法获取视频时长」的问题**：针对 Twitter GIF 采用的 `ftypiso5` MP4 封装，升级为三层时长与分辨率探测（`MediaMetadataRetriever` 改用更稳的 `FileDescriptor` → `MediaExtractor` 视频轨解析 → 纯 Kotlin MP4 `mvhd`/`mdhd` 容器头直接解析）。
- **新增按帧索引回退抽帧与源文件校验**：兼容 Android 9+ `getFrameAtIndex` 顺序抽帧回退，并对下载到的临时源文件进行非空与非网页校验，遇到网络/代理拦截时给出明确提示。

### 安装说明
- 已安装 `v1.0.3` / `v1.1.0` 的用户可直接下载 `VidGif-v1.1.1.apk` **覆盖升级**（无需卸载）。

---

## [v1.1.0] - 2026-12-15
### 新功能与重大更新
- **应用正式更名为 VidGif**：更直观体现「视频解析下载 + GIF 动图转换」的核心定位（底层包名与永久发布签名保持不变，**支持直接在 `v1.0.3` 上无缝覆盖升级**，历史记录与设置完整保留）。
- **X (Twitter) GIF 动图自动识别**：解析 X 推文时自动识别原帖是 **GIF 动图**还是**普通视频**，并在预览卡片上标注 `GIF 动图` / `视频` 标签。
- **双格式保存（MP4 + GIF）**：解析任意视频或 X GIF 链接后，均同时提供 **「保存为 GIF 动图 (.gif)」** 与 **「下载视频 (MP4)」** 两个按钮（识别为 X GIF 时主推保存真 `.gif` 动图，保存至系统相册 `Pictures/VidGif`，可直接发微信/Telegram 动图）。
- **新增独立「MP4 转 GIF」工具页**：
  - 支持从手机相册任选本地 MP4 视频，或在「下载记录」中点 GIF 图标一键导入刚下载的视频；
  - 支持滑动截取起止片段（最长 20 秒）、自选帧率（8 / 12 / 15 fps）与输出宽度（320 / 480 / 640 px）；
  - 纯 Kotlin 端侧 GIF89a 编码（Median-Cut 256 色自适应调色板 + 高速 LZW 压缩），无需额外引入数十 MB 原生 FFmpeg 库，安装包依然轻巧。

### 安装说明
- 已安装 `v1.0.3` 的用户可直接下载 `VidGif-v1.1.0.apk` **覆盖升级**（无需卸载）。

---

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
