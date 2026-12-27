# yt-dlp 独立更新设计

## 信任链

1. APK 内置 yt-dlp 公钥，指纹固定为
   `AC0CBBE6848D6A873464AF4E57CF65933B5A7581`。
2. 从官方 GitHub Release 下载 `SHA2-256SUMS` 与 `SHA2-256SUMS.sig`。
3. Bouncy Castle 验证 detached OpenPGP 签名，并拒绝弱哈希、未来时间和与 release
   日期不匹配的签名。
4. 从已签名 manifest 读取唯一的 `yt-dlp` SHA-256；如 GitHub API 也提供 digest，
   两者必须一致。
5. 下载官方 `yt-dlp` ZIP，限制大小并流式计算 SHA-256。
6. 校验 ZIP 根目录只包含 `yt_dlp/`、`yt_dlp_ejs/` 和 `__main__.py`，拒绝路径穿越、
   原生文件和异常展开大小。
7. 在独立下载进程导入候选版本，核对版本、EJS 和 QuickJS 可执行性。
8. 写入临时 active 指针并 fsync、原子 rename；旧版本不会立即删除，至少保留上一版本，
   待后续健康校验通过后再清理（保留 active 与最新其他版本，共 2 个）。

## 为什么不直接执行官方 Linux arm64 文件

官方没有 Android/Bionic 二进制。Linux arm64 glibc/musl 可执行文件不能直接在
Android 运行。Android 10 起，targetSdk 29+ 应用也不能从可写 app home 执行
下载的文件。Volumen 因此使用 APK 内置的 Chaquopy CPython，只把纯 Python ZIP
作为数据读取。

## 更新状态机

```text
Idle → Checking → Available → Downloading → Installing → Updated
                 └→ UpToDate
任何失败 → Failed（保留当前 active 版本）
```

候选版本只有在健康检查成功后才会激活。激活前会再次检查下载队列，有排队/运行中任务
时拒绝更新；激活后如果 DataStore 写入失败，不会删除仍被 active 指针引用的新版本。
active 指针读取会校验 `.installed` 标记与归档 SHA-256；损坏或缺失时回退内置运行时。
版本比较按数字段进行，只接受
`YYYY.MM.DD[.rev]`，拒绝 nightly、prerelease 和降级。

## 回滚与密钥轮换

当前 active 版本就是 last-known-good；失败候选会被删除，旧版本在成功激活前不会
被清理。如果新版本在后续使用中失效，可重新安装 APK 内置版本或发布修复版。
公钥轮换需要随 APK 更新，不能从网络动态获取，否则会破坏端到端信任根。

## 自动更新

WorkManager 每天运行一次唯一周期任务，遵守网络类型与低电量约束。自动更新与手动
更新共用同一状态机；后台周期任务不启动前台服务，避免 Android 12+ 的后台 FGS 限制。
下载队列非空时 yt-dlp 更新会失败并提示用户等待；gallery-dl 更新与版本切换在激活前
也会检查下载队列。

## 上游依据

- yt-dlp release 文件与签名：https://github.com/yt-dlp/yt-dlp#release-files
- yt-dlp EJS：https://github.com/yt-dlp/yt-dlp/wiki/EJS
- Android 可写目录执行限制：
  https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission
- Chaquopy：https://chaquo.com/chaquopy/doc/current/android.html

## gallery-dl 独立更新

gallery-dl 的 GitHub Release 不提供可下载工件，官方稳定版分发源是 PyPI。
Volumen 固定读取 `pypi.org/pypi/gallery-dl/json`，只接受
`files.pythonhosted.org` 上的 `gallery_dl-X.Y.Z-py3-none-any.whl`，并校验：

- PyPI 元数据中的 SHA-256、稳定三段式版本与非 yanked 状态；
- wheel 内的 `version.py`、METADATA、WHEEL 与 GPL-2.0 LICENSE（校验许可证正文）；
- 纯 Python 标签、路径穿越、原生文件与异常展开大小。

gallery-dl 的候选版本探测经 `EngineProvider` 在 `:downloader` 进程执行，主/UI 进程不会
加载 Python。wheel 校验会拒绝重名条目、限制每条解压大小，并在校验/解压前后复核 SHA-256。

该模型没有工件级 GPG 签名，也没有 PyPI provenance；SHA-256 用于检测损坏并绑定
PyPI 元数据，不能防御 PyPI、发布者账号或设备 TLS 信任链被攻破。设置页会明确
展示这一点。安装目录与 active 指针独立于 yt-dlp，旧版本保留供切换或回滚。
