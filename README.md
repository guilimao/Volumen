# Volumen

Volumen 是一个从零实现的 Android 媒体下载应用，使用 **Kotlin + Jetpack
Compose + Material 3**，通过嵌入式 Python 调用 **yt-dlp**。它包含可持久化的下载
队列、暂停/继续/取消、断点续传、MediaStore 导出、媒体库，以及经过签名校验的
yt-dlp 应用内独立更新。

> 请仅下载你拥有权利或已获授权的内容。应用不绕过 DRM，也不提供站点条款规避功能。

## 功能

- 粘贴链接或从系统分享菜单导入 URL，读取标题、封面、时长与可用格式。
- 支持直接图片/GIF 链接，以及通过 gallery-dl 解析图片平台和图集。
- 兼容 MP4、最佳画质 MKV、原始音频、M4A 音频四种质量策略。
- 单任务前台服务队列，支持暂停、继续、取消、重试与完成后导出。
- Room 持久化任务；重新打开应用可恢复未完成队列。
- yt-dlp 稳定版检查、官方 GPG 签名验证、SHA-256 校验、原子安装与健康检查。
- 内置 QuickJS，为 YouTube EJS 提供离线 JavaScript 运行时。
- 内置精简 FFmpeg，用于本地合并、重封装和 M4A 提取。
- 图片导出到 `Pictures/Volumen`，视频和音频导出到 `Download/Volumen`。
- 支持 arm64-v8a 与 x86_64，最低 Android 8.0（API 26）。

## 架构

```text
:app                    Compose UI、导航、Hilt 组合根、WorkManager
  ├─ :core:model         版本、媒体、下载任务与更新状态
  ├─ :core:data          Room、DataStore、MediaStore 导出
  ├─ :core:network       GitHub Releases、HTTPS 下载、OpenPGP 验签
  ├─ :core:ytdlp         运行时安装/更新、Chaquopy Python 桥接
  ├─ :core:downloader    :downloader 进程、IPC、前台下载队列
  └─ :core:native        APK 内置 QuickJS / FFmpeg 可执行文件
```

UI 进程从不导入 yt-dlp。媒体解析与下载通过 Binder 交给独立的
`:downloader` 进程；更新器只操作纯 Python ZIP，不下载或执行原生代码。详细设计见
[架构文档](docs/ARCHITECTURE.md) 和 [更新安全文档](docs/UPDATING_YTDLP.md)。

## 构建

要求：

- JDK 17
- Android SDK Platform 36 与 Build Tools 36.0.0
- Python 3.11（Chaquopy 构建期依赖；可通过 `uv python install 3.11` 安装）
- Gradle 8.14.4（使用仓库内 wrapper）
- 仅在重新编译原生运行时时需要 NDK `30.0.16248370`

```bash
# 本机路径按实际情况修改 local.properties
./gradlew testDebugUnitTest assembleDebug

# 可选：重新构建 QuickJS / FFmpeg
bash tools/build-native-runtimes.sh
```

生成的 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。原生运行时二进制
已随仓库提供，因此普通构建不需要 NDK；构建脚本会校验上游源码哈希并检查
16 KB ELF 对齐。

## 使用

1. 安装 APK 并授予通知权限；Android 8–9 还需存储权限以导出公共 Downloads。
2. 在“下载”页粘贴媒体 URL，点击“读取媒体信息”。
3. 选择质量并加入队列。下载暂存在应用专属目录，完成后复制到
   `Download/Volumen`。
4. 在“媒体库”页打开或分享已完成的媒体。
5. 在“设置”页检查 yt-dlp 更新，或启用每日自动更新。

## 独立更新边界

**可以独立更新：** 官方 `yt-dlp` ZIP 中的纯 Python `yt_dlp` 与 `yt_dlp_ejs`。

**随 APK 更新：** CPython、Chaquopy、QuickJS、FFmpeg 和原生 Python wheels。
gallery-dl 当前随 APK 固定为 1.32.22，不单独在线更新。
Android 10 起禁止 targetSdk 29+ 应用从可写目录执行文件，因此“下载 exe/so 再
chmod”不是可接受的更新方案。

## 当前限制

- 仅使用 stable 通道；不支持 nightly 选择、cookies 导入、浏览器 cookies 或插件。
- gallery-dl 为 GPL-2.0-only，分发前需评估应用的 GPL 兼容义务。
- 每个任务只处理单个媒体，不递归下载播放列表。
- 进程被系统杀死后，重新打开应用会恢复队列；不会在后台强行重启前台服务。
- FFmpeg 为精简构建，不包含 MP3 编码器、网络协议或 GPL/nonfree 组件；M4A 使用
  内置 AAC 编码器。
- 站点兼容性由 yt-dlp 决定；站点变更、登录、地区或反自动化策略可能导致失败。

## 测试与许可

测试覆盖版本比较、下载模型、GitHub 元数据解析、真实 yt-dlp GPG 验签、ZIP
结构校验、进度事件和质量策略；Android 仪器测试还覆盖真实本地 MP4 下载与
MediaStore 导出。手动测试矩阵见
[测试文档](docs/TESTING.md)，第三方许可见
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
