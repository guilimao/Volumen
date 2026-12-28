# 测试

## 自动化

```bash
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew assembleDebug
```

当前单元测试包括：

- `RuntimeVersionTest`：日期版本数值比较、patch 版本、拒绝不稳定版本。
- `GalleryDlVersionTest`：三段版本比较与超长数字溢出保护。
- `DownloadProgressTest`：未知总长、越界百分比。
- `DownloadMappingTest`：Room 字段与领域模型往返。
- `GitHubReleaseParserTest`：官方 URL、stable 通道、可选 digest。
- `ReleaseSignatureVerifierTest`：使用真实 yt-dlp 2026.12.12 manifest 与签名，
  覆盖正确签名、篡改、GitHub digest 冲突和重复条目。
- `RuntimeArchiveValidatorTest`：shebang+ZIP、路径穿越、原生文件、版本不匹配。
- `DownloadEventParserTest`：结构化进度事件与非法输入。
- `DownloadFormatsTest`：FFmpeg 可用/不可用时的格式策略。
- `Converter` 单元测试：命令参数（`-f mp4`、`afade=t=out`、有界校验）、锚定元数据解析、错误映射、有界 stderr 与临时文件命名。
- `RuntimeInstallerTest` / `NetworkSecurityTest` / `GalleryDlRuntimeManagerTest`：跨进程锁、SHA 校验、保留旧版本、DNS 白名单与更新状态机。
- `DownloadRepositoryPollingTest` / `DownloadLogStoreTest` / `MediaScanPlannerTest`：跨进程签名轮询、日志脱敏与限制、扫描重链接与 tombstone。
- `test_bridge_concurrency.py` / `test_dual_engine_discovery.py` / `test_gallery_dl_runtime.py` / `test_media_errors.py`：Python 桥读写锁、延迟 gallery 等待、取消、错误传播与运行时切换（CI 运行）。

## Android 仪器测试

`./gradlew :app:connectedDebugAndroidTest` 包含以下自包含测试：

- `AppSmokeTest`：启动 Compose 界面并验证主导航。
- `RuntimeSmokeTest`：安装内置运行时，验证 yt-dlp/EJS 版本、QuickJS 与 FFmpeg
  可执行性。
- `DownloadFlowTest`：在设备回环地址启动本地 HTTP 服务器，使用真实 yt-dlp
  完成 MP4 解析、下载、FFmpeg 后处理和 MediaStore 导出，不依赖外网。
- `ImageFlowTest`：验证直接 PNG/GIF 的识别、下载、MediaStore MIME 与导出。
- `ImageFlowTest` 的图集用例：验证 yt-dlp 失败后回退 gallery-dl、两项图片下载与
  多输出记录。
- `ConversionFlowTest`：使用真实内置 FFmpeg 将已下载 PNG 压缩为 JPEG，制作
  GIF/APNG/WebP/MP4 与有序图片序列，验证 APNG 输入保帧、MP4 序列有限循环时长、
  MediaStore MIME 与新媒体库记录。
- `FormatSelectionTest`：图像多选/全选、分类左右滑动与标签切换、视频/音轨独立选择、
  短格式列表不保留最大分页高度。
- `MediaDetailsLayoutTest`：详情弹窗首帧稳定展开、异步加载/切换媒体不改变锚点、
   内部滚动不关闭、裁剪入口、GIF 原生参数默认值，以及内联高级设置与图集保序。
- `MediaTrimFlowTest`：验证多段重排/变速视频导出、GIF 单段与重排变速、Composition 顺序、
  原名后缀防重、原分辨率、逐帧可变时长、定时画布烧录、跨选段时间偏移、多视频轨导出和媒体库记录。
- `NleTimelineTest`：验证多轨片段移动、裁边、分割、关联音视频同步、分离与轨道显隐。
- `NleWorkspaceLayoutTest`：验证剪辑工作台横屏双栏布局、时间轴可用高度、
  预览/时间轴/属性面板互不遮挡、导出面板替代属性面板、超短屏滚动布局，以及真实时间轴在横屏布局中的渲染。
- `NleCompositionTest`：验证多条 sequence、gap、源区间、变速、音视频开关与画布效果。
- `NleGifTimelineTest`：验证 GIF 单轨/单源/首尾相接约束、压实与画布钳制、重排/裁剪/变速/拖动，以及片段导出画布平移。
- `MediaClipImporterTest`：验证视频/音频 content URI 导入、元数据、缓存副本与清理。
- `MediaCanvasRendererTest`：验证透明画布、画笔/矩形/椭圆/文字像素、边界与拖动限制。
- `MediaCanvasEditorTest`：验证画笔滑动、擦除点击和文字落点等 Compose 触摸交互。
- `GifOutputTimelineTest`：验证小数变速下逐帧输出区间累计与选段总时长一致。
- `MediaScanFlowTest`：验证保存目录增量扫描、重复扫描零新增、删除不复活和下载队列隔离。
- `ConverterIntegrationTest`：真实执行内置 `libffmpeg.so`，验证 M4A 音频输出、音量/淡出、MPEG-4 往返转码、GIF 重编码保帧与 GIF 首帧图像操作。
- `NleCompositionRuntimeTest`：验证 Media3 6 声道降混与静音音频轨组合构建。
- `SharedUrlTest`：验证分享文本 URL 提取、大小写 scheme、IDN 与非 http(s) 拒绝。
- `DownloadFlowTest`：验证下载中进度持久化（实时进度写入独立 `download_progress` 表，不触发下载库全表重读）。
- Room 迁移 3→4：新增 `download_progress` 表与 `downloads(status, createdAtEpochMs, extractor)` 索引，schema 见 `core/data/schemas`。

## 手动矩阵

至少覆盖：

| 维度 | 用例 |
| --- | --- |
| 系统 | API 26、29、34、35、36；16 KB page-size 设备 |
| ABI | arm64 真机、x86_64 模拟器 |
| 下载 | 单个视频、仅音频、M4A、MP4 合并、MKV 合并 |
| 格式 | 视频/音频/图像分类、不可用格式过滤、无媒体链接错误 |
| 格式 | 混合图库左右滑动、图像多选/全选、仅入队所选媒体 |
| 格式 | 预设与自定义原始格式、未知分辨率排序、双引擎 GIF 合并 |
| 音轨 | 缺失 codec 的音轨保留、视频/音轨独立选择、合并与无声标签 |
| 并发 | 下载运行期间解析、yt-dlp 与 gallery-dl 并行发现 |
| 导航 | 下载队列跳转媒体库后返回下载页 |
| 存储 | 自定义保存目录、Video/Audio/Images 分类、重名文件 |
| 工具 | 图片压缩/转码、GIF/APNG/WebP/MP4 动图、音频压缩/调整 |
| 工具 | 完整/自选范围、尺寸/裁剪、原生/手动帧率、颜色/抖动、循环/变速、图片序列 |
| 工具 | 视频 Media3 裁剪、动图兼容裁剪、定时画布图层与撤销重做 |
| 工具 | 剪辑器横屏：视频多轨工作台与动图剪辑器双栏布局、旋转不崩溃、系统栏安全区 |
| 更新 | yt-dlp GPG 更新、gallery-dl PyPI 更新、版本切换与回滚 |
| 队列 | 多个任务、暂停/继续、取消、失败重试、进程杀死后重开应用 |
| 存储 | MediaStore 导出、重名文件、打开/分享、卸载后公共文件保留 |
| 更新 | 正常更新、无网络、GitHub 403、签名失败、哈希不匹配、健康检查失败 |
| 运行时 | QuickJS `-e`、FFmpeg `-version`、yt-dlp 版本与 EJS 版本匹配 |
| 权限 | 拒绝通知权限、API 26–28 拒绝存储权限 |
| 安全 | 不使用 `file://`、不允许执行下载的原生文件、日志 URL 查询串脱敏 |

### 多尺寸验证（手动）

除上述矩阵外，至少覆盖以下屏幕/字体组合，重点检查 UI 元素遮挡、硬编码尺寸和比例：

- 320×480dp（超小屏）、360×640dp（小屏）、411×914dp（手机竖屏）
- 914×411dp（手机横屏）
- 600×960dp（折叠屏/大屏手机）、800×1280dp（平板竖屏）、1280×800dp（平板横屏）
- 字体缩放 1.3（手机竖屏的下载格式选择、媒体库、设置页、媒体详情与剪辑器）
- 大屏验证点：侧边导航栏、列表内容最大宽度 760dp、设置页运行时头部在窄宽度下堆叠、
  剪辑器移除顶栏/底部导出栏后的内嵌操作条与超短屏滚动布局。

真实网站测试应作为手动或 nightly smoke，不放进 PR 的稳定断言，以避免站点变化
导致随机失败。建议用本地 HTTP fixture 验证解析、下载、合并和取消。

## CI

`.github/workflows/android.yml` 在 PR 与 main 分支运行 JDK 17 + Python 3.11 +
Android SDK 36 的 `lintDebug`、`testDebugUnitTest`、Python 桥测试和 `assembleDebug`，并上传测试
报告与 APK。原生二进制已提交，CI 不需要安装 NDK。Android 仪器测试（`connectedDebugAndroidTest`）
需要模拟器/KVM，当前在本地或 nightly 运行。
