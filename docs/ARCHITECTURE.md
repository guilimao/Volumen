# 架构说明

## 1. 模块与依赖方向

依赖方向从 UI 指向核心模块，核心实现不依赖 Compose：

- `:core:model` 是纯 Kotlin/JVM 模块，定义不可变状态与稳定版本比较。
- `:core:data` 实现 Room DAO、DataStore 设置和 MediaStore 发布。
- `:core:network` 只负责官方 release 元数据、HTTPS 下载和 Bouncy Castle 验签。
- `:core:ytdlp` 管理版本目录、原子 active 指针、Chaquopy Python 桥接和更新状态机。
- `:core:downloader` 实现 Binder IPC、前台 Service、队列、取消与进度节流。
- `:core:converter` 实现轻量 FFmpeg 转换、取消、进度与错误映射。
- Media3 Transformer 在 app 层实现视频 `Composition`/`EditedMediaItem` 剪辑、定时画布图层、预览和 MP4 导出。
- `:core:native` 只打包 APK 内置的 QuickJS/FFmpeg 可执行文件。

## 2. 进程模型

```text
Main process
  Compose / ViewModel / Room / DataStore
  GitHub updater (BouncyCastle, no Python)
        │ ContentProvider.call（同步 Binder 调用）
        ▼
:downloader process
  EngineProvider  → inspect / runtime probe / gallery-dl probe
  DownloadService → foreground queue / progress / cancellation
  Chaquopy CPython → yt-dlp / gallery-dl Python API
  QuickJS / FFmpeg → nativeLibraryDir executables
```

独立进程避免 yt-dlp 的 Python 模块缓存影响 UI 进程，也降低解释器崩溃带来的
影响。每次调用前 bootstrap 会清除 `yt_dlp*` 模块、把选中的 ZIP 插入
`sys.path[0]`，并验证 `yt_dlp.__file__` 来自该 ZIP。
引擎调用使用同步 `ContentProvider.call`，Binder 负责请求生命周期，避免异步
`Message` 被 Handler 回收导致的数据丢失。

## 媒体路由与图片

`inspect_media` 先调用 yt-dlp；如果结果包含完整音视频格式，不再等待 gallery-dl 即可返回；
否则回退到 gallery-dl 的 `DataJob`，支持专用图片 extractor 与显式 `generic:` 网页
回退。图片和图集下载使用 gallery-dl 的 `DownloadJob` 与自定义输出 sink，获得逐文件
进度和完成路径；文件头检测会规范化 GIF/JPEG/PNG/WebP/BMP 扩展名与 MIME；直接图片/GIF
由双引擎发现时会按 URL/媒体 ID 去重，避免重复条目与重复下载。

所有媒体统一发布到 `MediaStore.Downloads` 的 `Download/<saveFolder>/<类别>`，
默认 `saveFolder=Volumen`，类别为 `Video`、`Audio`、`Images`。一个图集任务在
Room 中保存多个 `DownloadOutput`。

解析与下载错误在 Python 桥中分类为 `NO_MEDIA`、`LOGIN_REQUIRED`、
`ACCESS_DENIED`、`RATE_LIMITED`、`NETWORK` 等结构化错误，Binder 传递错误码与
用户可读文本，UI 不再直接显示 runtime traceback。

格式发现以 yt-dlp 为主；无声视频、无可用格式或图片/GIF 结果会补充查询
gallery-dl，并合并真实发现的 items。自定义列表展示 yt-dlp 原始格式，分辨率
未知但 URL/编码元数据有效的视频格式会显示“未知分辨率”并排在已知分辨率之后。
yt-dlp 与 gallery-dl 的发现通过双线程池并行执行；gallery-dl 的全局配置由锁
保护，避免解析与图集下载互相覆盖。yt-dlp 操作使用读写锁：解析/下载可并发（下载期间可继续解析），
运行时切换/探测使用独占写锁；gallery-dl 运行时路径显式传入，不再依赖共享全局变量。

自定义格式展开区始终同时显示视频轨道与音轨列表，两者独立选择并默认选中最佳
音轨。无音轨视频与所选音轨合并为 MKV；来源没有独立音轨时明确标记为无声视频。
音轨识别结合 yt-dlp 的 codec、扩展名与格式说明，编码字段缺失的真实音轨不会丢失。

## 3. 下载状态机

```text
QUEUED → RUNNING → COMPLETED
   │         │
   │         ├→ PAUSED → QUEUED
   │         └→ FAILED → QUEUED
   └────────────→ CANCELLED
```

- Room 是持久化事实源；Compose 观察 DAO Flow。
- 启用 Room 多实例失效通知，并合并基于聚合签名的低频轮询（活动任务 1 秒、空闲 15 秒），
  确保 UI 能及时看到 `:downloader` 进程写入的状态，包括快速完成/失败与取消。
- 前台 Service 内使用单消费者 Channel，保证同一时刻只有一个 yt-dlp 任务。
- Python progress hook 通过 `MutableSharedFlow` 发送结构化 JSON。
- UI/数据库/通知分别节流；实时进度写入独立的 `download_progress` 表（约 750 ms 一次），
  不再让每次进度更新触发 `downloads` 列表查询失效；`downloads` 增加 status/createdAtEpochMs/extractor 索引。
- 暂停/取消设置协程取消标记，Python hook 与调用边界检查该标记，实现协作式取消。
- 下载完成后先写入 MediaStore，再删除应用专属暂存文件。

## 4. 存储

- 运行时：`noBackupFilesDir/yt-dlp-runtime/<version>/yt-dlp`。
- active 指针：`noBackupFilesDir/yt-dlp-runtime/active`，临时文件 fsync 后 rename。
- gallery-dl 运行时：`noBackupFilesDir/gallery-dl-runtime/<version>`，独立 active
  指针；无独立安装时回退 APK 内置版本。更新源为 PyPI 官方纯 Python wheel。
- 下载暂存：`getExternalFilesDir(DOWNLOADS)/Volumen/<taskId>`。
- 保存目录通过命令 extra 传入 `:downloader`，下载进程不读取 DataStore；清理队列只删除
  FAILED/CANCELLED 历史及其暂存目录，COMPLETED 记录保留在媒体库。
- 日志：应用专属外部目录 `logs/<taskId>.log`，单文件上限 512 KB，URL 查询串脱敏。
- 最终媒体：API 29+ 写入 `MediaStore.Downloads`；API 26–28 写入公共 Downloads
  并触发媒体扫描。

## 媒体工具

`:core:converter` 直接调用 `nativeLibraryDir/libffmpeg.so`，使用参数数组而非
shell，支持取消、超时、结构化进度和原子输出。工具只生成新文件并发布为新的
媒体库记录，不修改原文件；图像为 JPEG/PNG/GIF/APNG/WebP，视频为 MPEG-4 Part 2 MP4，
音频为 AAC M4A。动图高级设置保留原生时间轴，并按需应用裁剪、变速、帧率、
调色板/抖动和循环；图集使用有序静态图片序列，最多 300 帧。
转换任务运行在单例仓库的应用级作用域中，离开媒体库不会取消；界面使用内联
进度条展示，不弹出阻塞对话框。

GIF 配置通过 `libffmpeg.so -i` 的只读元数据探测获取显示宽高、小数帧率和时长（有界 stderr、
锚定解析与尺寸/像素上限）；
原生分辨率不添加缩放，原生帧率直接写入 `fps` 滤镜，静态图使用安全回退帧率。
多轨视频剪辑使用 `NleProject` 描述素材、视频/音频轨和 `NleClip`；1–6 声道音频通过
constant-power 矩阵降混为立体声，静音音频轨不参与导出，避免 Media3 同时移除音视频轨。每条轨按时间排序后通过
`EditedMediaItemSequence.addGap` 补齐空隙，片段使用 `ClippingConfiguration` 限制源区间、
`SpeedProvider` 处理变速，并按 `videoEnabled/audioEnabled` 与轨道静音状态设置
`removeVideo/removeAudio`。视频轨通过 `Presentation` 统一到项目输出尺寸；多条 sequence
组成同一个 Media3 `Composition`，因此 CompositionPlayer 与 Transformer 共享多轨预览/导出模型。
视频轨按界面从上到下的顺序注册，Media3 的第一个视频源位于最上层，因此上方轨道覆盖下方轨道。
导入素材先复制到应用缓存并探测时长、尺寸与音视频轨，分离音视频时使用 `linkGroupId` 保持
移动、裁剪、变速和分割同步。
画布元素使用归一化坐标与输出时间轴的 `startMs/endMs` 描述；文字自动适配换行并缓存每层绘制对象；Compose 预览通过
`MediaCanvasRenderer` 绘制活跃图层与 draft，`MediaCanvasOverlay` 则在导出时继承 Media3
`CanvasOverlay`，在每帧 `onDraw` 中用同一渲染器按输出时间轴过滤并绘制。画布效果只挂在
Transformer 的 Composition 级，避免预览重复烧录，也避免选段边界偏移和 GL 管线重建。
预览、单段导出和整条时间轴导出共享相同的数据模型与绘制逻辑，不需要自研 OpenGL/MediaCodec 管线。
由于 Media3 默认只能读取 GIF 的单帧且没有 GIF 编码器，动图剪辑共享同一选段顺序/区间/变速模型，
使用 GifDrawable 按顺序解码帧、在对应输出帧时间合成活跃画布元素并保留帧时长，再通过
FFmpeg `makeGif(List<File>)` 兼容导出 GIF。预览和导出都将零时长帧按 100ms 处理，并在解码前
限制源 GIF 总帧数，避免帧炸弹导致内存耗尽。
动图剪辑复用同一套 NLE 时间轴与长按菜单，但以 `NleProject` 为编辑真源并保持单视频轨、
无音频、片段首尾相接；每次提交会压实片段顺序并把画布钳制到内容末尾，导出时通过
`toGifSegments()` 转回现有 `GifFrameExporter` 段模型，因此不改变 GIF 的预览/编码管线。
导出使用 image2 纳秒文件时间戳与末尾哨兵帧保留可变帧率，并限制帧数、像素和临时磁盘预算。
内置 FFmpeg 对 GIF 输入只能输出首帧，因此“制作动图”处理单张 GIF 时也先经 `GifFrameExporter`
按时间戳帧解码，再交给 `makeGif(List<File>)` 重新编码；GIF/APNG 的图像压缩/转码只取首帧。

## 保存目录增量扫描

API 29–32 通过 `MediaStore.Downloads` 的 `RELATIVE_PATH` 前缀批量读取元数据，API 33+
并行查询 Images/Video/Audio 媒体集合以兼容新的媒体访问边界，API 26–28 在 IO 线程遍历
文件目录；扫描不调用 FFmpeg，也不逐文件打开描述符。`media_scan_index` 以 URI 为主键记录
指纹、关联任务和忽略墓碑，Room 事务批量写入，
未变化文件零写入，缺失文件只统计不删除，用户删除的记录不会自动复活。

下载队列的 `observeTasks()` 过滤 `local-scan` 记录，媒体库使用 `observeLibraryTasks()`。
稳定空闲时轮询只执行活动任务计数，有任务时读取全表并在 active→idle 时再读一次，
避免上千媒体空闲时每秒全表加载。扫描记录与 FFmpeg/Media3 新记录跳过逐文件 URI 修复，
旧下载记录仍保留按文件名修复逻辑。

## 5. 网络与安全

- 更新 API 固定为 `api.github.com/repos/yt-dlp/yt-dlp/releases/latest`。
- 资产 URL 必须精确匹配官方仓库、tag 和文件名。
- OkHttp 只允许 HTTPS 与 GitHub/PyPI 官方/CDN 主机：应用/网络拦截器 + 自定义 DNS 白名单在连接前拒绝非白名单主机，并保留系统 TLS 校验；release 元数据使用有界流读取。
- APK 内置 yt-dlp 公钥，指纹硬编码；运行时绝不下载公钥。
- 验签、摘要、版本、ZIP allowlist 和健康检查全部通过后才切换 active 指针。
- 不允许降级；激活前再次检查下载队列，有排队/运行中任务时拒绝更新（gallery-dl 更新/切换同样检查）。
- 候选 gallery-dl 探测经 `EngineProvider` 在 `:downloader` 进程执行，主进程不加载 Python。
- 运行时激活保留上一版本（保留 active 与最新其他版本），归档/标记/指针及目录执行 fsync；active 指针校验 SHA-256。
- gallery-dl 使用 PyPI HTTPS + SHA-256，无工件级 GPG 签名或 provenance；安装前
  校验版本、METADATA、纯 Python wheel 与 GPL LICENSE，失败时回滚 active 指针。

## 6. 扩展点

- `RuntimeProbe` 可替换为更强的设备矩阵健康检查。
- `QualityMode` 与 `DownloadFormats` 可增加新质量策略，而不改变 Service 队列。
- `EngineGateway` 的 Binder 协议可扩展字幕、播放列表或 cookies 导入，但必须继续
  使用结构化参数，禁止 shell 拼接与任意 Python/命令执行。
