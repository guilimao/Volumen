# Volumen

Volumen 是一个从零实现的 Android 媒体下载应用，使用 **Kotlin + Jetpack
Compose + Material 3**，通过嵌入式 Python 调用 **yt-dlp**。它包含可持久化的下载
队列、暂停/继续/取消、断点续传、MediaStore 导出、媒体库，以及经过签名校验的
yt-dlp 应用内独立更新。

> 请仅下载你拥有权利或已获授权的内容。应用不绕过 DRM，也不提供站点条款规避功能。

## 功能

- 粘贴链接或从系统分享菜单导入 URL，读取标题、封面、时长与可用格式。
- 支持直接图片/GIF 链接，以及通过 gallery-dl 解析图片平台和图集。
- 可用格式按视频、音频、图像分类，下载区支持左右滑动切换；混合图库可分别选择视频和图像，图像支持多选与全选。
- 自定义格式支持视频与音轨双列表独立选择，无音轨视频自动合并所选音轨。
- 下载期间可继续解析。
- 单任务前台服务队列，支持暂停、继续、取消、重试与完成后导出；“清理失败/取消”只移除失败/取消历史，不会删除媒体库中已完成记录。
- Room 持久化任务；重新打开应用可恢复未完成队列。
- yt-dlp 稳定版检查、官方 GPG 签名验证、SHA-256 校验、原子安装与健康检查。
- gallery-dl 独立更新、版本切换与回滚。
- 内置 QuickJS，为 YouTube EJS 提供离线 JavaScript 运行时。
- 内置精简 FFmpeg，用于本地合并、重封装、M4A 提取和附带媒体工具；支持音量/淡入淡出调整、MPEG-4 二次转码和 AVI 输入。
- 支持 arm64-v8a 与 x86_64，最低 Android 8.0（API 26）。
- 可配置保存目录，默认按 `Video`、`Audio`、`Images` 分类到 `Download/Volumen`。
- 媒体库附带轻量压缩、转码、动图制作与音频调整；动图制作支持 GIF/APNG/WebP/MP4、完整或自选片段、自定义尺寸与裁剪、原生/常用/手动帧率、调色板与抖动、循环、变速和图片序列排序，结果作为新媒体记录保存。GIF 输入会先解码帧再重新编码以保留动画；GIF/APNG 的压缩/转码取首帧。
- 视频和动图支持多段非线性剪辑（分割、排序、变速、单段/拼接导出），结果作为新媒体记录保存。
- 视频与动图剪辑器统一为预览优先的时间轴工作台：单击切换多选、拖动选中项、跨轨拖动、长按片段/轨道菜单、批量分离/复制/变速/精确裁剪、动态缩放与适应时间轴、拖动自动滚动、轨道新增/删除/重命名和可调预览大小；横屏自动切换为双栏布局并适配系统栏安全区；GIF 使用同一工作台，限制为单视频轨、无音频、片段自动首尾相接，并保留添加选段、前移/后移和导出所选片段；暂不包含转场和滤镜。
- 多轨导出支持 1–6 声道降混为立体声，静音音频轨不会阻塞预览或导出；配置变更后保留当前时间轴与画布编辑。
- 视频/动图剪辑器支持定时画布图层：自由画笔、文字、矩形、椭圆，可选颜色/粗细、拖动与缩放、撤销/重做；预览与 MP4/GIF 导出按同一时间轴逐帧烧录。
- 自动增量扫描保存目录中的已有媒体并加入媒体库，按 URI、大小和修改时间去重，不将本地扫描记录混入下载队列。

## 架构

```text
:app                    Compose UI、导航、Hilt 组合根、WorkManager
  ├─ :core:model         版本、媒体、下载任务与更新状态
  ├─ :core:data          Room、DataStore、MediaStore 导出
  ├─ :core:network       GitHub Releases、HTTPS 下载、OpenPGP 验签
  ├─ :core:ytdlp         运行时安装/更新、Chaquopy Python 桥接
  ├─ :core:downloader    :downloader 进程、IPC、前台下载队列
  ├─ :core:converter     轻量 FFmpeg 压缩/转码/动图/音频调整
  └─ :core:native        APK 内置 QuickJS / FFmpeg 可执行文件
```

UI 进程从不导入 yt-dlp。媒体解析与下载通过 Binder 交给独立的
`:downloader` 进程；更新器只操作纯 Python ZIP/wheel，不下载或执行原生代码。详细设计见
[架构文档](docs/ARCHITECTURE.md) 和 [更新安全文档](docs/UPDATING_YTDLP.md)。
视频剪辑在 app 层使用 Media3 `CompositionPlayer`/Transformer 的 `Composition`/`EditedMediaItem` 模型；Compose 预览与 `CanvasOverlay.onDraw` 编码共用时间轴模型和 `MediaCanvasRenderer`。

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
    `Download/Volumen/<媒体类型>`；可在设置中修改根目录。
4. 在“媒体库”页打开或分享已完成的媒体。
5. 在“设置”页检查 yt-dlp / gallery-dl 更新、修改保存目录，或启用每日自动更新。

## 独立更新边界

**可以独立更新：** 官方 `yt-dlp` ZIP 中的纯 Python `yt_dlp` 与 `yt_dlp_ejs`，
以及官方 PyPI 上的 gallery-dl 纯 Python wheel。

**随 APK 更新：** CPython、Chaquopy、QuickJS、FFmpeg 和原生 Python wheels。
gallery-dl 也可独立更新：使用官方 PyPI HTTPS wheel 与 SHA-256 校验，支持版本切换；
它没有工件级 GPG 签名，设置页会明确显示这一信任模型。
Android 10 起禁止 targetSdk 29+ 应用从可写目录执行文件，因此“下载 exe/so 再
chmod”不是可接受的更新方案。

## 当前限制

- 仅使用 stable 通道；不支持 nightly 选择、cookies 导入、浏览器 cookies 或插件。
- gallery-dl 为 GPL-2.0-only，分发前需评估应用的 GPL 兼容义务。
- 每个任务只处理单个媒体，不递归下载播放列表。
- 进程被系统杀死后，重新打开应用会恢复队列；不会在后台强行重启前台服务。
- FFmpeg 为精简构建，不包含 MP3 编码器、网络协议或 GPL/nonfree 组件；M4A 使用
  内置 AAC 编码器，经 `mp4`/`ipod` muxer 输出。包含 `volume`/`afade` 过滤器、
  `mpeg4` 解码器和 AVI demuxer；淡出按探测到的时长使用 `afade=t=out`，不整段缓存音频。
- 站点兼容性由 yt-dlp 决定；站点变更、登录、地区或反自动化策略可能导致失败。
- 附带转换使用内置 FFmpeg 原生编码器：图像为 JPEG/PNG/GIF/APNG，WebP 使用
  静态链接的 libwebp，视频为 MP4（MPEG-4 Part 2），音频为 M4A/AAC；不包含
  H.264、WebM、MP3 编码以保持轻量。动画 WebP 目前只能作为静态首帧处理；单张 GIF
  动图输入由 GifFrameExporter 解码后交给 FFmpeg 按时间戳帧重新编码，GIF/APNG 的
  图像压缩/转码只取首帧。
- 视频剪辑使用 Media3 Transformer 输出 H.264/AAC MP4，画布图层在输出分辨率逐帧烧录。
  Media3 不支持 GIF 多帧解码/编码，因此动图剪辑使用同一时间轴模型选择区间，由
  GifDrawable 解码所选帧、合成画布图层后交给 FFmpeg 兼容导出 GIF。

## 测试与许可

测试覆盖版本比较、下载模型、GitHub 元数据解析、真实 yt-dlp GPG 验签、ZIP
结构校验、进度事件和质量策略；Android 仪器测试还覆盖真实本地 MP4 下载与
MediaStore 导出。手动测试矩阵见
[测试文档](docs/TESTING.md)，第三方许可见
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
