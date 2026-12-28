# Volumen 模拟器 UI 测试工具

在已启动的 Android 模拟器上用 **adb + uiautomator** 做真实 UI 操作与剪辑流程验证，
不依赖 scrcpy / maestro / appium。仅使用 shell、adb、Python 3 标准库。

## 文件

| 文件 | 作用 |
| --- | --- |
| `tools/emulator/ui.sh` | 主 CLI：dump、按 text/content-desc 查找与点击、截图、启动/停止、安装/授权、sample 推送、`open-library`、`open-sample` 等 |
| `tools/emulator/ui_xml.py` | `ui.sh` 调用的 XML 解析器（Python 标准库）；也可单独用于 `find`/`summary`/`validate` |
| `tools/emulator/README.md` | 本文件：用法、Compose 说明、全流程测试建议 |
| `tools/emulator/artifacts/` | 运行时生成的 XML/截图（已在 `tools/emulator/.gitignore` 忽略） |

前置条件：

- `adb`：默认 `/usr/bin/adb`，或 `ADB=/path/to/adb`；也会读取 `local.properties` 的 `sdk.dir`
- `python3`（仅标准库；项目本身构建也需要 Python）
- 模拟器已启动并可被 adb 识别；默认序列号 `emulator-5554`

当前环境实测：`emulator-5554`，Android 16 / API 36，x86_64，`1080x2400`，
density 420，locale `en-US`，`sys.boot_completed=1`。

## 快速开始

```bash
# 设备与安装状态
tools/emulator/ui.sh info

# 当前屏幕暴露给 uiautomator 的文本/描述（先 dump 再查看）
tools/emulator/ui.sh summary --fresh

# 直接看当前界面（默认刷新 artifacts/latest.xml）
tools/emulator/ui.sh summary

# 按文本或 content-desc 点击
tools/emulator/ui.sh tap "媒体库"
tools/emulator/ui.sh tap-desc "播放" --wait 5
tools/emulator/ui.sh tap "sample.mp4" --scroll down --nth 1

# 截图 / 原始 XML
tools/emulator/ui.sh screenshot
tools/emulator/ui.sh dump
```

全局选项（必须写在命令之前）：

```text
-s, --serial SERIAL      adb 序列号（默认 emulator-5554 / $ANDROID_SERIAL）
--package PACKAGE        包名（默认 dev.volumen.android.debug）
--activity ACTIVITY      启动 Activity（默认 dev.volumen.android.MainActivity）
--out-dir DIR            截图/XML 输出目录（默认 tools/emulator/artifacts）
```

常用命令速查：

```bash
# 查看/定位
tools/emulator/ui.sh info
tools/emulator/ui.sh dump [file] [--compressed] [--stdout]
tools/emulator/ui.sh summary [file] [--clickable] [--unlabeled] [--all] [--limit N] [--json] [--fresh]
tools/emulator/ui.sh find "文本" [--desc|--text|--contains|--nth N|--clickable|--enabled|--json]
tools/emulator/ui.sh labels [file]
tools/emulator/ui.sh current
tools/emulator/ui.sh screenshot [file]
tools/emulator/ui.sh logcat [--clear] [--tail N] [--grep REGEX]

# 交互
tools/emulator/ui.sh tap "文本" [--wait SEC] [--scroll [down|up|both]] [--nth N] [--dry-run]
tools/emulator/ui.sh tap-desc "内容描述" ...
tools/emulator/ui.sh tap-text "文本" ...
tools/emulator/ui.sh tap-xy 540 1200
tools/emulator/ui.sh longpress "文本" [--duration MS] [--nth N]
tools/emulator/ui.sh drag "文本" <dx> <dy> [duration_ms] [查找选项]
tools/emulator/ui.sh swipe <x1> <y1> <x2> <y2> [duration_ms]
tools/emulator/ui.sh scroll <down|up|left|right> [count]
tools/emulator/ui.sh text "ASCII 文本"
tools/emulator/ui.sh key back

# 等待
tools/emulator/ui.sh wait-text "文本" [--timeout SEC] [--desc|--contains|...]
tools/emulator/ui.sh wait-any "导出完成" "导出失败" [--timeout SEC]
tools/emulator/ui.sh wait-focus [pattern] [--timeout SEC]

# 应用生命周期
tools/emulator/ui.sh install [apk] [--no-grant]
tools/emulator/ui.sh grant
tools/emulator/ui.sh start | stop | restart

# 媒体与流程
tools/emulator/ui.sh push-sample [src] [dest]
tools/emulator/ui.sh scan-media [device-path|--volume]
tools/emulator/ui.sh open-library
tools/emulator/ui.sh open-sample [name] [--keep] [--timeout SEC]

# 其他
tools/emulator/ui.sh rotate portrait|landscape|auto
tools/emulator/ui.sh animations on|off
```

`tap` / `find` 的匹配默认是 **text 或 content-desc 完全相等**；常用选项：

- `--desc` / `--text`：只匹配对应字段；`--contains`：子串；`--regex`：正则
- `--nth N`：同名节点选第 N 个（例如多个“打开/分享”）
- `--scroll [down|up|both]`：LazyColumn/详情页滚动查找（`--scroll-max N` 控制次数）
- `--wait SEC`：先轮询等待节点出现
- `--enabled`：只匹配“有效启用”节点（见下方 Compose 说明）
- `--dry-run`：只打印将点击的节点和坐标

## 1. 准备 APK、sample 与权限

### 1.1 构建与安装

```bash
./gradlew :app:assembleDebug
tools/emulator/ui.sh install
```

`install` 默认安装 `app/build/outputs/apk/debug/app-debug.apk`，随后自动执行 `grant`；
传 `--no-grant` 可跳过授权。

> **包名注意**：debug 构建带 `applicationIdSuffix = ".debug"`，实际包名是
> `dev.volumen.android.debug`；Activity 类名仍是 `dev.volumen.android.MainActivity`。
> 启动组件为 `dev.volumen.android.debug/dev.volumen.android.MainActivity`。
> release 包请使用 `--package dev.volumen.android`（或 `VOLUMEN_PACKAGE=...`）。

手动等价命令：

```bash
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
```

### 1.2 授予权限

```bash
tools/emulator/ui.sh grant
```

在 API 36 上会授予：

- `POST_NOTIFICATIONS`：避免首次启动时系统通知权限弹窗挡住 UI 自动化
- `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO` / `READ_MEDIA_AUDIO`：媒体库扫描
- `READ_MEDIA_VISUAL_USER_SELECTED`（可选，失败仅告警）

注意：`pm grant` 要求应用已安装且清单声明了权限；`grant` 会自动检查安装状态。
如果应用之前拒绝过权限或权限被永久拒绝，可清除应用数据后重装，或到系统设置中授权。

### 1.3 放置 sample.mp4 并让 MediaStore 发现

```bash
tools/emulator/ui.sh push-sample
```

默认执行：

1. `adb push app/src/androidTest/assets/sample.mp4 /sdcard/Download/Volumen/Video/sample.mp4`
2. `content call --uri content://media --method scan_file --arg /storage/emulated/0/Download/Volumen/Video/sample.mp4`
3. 轮询 `content query` 确认 MediaStore 已建立记录

**为什么必须触发扫描**：Android 10+ 上 `adb push` 到 `/sdcard/Download/...` 不会自动插入
MediaStore 记录，而 Volumen 的 `MediaLibraryScanner` 通过 MediaStore 查询
`Download/Volumen/` 下的媒体；不扫描的话媒体库看不到文件。`scan_file` 在 API 36 上可用，
`scan_volume external_primary` 可作为兜底。

实测结果（`_id=406`）：

```text
Row: 0 _id=406, _display_name=sample.mp4, relative_path=Download/Volumen/Video/, _size=2862, duration=1000
```

手动等价命令：

```bash
adb -s emulator-5554 push app/src/androidTest/assets/sample.mp4 /sdcard/Download/Volumen/Video/sample.mp4
adb -s emulator-5554 shell content call --uri content://media --method scan_file --arg /storage/emulated/0/Download/Volumen/Video/sample.mp4
adb -s emulator-5554 shell content query --uri content://media/external/video/media \
  --projection _id:_display_name:relative_path:_size:duration \
  --where "_display_name='sample.mp4' AND relative_path LIKE 'Download/Volumen/Video/%'"
```

`sample.mp4` 属性：H.264、64x64、1 秒、无音轨、2862 字节。它足够验证进入剪辑器、播放、
分割、画布、导出；但片段很短（最小片段 100ms）、没有音频轨，音频相关能力需要额外测试素材
（见下文“可选测试素材”）。

### 1.4 启动应用并进入媒体库

```bash
tools/emulator/ui.sh start
tools/emulator/ui.sh wait-text "下载" --timeout 20
tools/emulator/ui.sh tap "媒体库"
tools/emulator/ui.sh wait-any "本地媒体" "媒体库为空" --timeout 20
```

或者一条命令：

```bash
tools/emulator/ui.sh open-library
```

进入媒体库后：

- 已授权时 `LibraryViewModel` 会自动扫描 `Download/Volumen`；可点“扫描”强制刷新。
- 列表标题为文件名（`sample.mp4`），因为扫描任务的 `request.title = file.name`。
- 列表按 `createdAtEpochMs DESC` 排序；刚 push 的 sample 修改时间最新，通常在最上方。
- 若未授权，页面按钮显示“授权并扫描”或“前往设置授权”；`open-library` 会给出提示并退出。

### 1.5 打开 sample 并进入剪辑器

```bash
tools/emulator/ui.sh open-sample
```

`open-sample` 默认流程（force-stop 后冷启动，避免上次残留界面）：

1. 启动应用，等待“下载/媒体库”出现
2. 点击底部导航“媒体库”，等待“本地媒体”
3. 检查权限；若“扫描”可用则点一次刷新
4. 等待并点击媒体项 `sample.mp4`（必要时滚动；默认 `--scroll both`）
5. 等待详情面板出现“剪辑”（旧版文案为“裁剪”，脚本两者都兼容）
6. 点击匹配到的“剪辑/裁剪”
7. 等待剪辑器就绪（任意出现“导出”/“画布”；“剪辑”也是详情页动作文案，故不作为就绪判据）
8. 截图到 `artifacts/open-sample.png`，打印 `OPEN_SAMPLE_OK ...`

手动步骤等价于：

```bash
tools/emulator/ui.sh tap "媒体库" --wait 10
tools/emulator/ui.sh wait-any "本地媒体" "媒体库为空" --timeout 20
tools/emulator/ui.sh tap "sample.mp4" --wait 8 --scroll both --nth 1
tools/emulator/ui.sh wait-any "剪辑" "裁剪" --timeout 20
tools/emulator/ui.sh tap "剪辑" --wait 5 --scroll down --nth 1   # 旧版 UI 用 "裁剪"
tools/emulator/ui.sh wait-any "导出" "画布" --timeout 30
```

## 2. Compose 与 uiautomator：如何确认文本/标签

### 2.1 映射规则

`uiautomator dump` 输出的是 Android Accessibility 节点，Compose 的语义映射如下：

| Compose | uiautomator XML 属性 | 说明 |
| --- | --- | --- |
| `Text("媒体库")` | `text="媒体库"` | 通常是独立 `android.widget.TextView` 子节点 |
| `Icon(contentDescription = "播放")` | `content-desc="播放"` | 图标按钮的可访问名称 |
| `Modifier.semantics { contentDescription = ... }` | `content-desc=...` | 如 NLE 的“在播放头分割”等 |
| `Modifier.testTag("nle-workspace")` | **不可见**（除非显式 `testTagsAsResourceId = true`） | 本项目未开启，因此 `resource-id` 基本为空 |

**本项目没有设置 `testTagsAsResourceId`**（已在 `app/src/main` 中 grep 确认），所以
`nle-workspace`、`nle-clip-*`、`nle-mode-*`、`media-trim-action`、`nle-timeline` 等
testTag 不会出现在 uiautomator 中。不要按 testTag 写自动化脚本，请使用可见文本和
content-desc；需要定位纯图标/滑杆时用 `summary --clickable` / `--unlabeled` 获取 bounds，
再配合 `tap-xy` / `swipe` / `drag`。

### 2.2 真实 Compose dump 的实测特征

在 Volumen 下载页（debug 包）实测 dump：

- 共 51 个节点；`resource-id` 只有 `android:id/content`，没有 Compose testTag。
- 文本节点是 `android.widget.TextView`，`clickable="false"`，例如：

```text
text='媒体库' desc='' class=android.widget.TextView bounds=[491,2251][588,2297]
```

- 可点击区域在无标签的父节点 `android.view.View` 上（如底部导航项
  `bounds=[367,2127][713,2337]`、`clickable=true`）。
- 当前选中的底部导航项（“下载”）表现为 `selected="true"`、`clickable="false"`；
  另两个未选中项 `clickable="true"`。
- 禁用按钮（空 URL 时的“读取媒体信息”）文本节点仍是 `enabled="true"`，但父节点
  `enabled="false"`。

因此 `ui_xml.py` 会沿祖先链计算 **effective_clickable / effective_enabled**：

- `--clickable` 匹配“自身或祖先可点击”的节点：`find "媒体库" --clickable` 能找到文本节点。
- `--enabled` 匹配“自身及所有祖先都启用”的节点：禁用的“读取媒体信息”不会匹配。
- `summary` 输出会标注 `[via-parent]` / `[disabled-by-parent]`，便于理解。

### 2.3 如何确认当前界面有哪些文本/标签

```bash
tools/emulator/ui.sh summary --fresh
tools/emulator/ui.sh summary --clickable --fresh     # 包含通过父节点可点击的文本
tools/emulator/ui.sh summary --unlabeled --fresh     # 只有图标/滑杆/色块等无标签可点击节点
tools/emulator/ui.sh dump --stdout | head -c 2000
tools/emulator/ui.sh find "剪辑" --json
```

建议每次进入新页面/改版后先 `summary --fresh`，确认实际标签再写命令；这比硬编码坐标稳健。

### 2.4 当前可用的关键标签（源码核对，改版后以 `summary` 为准）

- 主导航：`下载`、`媒体库`、`设置`；顶栏标题 `Volumen`
- 下载页：`粘贴媒体链接`、`读取媒体信息`、`下载队列`、`清理失败/取消`、`暂无任务`；
  `粘贴`（content-desc）
- 媒体库：`本地媒体`、`Download/Volumen`、`扫描` / `授权并扫描` / `前往设置授权`、
  `媒体库为空`、`打开`、`分享`、`删除记录`
- 媒体详情：`剪辑`（当前工作树已由“裁剪”改名，脚本两者兼容）、`打开`、`分享`、
  `压缩`、`转码`、`制作动图`、`调整音频`、`删除下载记录`、`取消`、`删除记录`；
  视频/动图才有“剪辑/裁剪”
- 剪辑器（视频 NLE）：
  - 模式页签：`剪辑`、`画布`、`音频`
  - 操作条：`返回`（desc）、`撤销项目编辑`（desc）、`重做项目编辑`（desc）、`导出`
  - 播放控制：`上一个帧`、`播放`/`暂停`、`下一个帧`、`从头播放`、`在播放头分割`、
    `删除选中片段`（均为 content-desc）
  - 时间轴工具栏：`导入片段`、`添加视频轨`、`添加音频轨`、`关闭吸附`/`开启吸附`（desc）
  - 片段属性：`速度`、`分离音视频`（desc，compact）、`复制片段`、`删除片段`（desc）、
    `分离`/`复制`/`删除`（非 compact）
  - 导出面板：`正在导出`、`导出完成`、`导出失败`、`导出已取消`、`取消导出`、`打开结果`、
    `完成`、`重新导出`、`重试导出`、`重试`、`关闭`、`收起导出面板`（desc）
  - 加载/错误：`正在准备工作台…`、`无法打开媒体`、`时间轴不可用`、`返回`
  - 轨道：`视频`/`音频`、`静音 Video 1`/`取消静音 Video 1`、`隐藏 Video 1`/`显示 Video 1`
  - 片段长按菜单：`复制`、`分离音视频`、`取消链接`、`变速…`、`精确裁剪…`、`删除`
  - 轨道长按菜单：`新增视频轨`、`新增音频轨`、`重命名轨道`、`删除轨道`
  - 变速面板：`变速 · 已选 N 项`、`速度`、预设 `0.5×` / `1×` / `1.5×` / `2×`、`应用`、`取消`
  - 精确裁剪面板：`精确裁剪`、`时间轴起点 / 终点（秒）`、`起点`、`终点`、`应用`、`取消`
  - 轨道对话框：`重命名轨道`、`删除轨道`、`取消`
  - 空轨占位：`空视频轨`、`空音频轨`、`N 层`（画布轨道）
- 画布：`选择`、`画笔`、`文字`、`矩形`、`椭圆`、`擦除`、`撤销画布编辑`、`重做画布编辑`、
  `粗细`、`编辑文字`、`删除画布元素`、`文字内容`、`应用`、`取消`、`拖动调整画布元素大小`

### 2.5 常见陷阱

- **动画/视频播放会让 dump 失败**：`uiautomator dump` 会等界面 idle，视频/加载动画可能返回
  `ERROR: could not get idle state`。脚本已重试并回退 `--compressed`；仍失败时先暂停播放，
  或执行 `tools/emulator/ui.sh animations off`。导出期间/进度条动画期间也尽量少 dump。
- **dump 约 2 秒/次**：轮询等待会偏慢；`wait-text` 默认 20s、`--timeout` 可调。
- **同名文本**：`打开`/`分享`/`sample.mp4` 等可能多个；用 `find` 看列表后配合 `--nth N`。
- **懒加载列表**：不可见项不在 dump 中；用 `--scroll down|up|both`。
- **输入文本**：`input text` 仅可靠支持 ASCII；中文/Emoji 会失败。输入框里的 `%s` 代表空格，
  脚本会自动把空格转成 `%s`。URL 输入用 ASCII 即可。
- **横屏**：`rotate landscape` 使用 `wm user-rotation lock 1`；`ui.sh` 的滚动/滑动坐标会按
  当前显示尺寸计算。切回 `rotate portrait` 或 `rotate auto`。
- **系统弹窗**：模拟器 locale 为 `en-US`；首次启动的通知权限弹窗、系统文件选择器、分享面板
  都是英文系统 UI。先 `grant` 可避免通知弹窗。
- **应用可能被其他协作者操作**：本工具不独占模拟器；运行前先 `info`/`current` 确认焦点，
  避免在他人测试中途 `stop`/`open-sample`。

## 3. 后续全流程剪辑测试建议

> 当前工作树有未提交的 NLE 重构改动（多选、变速/精确裁剪面板、片段与轨道长按菜单、
> 详情页“剪辑”文案等），`NleEditor.kt` 已接入新版 `NleTimeline` 签名。**先确认
> `./gradlew :app:assembleDebug` 通过并重新安装**，再跑 UI 流程；改版后标签/布局可能继续
> 变化，每一步先用 `summary --fresh` 校准。

### 阶段 0：准备

```bash
tools/emulator/ui.sh info
tools/emulator/ui.sh animations off          # 提高 dump 稳定性；测完可 animations on
./gradlew :app:assembleDebug
tools/emulator/ui.sh install                 # 安装 debug APK 并授权
tools/emulator/ui.sh push-sample             # 推 sample 并触发 MediaStore 扫描
tools/emulator/ui.sh open-sample             # 冷启动→媒体库→打开 sample→剪辑→NLE
tools/emulator/ui.sh screenshot
```

验收点：`OPEN_SAMPLE_OK`；`summary --fresh` 能看到 `剪辑`/`画布`/`音频` 页签、`导出`、
`播放`（或 `暂停`）、`在播放头分割` 等；截图确认预览/时间轴/属性面板无遮挡。

### 阶段 1：预览与播放

```bash
tools/emulator/ui.sh tap-desc "播放"
sleep 0.6
tools/emulator/ui.sh tap-desc "暂停"          # 播放中不要 dump，先暂停
tools/emulator/ui.sh summary --fresh
```

验收点：播放/暂停按钮的 content-desc 切换；播放头/时间文本变化（如 `00:00.6` / `00:01.0`）。
若 `播放` 按钮不可用或预览黑屏，先看 `logcat --grep 'Media3|Transformer|ExoPlayer|FATAL'`。

### 阶段 2：分割（确定性方案）

`sample.mp4` 只有 1000ms，最小片段 100ms；默认播放头在 0。`下一个帧` 每次前进 40ms，
按 3 次到 120ms 后 `在播放头分割` 才可用：

```bash
tools/emulator/ui.sh tap-desc "下一个帧"
tools/emulator/ui.sh tap-desc "下一个帧"
tools/emulator/ui.sh tap-desc "下一个帧"
tools/emulator/ui.sh tap-desc "在播放头分割"
tools/emulator/ui.sh summary --fresh
```

备选：`tap-desc "播放"` → `sleep 0.5` → `tap-desc "暂停"` → `tap-desc "在播放头分割"`。

验收点：时间轴出现两个片段（`sample.mp4` 文本出现次数增加，或片段时长文本变化）；
`撤销项目编辑` 变为可用（`find "撤销项目编辑" --enabled`）。若提示“请把播放头移到选中片段
内部再分割”，说明播放头太靠近边界或未选中片段；先点一下片段再试。

### 阶段 3：片段选择、移动、变速

```bash
tools/emulator/ui.sh find "sample.mp4"          # 看时间轴片段/属性面板/操作条各节点
tools/emulator/ui.sh summary --fresh

# 移动片段：从时间轴片段文本中心水平拖动（先确认 --nth 是时间轴那个）
tools/emulator/ui.sh drag "sample.mp4" 80 0 --nth 1

# 长按片段打开上下文菜单（长按会自动选中该片段）
tools/emulator/ui.sh longpress "sample.mp4" --nth 1
tools/emulator/ui.sh summary --fresh

# 变速：菜单“变速…” → 预设 1.5× → 应用
tools/emulator/ui.sh tap "变速…"
tools/emulator/ui.sh wait-any "变速 · 已选 1 项" "变速 · 已选 2 项" --timeout 5
tools/emulator/ui.sh tap "1.5×"
tools/emulator/ui.sh tap "应用"
tools/emulator/ui.sh summary --fresh

# 精确裁剪：菜单“精确裁剪…” → 修改“起点/终点” → 应用
tools/emulator/ui.sh longpress "sample.mp4" --nth 1
tools/emulator/ui.sh tap "精确裁剪…"
tools/emulator/ui.sh summary --fresh
```

说明：

- 新版 NLE 点击片段是 **切换多选**（`toggleClipSelection`），点已选中的片段会取消选中；
  长按未选中的片段会自动选中并打开菜单。
- `变速…` 面板中的预设按钮文本是 `0.5×` / `1×` / `1.5×` / `2×`；点击后需再点 `应用`。
- 也可在属性面板拖动“速度”滑杆：`find "速度"` 取标签坐标，再用 `swipe`/`drag` 拖动；
  滑杆本身可能无文本，`summary --unlabeled` 可辅助定位。
- `精确裁剪` 的“起点/终点”是文本框；可先 `tap "起点"`，再用 `text "0.2"` 输入。

验收点：片段时长/速度文本变化；`撤销项目编辑` 可用；属性面板显示所选片段。

### 阶段 4：多轨（可选）

```bash
tools/emulator/ui.sh tap-desc "添加视频轨"
tools/emulator/ui.sh tap-desc "导入片段"        # 打开系统文件选择器
tools/emulator/ui.sh summary --fresh            # 系统 UI 是英文，按实际文本导航
```

`导入片段` 使用 `OpenMultipleDocuments`（`video/*`、`audio/*`），会进入系统 DocumentsUI；
在模拟器上可选择 `Download/Volumen/Video/sample.mp4`。这条链路涉及系统 UI，建议在基础
分割/导出稳定后再覆盖。验证：新轨出现、片段可拖到新轨、`静音`/`隐藏` 轨道可切换。

### 阶段 5：画布图层（可选）

```bash
tools/emulator/ui.sh tap "画布"
tools/emulator/ui.sh tap "矩形"                 # 或 文字 / 画笔 / 椭圆 / 擦除
tools/emulator/ui.sh summary --fresh            # 确认画布模式工具栏与预览区域
tools/emulator/ui.sh screenshot                 # 确定预览坐标
# 在预览区域用 swipe 画矩形/涂抹（坐标按截图确定）
tools/emulator/ui.sh swipe 400 800 700 1000 400
tools/emulator/ui.sh summary --fresh
```

文字图层：`tap "文字"` → 在预览上点击（或点“编辑文字”）→ 出现 `文字内容` 对话框 →
`ui.sh text "Hello"`（ASCII；中文不支持）→ `tap "应用"`。验收：时间轴“画布”行出现元素；
`撤销画布编辑` 可用；导出结果对应时间点可见烧录图层。

### 阶段 6：导出与结果验证

```bash
tools/emulator/ui.sh tap "导出"
tools/emulator/ui.sh wait-any "导出完成" "导出失败" --timeout 120
tools/emulator/ui.sh summary --fresh
```

导出期间会有进度动画，尽量别 dump；用 `wait-any` 轮询即可（每次 dump 约 2s）。
1 秒 64x64 的 sample 通常几秒内完成；若超时，查 `logcat --grep 'Media3|Transformer|FATAL'`。

导出完成后：

1. 记录输出名（`summary` 中 `导出完成` 下方的文件名，或 `find` 输出文件名）。
2. 可选 `tap "打开结果"` 验证外部播放器能打开；更推荐直接验证 MediaStore 文件。
3. `tap "完成"` 收起导出面板，`tap-desc "返回"` 退出剪辑器，回媒体库确认新记录
   （标题形如 `sample.mp4 · 剪辑`，输出名形如 `sample_edit_01.mp4`，重名会追加后缀）。
4. 用 MediaStore 查询并拉取文件到主机，`ffprobe` 验证时长/分辨率/编码/音轨：

```bash
adb -s emulator-5554 shell content query --uri content://media/external/video/media \
  --projection _id:_display_name:relative_path:_size:duration \
  --where "relative_path LIKE 'Download/Volumen/Video/%'" --sort "date_added DESC"

adb -s emulator-5554 pull "/sdcard/Download/Volumen/Video/<输出名>.mp4" /tmp/volumen-export.mp4
ffprobe -v error -show_entries format=duration,size:stream=codec_name,width,height,codec_type \
  -of default=noprint_wrappers=1 /tmp/volumen-export.mp4
```

验收点：输出文件存在且可读；时长符合剪辑（如 0.88s 左右）；分辨率保持 64x64；
H.264/AAC（sample 无音轨则无 audio stream）；媒体库出现新记录且可再次打开/剪辑。

### 阶段 7：横屏与布局

```bash
tools/emulator/ui.sh rotate landscape
sleep 1
tools/emulator/ui.sh screenshot
tools/emulator/ui.sh summary --fresh
# 检查“剪辑/画布/音频”“导出”和时间轴/属性面板 bounds 不重叠
tools/emulator/ui.sh rotate portrait
```

`rotate landscape` 使用 `wm user-rotation lock 1`（已验证可切到 2400x1080）；
`rotate portrait` 恢复 1080x2400；`rotate auto` 恢复自动旋转。

### 阶段 8：异常与回归

- 取消导出：`tap "取消导出"`，确认回到可重新导出状态；再 `tap "重新导出"`。
- 删除片段后撤销/重做；`删除记录` 后重扫不复活（媒体库 tombstone 逻辑）。
- 权限被拒/撤销后进入媒体库，确认“授权并扫描”/“前往设置授权”分支。
- 冷启动恢复：`restart` 后媒体库记录与文件仍在；未完成下载队列恢复（可选）。
- 多尺寸/字体缩放：`wm size`/`wm density` 或系统设置字体缩放（需恢复原值）。
- 每次改版后先 `ui.sh summary --fresh`，不要假设旧标签仍存在。

### 可选测试素材

`sample.mp4` 只有 1 秒且无音频；验证多轨音频、降混、淡入淡出等需要带音轨的更长素材。
可用主机 `ffmpeg` 生成到 artifacts（不提交）：

```bash
mkdir -p tools/emulator/artifacts
ffmpeg -y -f lavfi -i testsrc=size=640x360:rate=30:duration=5 \
  -f lavfi -i sine=frequency=440:duration=5 \
  -c:v libx264 -pix_fmt yuv420p -c:a aac -shortest \
  tools/emulator/artifacts/sample-long.mp4
tools/emulator/ui.sh push-sample tools/emulator/artifacts/sample-long.mp4 \
  /sdcard/Download/Volumen/Video/sample-long.mp4
```

随后在媒体库中打开 `sample-long.mp4` 即可获得更宽裕的分割/变速/多轨操作区间。

## 4. 本次准备过程中已验证的内容

在不动 Volumen 代码、不安装/不操作 Volumen 应用的前提下（测试时 APK 尚未构建），已实测：

- `adb devices -l`：`emulator-5554` 在线；`getprop` 确认 API 36、`sys.boot_completed=1`
- `uiautomator dump` 正常（约 1.9s；normal 与 `--compressed` 均可用）
- `input tap` / `input keyevent`：在 Settings 中点击 “Network & internet” 进入
  `SubSettings`，再 `KEYCODE_BACK` 返回首页
- `screencap`：输出 1080x2400 PNG；`screenshot` 校验 PNG magic
- `push-sample`：`adb push` + `scan_file` 成功，MediaStore 返回
  `_id=406, _display_name=sample.mp4, relative_path=Download/Volumen/Video/, _size=2862, duration=1000`
- `ui.sh` 在 Settings/Launcher 上验证了 `info`、`dump`、`summary`、`find`（text/desc/contains）、
  `tap`、`tap-desc`、`wait-text`、`wait-any`、`key`、`screenshot`、`rotate`（手动验证
  `wm user-rotation`）、`animations`、`push-sample`、`labels`
- 对真实 Volumen 下载页 dump 的分析确认：Compose testTag 不可见；文本节点 `clickable=false`；
  选中导航项不可点击；禁用按钮的文本节点仍 `enabled=true`（因此加入 effective 语义计算）
- `install` / `grant` / `start` / `open-sample` 的“未安装/无 APK”错误路径已检查并给出清晰提示；
  实际安装与打开应用未在本任务中执行（APK 当时未构建）。工具运行期间有其他协作者安装并
  操作了应用，`artifacts/latest.xml` 因此出现真实 Volumen 界面；本任务未对应用执行安装/启动/授权。

## 5. 已知限制

- 没有 scrcpy/maestro/appium；纯图标按钮、滑杆、画布色块没有可访问标签，只能靠
  `summary --clickable`/`--unlabeled` 的 bounds + 坐标操作。
- `uiautomator dump` 对持续动画/视频敏感；导出/播放期间 dump 可能超时，脚本会重试。
- `input text` 不支持中文/Emoji。
- 系统文件选择器、分享面板、外部播放器等系统 UI 的标签是英文，且不属于 Volumen 源码；
  需要按 `summary` 实际输出导航。
- 当前工作树 NLE 正在重构（未提交改动），部分标签/布局/长按菜单可能与上文不同；以构建后
  `summary --fresh` 为准。
