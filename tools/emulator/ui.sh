#!/usr/bin/env bash
# Volumen Android emulator UI harness.
#
# Drives a running emulator through adb + uiautomator only (no scrcpy/maestro/
# appium).  See tools/emulator/README.md for the full runbook and Compose notes.
set -Eeuo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
HELPER="$SCRIPT_DIR/ui_xml.py"
PYTHON_BIN="${PYTHON:-python3}"

ADB_BIN=""
SERIAL="${ANDROID_SERIAL:-emulator-5554}"
PACKAGE="${VOLUMEN_PACKAGE:-dev.volumen.android.debug}"
ACTIVITY="${VOLUMEN_ACTIVITY:-dev.volumen.android.MainActivity}"
ARTIFACT_DIR="${UI_ARTIFACT_DIR:-$SCRIPT_DIR/artifacts}"
DEVICE_WAIT_TIMEOUT="${UI_DEVICE_TIMEOUT:-60}"
POLL_INTERVAL="${UI_POLL_INTERVAL:-0.4}"
TAP_SETTLE="${UI_TAP_SETTLE:-0.7}"
SCROLL_SETTLE="${UI_SCROLL_SETTLE:-0.5}"
SCROLL_MAX="${UI_SCROLL_MAX:-10}"

DEVICE_READY=0
SCREEN_W=""
SCREEN_H=""
T_X=""
T_Y=""
T_INFO=""
WAIT_FILE=""
WAIT_MATCH=""

cleanup_live_dump() {
  # `fresh_dump` runs inside command substitutions (subshells), so use the
  # parent PID-based path directly rather than relying on a parent variable.
  rm -f "$ARTIFACT_DIR/live-$$.xml" 2>/dev/null || true
}
trap cleanup_live_dump EXIT

# ---------------------------------------------------------------------------
# Logging and environment
# ---------------------------------------------------------------------------

log() {
  printf '[ui] %s\n' "$*" >&2
}

die() {
  printf '[ui] ERROR: %s\n' "$*" >&2
  exit 1
}

usage() {
  cat <<'EOF'
Volumen 模拟器 UI 工具（adb + uiautomator，无第三方依赖）

用法:
  tools/emulator/ui.sh [全局选项] <命令> [参数]

全局选项（必须写在命令之前）:
  -s, --serial SERIAL       adb 序列号（默认 emulator-5554 或 $ANDROID_SERIAL）
  --package PACKAGE         应用包名（默认 dev.volumen.android.debug）
  --activity ACTIVITY       启动 Activity（默认 dev.volumen.android.MainActivity）
  --out-dir DIR             截图/XML 输出目录（默认 tools/emulator/artifacts）
  -h, --help                显示本帮助

查看与定位:
  info                      设备、API、分辨率、当前焦点、应用安装状态
  dump [file]               导出当前 UI XML；默认写到 artifacts/ui-<时间>.xml 并更新 latest.xml
                            --compressed 使用压缩 dump；--stdout 直接输出 XML
  summary [file]            列出当前可见文本/描述/可点击节点
                            --clickable 只看可点击；--unlabeled 只看无标签可点击节点；
                            --all 看全部节点；--limit N；--json；--fresh 强制重新 dump
  find <query> [选项]       查找节点（默认匹配 text 或 content-desc 完全相等）
                            --desc 只查 content-desc；--text 只查 text；--id 查 resource-id；
                            --all-fields；--contains 子串；--regex；--ignore-case；
                            --clickable；--enabled；--nth N；--include-empty；
                            --json；--file XML（不重新 dump）
  labels [file]             只列文本/描述（紧凑格式）
  screenshot [file]         截图到本地 PNG（默认 artifacts/screenshot-<时间>.png）
  current                   当前前台窗口
  logcat [--clear] [--tail N] [--grep REGEX]

交互:
  tap <query> [选项]        按 text/content-desc 查找并点击
                            --wait SEC 等待出现；--scroll [down|up|both] 滚动查找；
                            --scroll-max N；--nth N；--dry-run；--settle SEC；
                            --desc/--text/--contains/--regex/--ignore-case/--clickable/--enabled
  tap-desc <desc> [选项]    等价于 tap --desc
  tap-text <text> [选项]    等价于 tap --text
  tap-xy <x> <y>            坐标点击
  longpress <query> [选项]  长按节点（--duration MS，默认 900；支持 --wait/--nth）
  drag <query> <dx> <dy> [duration_ms] [查找选项]
                            从节点中心拖动（用于时间轴片段移动/滑杆）
  swipe <x1> <y1> <x2> <y2> [duration_ms]
  scroll <down|up|left|right> [count]
  text <内容>               input text（仅可靠支持 ASCII；空格自动转 %s）
  key <名称|KEYCODE|数字>   back/home/enter/del/tab/... 或 KEYCODE_BACK

等待:
  wait-text <query> [选项]  轮询直到出现（--timeout SEC，默认 20；支持查找选项）
  wait-any <q1> [q2...]     轮询直到任意一个出现（--timeout SEC；--contains/--desc）
  wait-focus [pattern]      等待前台窗口包含 pattern（默认包名；--timeout SEC）

应用生命周期:
  install [apk]             安装 APK（默认 app/build/outputs/apk/debug/app-debug.apk）
                            安装后自动执行 grant；--no-grant 可跳过
  grant                     授予通知与媒体读取权限（先安装应用）
  start                     启动应用
  stop                      强制停止应用
  restart                   stop + start

媒体与流程:
  push-sample [src] [dest]  推送 sample.mp4 到 /sdcard/Download/Volumen/Video/ 并触发扫描
  scan-media [path|--volume] 触发 scan_file（或 scan_volume）并查询 MediaStore
  open-library              启动并进入“媒体库”，等待本地媒体加载
  open-sample [name]        冷启动→媒体库→扫描/定位→打开详情→点击“裁剪”进入剪辑器
                            --name NAME（默认 sample.mp4）；--keep 不 force-stop；
                            --timeout SEC（默认 30）

其他:
  rotate <portrait|landscape|auto>
  animations <on|off>       关闭系统动画可减少 uiautomator dump 等待/失败
  help                      显示帮助

示例:
  tools/emulator/ui.sh info
  tools/emulator/ui.sh summary --fresh
  tools/emulator/ui.sh tap "媒体库"
  tools/emulator/ui.sh tap-desc "播放" --wait 5
  tools/emulator/ui.sh tap "sample.mp4" --scroll down --nth 1
  tools/emulator/ui.sh push-sample
  tools/emulator/ui.sh install && tools/emulator/ui.sh open-sample

说明:
  * 默认包名是 debug 构建的 applicationIdSuffix 结果：dev.volumen.android.debug。
    测试 release 包时请加 --package dev.volumen.android。
  * Compose 的 testTag 默认不会出现在 uiautomator 中；请使用 text/content-desc。
  * 详细流程与 Compose 说明见 tools/emulator/README.md。
EOF
}

resolve_adb() {
  if [[ -n "${ADB:-}" ]]; then
    [[ -x "$ADB" ]] || die "ADB 环境变量指向不可执行文件: $ADB"
    ADB_BIN="$ADB"
    return 0
  fi
  local candidates=("/usr/bin/adb")
  local sdk=""
  if [[ -f "$ROOT_DIR/local.properties" ]]; then
    sdk="$(sed -n 's/^sdk\.dir=//p' "$ROOT_DIR/local.properties" | head -1)"
  fi
  [[ -n "$sdk" ]] && candidates+=("$sdk/platform-tools/adb")
  [[ -n "${ANDROID_HOME:-}" ]] && candidates+=("$ANDROID_HOME/platform-tools/adb")
  [[ -n "${ANDROID_SDK_ROOT:-}" ]] && candidates+=("$ANDROID_SDK_ROOT/platform-tools/adb")
  local candidate
  for candidate in "${candidates[@]}"; do
    if [[ -x "$candidate" ]]; then
      ADB_BIN="$candidate"
      return 0
    fi
  done
  if command -v adb >/dev/null 2>&1; then
    ADB_BIN="$(command -v adb)"
    return 0
  fi
  die "找不到 adb。请安装 Android platform-tools，或设置 ADB=/path/to/adb。"
}

ensure_python() {
  [[ -f "$HELPER" ]] || die "缺少辅助脚本: $HELPER"
  if ! command -v "$PYTHON_BIN" >/dev/null 2>&1; then
    if [[ -x /usr/bin/python3 ]]; then
      PYTHON_BIN="/usr/bin/python3"
    else
      die "需要 python3（仅使用标准库）来解析 uiautomator XML。"
    fi
  fi
  "$PYTHON_BIN" -c 'import sys, xml.etree.ElementTree' >/dev/null 2>&1 \
    || die "python3 不可用或缺少标准库 xml.etree.ElementTree。"
}

adb_cmd() {
  "$ADB_BIN" -s "$SERIAL" "$@"
}

adb_shell() {
  "$ADB_BIN" -s "$SERIAL" shell "$@"
}

ensure_device() {
  if [[ "$DEVICE_READY" == "1" ]]; then
    return 0
  fi
  local deadline=$(( $(date +%s) + DEVICE_WAIT_TIMEOUT ))
  local last_error=""
  while (( $(date +%s) <= deadline )); do
    local state=""
    state=$("$ADB_BIN" -s "$SERIAL" get-state 2>&1 | tr -d '\r' || true)
    if [[ "$state" == "device" ]]; then
      local boot=""
      boot=$(adb_shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n' || true)
      if [[ "$boot" == "1" ]]; then
        DEVICE_READY=1
        return 0
      fi
      last_error="设备在线但系统尚未启动完成（sys.boot_completed=${boot:-?}）"
    else
      last_error="${state:-adb get-state 无输出}"
    fi
    sleep 0.5
  done
  die "设备 $SERIAL 不可用: ${last_error:-等待超时}。请先启动模拟器并确认 'adb devices -l'。"
}

ensure_artifact_dir() {
  mkdir -p "$ARTIFACT_DIR" || die "无法创建输出目录: $ARTIFACT_DIR"
}

display_size() {
  # `wm size` reports the physical panel size and ignores rotation; the current
  # display bounds in `dumpsys window displays` do account for rotation.
  local output=""
  output=$(adb_shell dumpsys window displays 2>/dev/null | tr -d '\r' || true)
  if [[ "$output" =~ cur=([0-9]+)x([0-9]+) ]]; then
    printf '%s %s\n' "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}"
    return 0
  fi
  output=$(adb_shell wm size 2>/dev/null | tr -d '\r' || true)
  if [[ "$output" =~ ([0-9]+)x([0-9]+) ]]; then
    printf '%s %s\n' "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}"
    return 0
  fi
  printf '1080 2400\n'
}

get_screen_size() {
  if [[ -n "$SCREEN_W" && -n "$SCREEN_H" ]]; then
    return 0
  fi
  local size=""
  size=$(display_size)
  SCREEN_W="${size%% *}"
  SCREEN_H="${size##* }"
}

current_focus() {
  local output=""
  local focus=""
  # Capture the full dump before filtering; `grep -m1`/`head -1` would close the
  # pipe early and make `printf` fail with SIGPIPE on the large dumpsys output.
  output=$(adb_shell dumpsys window 2>/dev/null | tr -d '\r' || true)
  focus=$(printf '%s\n' "$output" | awk '/mCurrentFocus/ && !seen { print; seen = 1 }' || true)
  focus="$(printf '%s' "$focus" | sed 's/^[[:space:]]*//')"
  if [[ -z "$focus" ]]; then
    output=$(adb_shell dumpsys activity activities 2>/dev/null | tr -d '\r' || true)
    focus=$(printf '%s\n' "$output" | awk '/mResumedActivity/ && !seen { print; seen = 1 }' || true)
    focus="$(printf '%s' "$focus" | sed 's/^[[:space:]]*//')"
  fi
  printf '%s\n' "$focus"
}

app_installed() {
  adb_shell pm list packages "$PACKAGE" 2>/dev/null | tr -d '\r' | grep -qx "package:$PACKAGE"
}

app_version() {
  local output=""
  local version=""
  output=$(adb_shell dumpsys package "$PACKAGE" 2>/dev/null | tr -d '\r' || true)
  version=$(printf '%s\n' "$output" | awk '/versionName=/ && !seen { print; seen = 1 }' || true)
  printf '%s\n' "$version" | sed 's/^[[:space:]]*//'
}

# ---------------------------------------------------------------------------
# UI dump / lookup
# ---------------------------------------------------------------------------

dump_ui_to() {
  local target="$1"
  local mode="${2:-normal}"
  ensure_device
  # Per-process remote/local names keep concurrent invocations from reading
  # each other's XML while still updating artifacts/latest.xml best-effort.
  local remote="${UI_REMOTE_DUMP:-/sdcard/window_dump.$$.xml}"
  adb_shell rm -f "$remote" >/dev/null 2>&1 || true
  local attempts=0 output=""
  while [[ "$attempts" -lt 3 ]]; do
    attempts=$((attempts + 1))
    if [[ "$mode" == "compressed" ]]; then
      output=$(adb_shell uiautomator dump --compressed "$remote" 2>&1 || true)
    else
      output=$(adb_shell uiautomator dump "$remote" 2>&1 || true)
    fi
    if [[ "$output" == *"dumped to"* ]]; then
      break
    fi
    sleep 0.5
  done
  if [[ "$output" != *"dumped to"* ]]; then
    output=$(adb_shell uiautomator dump --compressed "$remote" 2>&1 || true)
  fi
  if [[ "$output" != *"dumped to"* ]]; then
    die "uiautomator dump 失败: $(printf '%s' "$output" | tr '\n' ' ')。若界面正在播放视频/动画，请先暂停；也可尝试 '$(basename "$0") animations off'。"
  fi
  "$ADB_BIN" -s "$SERIAL" exec-out cat "$remote" > "$target" || die "读取远端 UI XML 失败: $remote"
  adb_shell rm -f "$remote" >/dev/null 2>&1 || true
  [[ -s "$target" ]] || die "UI XML 为空: $target"
  if ! "$PYTHON_BIN" "$HELPER" validate "$target" >/dev/null 2>&1; then
    die "UI XML 解析失败（dump 可能不完整）: $target"
  fi
}

fresh_dump() {
  ensure_artifact_dir
  local live="$ARTIFACT_DIR/live-$$.xml"
  dump_ui_to "$live" "${UI_DUMP_MODE:-normal}"
  cp -f "$live" "$ARTIFACT_DIR/latest.xml" 2>/dev/null || true
  printf '%s\n' "$live"
}

print_hint() {
  local file="$1"
  [[ -f "$file" ]] || return 0
  log "当前可见文本/描述（最多 30 条；完整列表: $(basename "$0") summary --fresh）:"
  "$PYTHON_BIN" "$HELPER" labels "$file" --limit 30 2>/dev/null | sed 's/^/  /' >&2 || true
}

# target_lookup FILE QUERY [MATCH OPTIONS...]
# Sets T_X, T_Y, T_INFO. Returns 1 when nothing matches.
target_lookup() {
  local file="$1"
  local query="$2"
  shift 2
  local line=""
  if line=$("$PYTHON_BIN" "$HELPER" target "$file" "$@" -- "$query" 2>/dev/null); then
    IFS=$'\t' read -r T_X T_Y T_INFO <<< "$line"
    return 0
  fi
  return 1
}

swipe_scroll() {
  local direction="$1"
  get_screen_size
  local w="$SCREEN_W" h="$SCREEN_H"
  local x1 y1 x2 y2
  case "$direction" in
    down)
      x1=$((w / 2)); y1=$((h * 72 / 100)); x2=$((w / 2)); y2=$((h * 32 / 100))
      ;;
    up)
      x1=$((w / 2)); y1=$((h * 32 / 100)); x2=$((w / 2)); y2=$((h * 72 / 100))
      ;;
    left)
      x1=$((w * 80 / 100)); y1=$((h / 2)); x2=$((w * 20 / 100)); y2=$((h / 2))
      ;;
    right)
      x1=$((w * 20 / 100)); y1=$((h / 2)); x2=$((w * 80 / 100)); y2=$((h / 2))
      ;;
    *)
      die "未知滚动方向: $direction（可选 down/up/left/right）"
      ;;
  esac
  adb_shell input swipe "$x1" "$y1" "$x2" "$y2" 350 >/dev/null
}

# do_wait_any TIMEOUT QUERY...
do_wait_any() {
  local timeout="$1"
  shift
  local -a queries=("$@")
  [[ "${#queries[@]}" -gt 0 ]] || die "wait-any 至少需要一个查询文本"
  local deadline=$(( $(date +%s) + timeout ))
  WAIT_FILE=""
  WAIT_MATCH=""
  while true; do
    WAIT_FILE=$(fresh_dump)
    local query
    for query in "${queries[@]}"; do
      if target_lookup "$WAIT_FILE" "$query"; then
        WAIT_MATCH="$query"
        return 0
      fi
    done
    if (( $(date +%s) >= deadline )); then
      return 1
    fi
    sleep "$POLL_INTERVAL"
  done
}

# wait_for_target TIMEOUT QUERY [MATCH OPTIONS...]
wait_for_target() {
  local timeout="$1"
  local query="$2"
  shift 2
  local deadline=$(( $(date +%s) + timeout ))
  WAIT_FILE=""
  while true; do
    WAIT_FILE=$(fresh_dump)
    if target_lookup "$WAIT_FILE" "$query" "$@"; then
      return 0
    fi
    if (( $(date +%s) >= deadline )); then
      return 1
    fi
    sleep "$POLL_INTERVAL"
  done
}

do_tap() {
  local query="${1:-}"
  [[ -n "$query" ]] || die "tap 缺少查询文本"
  shift
  local wait_sec=0
  local scroll_mode=""
  local scroll_max="$SCROLL_MAX"
  local dry_run=0
  local settle="$TAP_SETTLE"
  local no_hint=0
  local -a opts=()
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --desc|--text|--id|--all-fields|--contains|--regex|--ignore-case|--clickable|--enabled)
        opts+=("$1"); shift
        ;;
      --nth)
        [[ $# -ge 2 ]] || die "--nth 需要参数"
        opts+=("--nth" "$2"); shift 2
        ;;
      --wait)
        [[ $# -ge 2 ]] || die "--wait 需要秒数"
        wait_sec="$2"; shift 2
        ;;
      --scroll)
        scroll_mode="down"
        if [[ $# -ge 2 && ( "$2" == "down" || "$2" == "up" || "$2" == "both" ) ]]; then
          scroll_mode="$2"
          shift
        fi
        shift
        ;;
      --scroll-up)
        scroll_mode="up"; shift
        ;;
      --scroll-both)
        scroll_mode="both"; shift
        ;;
      --scroll-max)
        [[ $# -ge 2 ]] || die "--scroll-max 需要数字"
        scroll_max="$2"; shift 2
        ;;
      --dry-run)
        dry_run=1; shift
        ;;
      --settle)
        [[ $# -ge 2 ]] || die "--settle 需要秒数"
        settle="$2"; shift 2
        ;;
      --no-hint)
        no_hint=1; shift
        ;;
      -h|--help)
        usage; exit 0
        ;;
      -*)
        die "tap 未知选项: $1"
        ;;
      *)
        die "tap 多余参数: $1（查询文本含空格时请用引号包住）"
        ;;
    esac
  done

  local file="" found=0
  unset T_X T_Y T_INFO || true
  local deadline=$(( $(date +%s) + wait_sec ))
  while true; do
    file=$(fresh_dump)
    if target_lookup "$file" "$query" "${opts[@]}"; then
      found=1
      break
    fi
    if (( $(date +%s) >= deadline )); then
      break
    fi
    sleep "$POLL_INTERVAL"
  done

  if [[ "$found" != "1" && -n "$scroll_mode" ]]; then
    local -a directions=()
    case "$scroll_mode" in
      down) directions=(down) ;;
      up) directions=(up) ;;
      both) directions=(down up) ;;
    esac
    local direction
    for direction in "${directions[@]}"; do
      local max="$scroll_max"
      if [[ "$direction" == "up" && "$scroll_mode" == "both" ]]; then
        max=$((scroll_max * 2))
      fi
      local i=0
      while (( i < max )); do
        log "未找到“$query”，向 $direction 滚动（$((i + 1))/$max）…"
        swipe_scroll "$direction"
        sleep "$SCROLL_SETTLE"
        file=$(fresh_dump)
        if target_lookup "$file" "$query" "${opts[@]}"; then
          found=1
          break
        fi
        i=$((i + 1))
      done
      if [[ "$found" == "1" ]]; then
        break
      fi
    done
  fi

  if [[ "$found" != "1" ]]; then
    log "未找到可点击节点: $query"
    if [[ "$no_hint" != "1" ]]; then
      print_hint "$file"
    fi
    return 1
  fi
  if [[ "$dry_run" == "1" ]]; then
    printf 'DRY-RUN: %s -> (%s,%s)\n' "$T_INFO" "$T_X" "$T_Y"
    return 0
  fi
  log "点击: $T_INFO -> ($T_X, $T_Y)"
  adb_shell input tap "$T_X" "$T_Y" >/dev/null
  sleep "$settle"
  return 0
}

# ---------------------------------------------------------------------------
# App lifecycle
# ---------------------------------------------------------------------------

start_app() {
  ensure_device
  if ! app_installed; then
    die "应用 $PACKAGE 未安装。请先执行: $(basename "$0") install（默认 APK: app/build/outputs/apk/debug/app-debug.apk）"
  fi
  local output=""
  output=$(adb_shell am start -W -n "$PACKAGE/$ACTIVITY" 2>&1 | tr -d '\r' || true)
  log "am start: $(printf '%s' "$output" | tr '\n' ' ')"
  if printf '%s' "$output" | grep -qiE 'Error:|Exception|does not exist|Unable to find'; then
    die "启动失败: $(printf '%s' "$output" | tr '\n' ' ')"
  fi
  local deadline=$(( $(date +%s) + 15 ))
  while (( $(date +%s) < deadline )); do
    local focus=""
    focus=$(current_focus)
    if [[ "$focus" == *"$PACKAGE"* ]]; then
      return 0
    fi
    sleep 0.3
  done
  log "警告: 启动后当前焦点不包含 $PACKAGE: $(current_focus)"
  return 0
}

stop_app() {
  ensure_device
  adb_shell am force-stop "$PACKAGE" >/dev/null 2>&1 || true
  log "已强制停止 $PACKAGE"
}

grant_permissions() {
  ensure_device
  if ! app_installed; then
    die "应用 $PACKAGE 未安装，无法授权。请先执行: $(basename "$0") install"
  fi
  local sdk=""
  sdk=$(adb_shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' || echo 0)
  local -a permissions=()
  if (( sdk >= 33 )); then
    permissions=(
      android.permission.POST_NOTIFICATIONS
      android.permission.READ_MEDIA_IMAGES
      android.permission.READ_MEDIA_VIDEO
      android.permission.READ_MEDIA_AUDIO
    )
    if (( sdk >= 34 )); then
      permissions+=(android.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    fi
  elif (( sdk >= 23 )); then
    permissions=(android.permission.READ_EXTERNAL_STORAGE)
    if (( sdk <= 28 )); then
      permissions+=(android.permission.WRITE_EXTERNAL_STORAGE)
    fi
  fi
  local core_failed=0
  local permission output
  for permission in "${permissions[@]}"; do
    output=$(adb_shell pm grant "$PACKAGE" "$permission" 2>&1 || true)
    output="${output//$'\r'/}"
    output="$(printf '%s' "$output" | tr '\n' ' ')"
    if [[ -z "$output" ]]; then
      log "已授予 $permission"
      continue
    fi
    log "警告: 授予 $permission 返回: $output"
    if [[ "$permission" != "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" ]]; then
      core_failed=$((core_failed + 1))
    fi
  done
  if (( core_failed > 0 )); then
    die "有 $core_failed 个关键权限授予失败。请确认包名正确且应用已安装；可尝试 'adb shell pm grant' 手动排查。"
  fi
  log "权限授予完成（$PACKAGE）"
}

# ---------------------------------------------------------------------------
# Media preparation
# ---------------------------------------------------------------------------

scan_media_path() {
  local device_path="$1"
  ensure_device
  local name
  name=$(basename "$device_path")
  local relative_dir
  relative_dir=$(dirname "$device_path")
  relative_dir="${relative_dir#/sdcard/}"
  relative_dir="${relative_dir#/storage/emulated/0/}"
  relative_dir="${relative_dir#/}"
  relative_dir="${relative_dir%/}/"

  local collection="content://media/external/video/media"
  local projection="_id:_display_name:relative_path:_size:duration"
  case "${name##*.}" in
    jpg|jpeg|png|webp|gif|bmp|heic|heif)
      collection="content://media/external/images/media"
      projection="_id:_display_name:relative_path:_size"
      ;;
    m4a|mp3|aac|ogg|opus|flac|wav)
      collection="content://media/external/audio/media"
      ;;
  esac

  local scan_output=""
  scan_output=$(adb_shell "content call --uri content://media --method scan_file --arg '$device_path'" 2>&1 | tr -d '\r' || true)
  log "MediaStore scan_file: $(printf '%s' "$scan_output" | tr '\n' ' ')"
  if [[ "$scan_output" != *"Result:"* ]]; then
    log "scan_file 未返回 Result，回退 scan_volume external_primary"
    adb_shell content call --uri content://media --method scan_volume --arg external_primary >/dev/null 2>&1 || true
  fi

  local escaped_name="${name//\'/\'\'}"
  local escaped_dir="${relative_dir//\'/\'\'}"
  local deadline=$(( $(date +%s) + 10 ))
  local found=0
  local query_output=""
  while true; do
    query_output=$(adb_shell "content query --uri $collection --projection $projection --where \"_display_name='$escaped_name' AND relative_path LIKE '$escaped_dir%'\"" 2>&1 | tr -d '\r' || true)
    if [[ "$query_output" == *"Row:"* ]]; then
      found=1
      break
    fi
    if (( $(date +%s) >= deadline )); then
      break
    fi
    sleep 0.5
  done
  if [[ "$found" == "1" ]]; then
    log "MediaStore 已索引 $name:"
    printf '%s\n' "$query_output" | sed 's/^/  /' >&2
    return 0
  fi
  log "警告: 10 秒内未在 MediaStore 查到 $name（relative_path=$relative_dir）。"
  if [[ -n "$query_output" ]]; then
    printf '%s\n' "$query_output" | sed 's/^/  /' >&2
  fi
  return 1
}

# ---------------------------------------------------------------------------
# Commands: inspection
# ---------------------------------------------------------------------------

cmd_info() {
  ensure_device
  local release sdk abi screen density focus display
  release=$(adb_shell getprop ro.build.version.release 2>/dev/null | tr -d '\r' || true)
  sdk=$(adb_shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' || true)
  abi=$(adb_shell getprop ro.product.cpu.abi 2>/dev/null | tr -d '\r' || true)
  screen=$(adb_shell wm size 2>/dev/null | tr -d '\r' | tr '\n' ' ' || true)
  density=$(adb_shell wm density 2>/dev/null | tr -d '\r' | tr '\n' ' ' || true)
  focus=$(current_focus)
  display=$(display_size | tr ' ' 'x')
  printf 'serial: %s\n' "$SERIAL"
  printf 'adb: %s\n' "$ADB_BIN"
  printf 'android: %s (API %s, %s)\n' "${release:-?}" "${sdk:-?}" "${abi:-?}"
  printf 'screen: %s\n' "${screen:-?}"
  printf 'display: %s\n' "${display:-?}"
  printf 'density: %s\n' "${density:-?}"
  printf 'focus: %s\n' "${focus:-?}"
  printf 'package: %s\n' "$PACKAGE"
  if app_installed; then
    printf 'installed: yes (%s)\n' "$(app_version)"
  else
    printf 'installed: no\n'
  fi
  printf 'activity: %s\n' "$ACTIVITY"
  printf 'artifacts: %s\n' "$ARTIFACT_DIR"
}

cmd_dump() {
  local file=""
  local compressed=0
  local stdout=0
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --compressed) compressed=1; shift ;;
      --stdout) stdout=1; shift ;;
      -h|--help) usage; exit 0 ;;
      -*) die "dump 未知选项: $1" ;;
      *)
        [[ -z "$file" ]] || die "dump 多余参数: $1"
        file="$1"; shift
        ;;
    esac
  done
  ensure_artifact_dir
  local target="$file"
  if [[ -z "$target" ]]; then
    target="$ARTIFACT_DIR/ui-$(date +%Y%m%d-%H%M%S).xml"
  else
    mkdir -p "$(dirname "$target")"
  fi
  local mode="normal"
  [[ "$compressed" == "1" ]] && mode="compressed"
  dump_ui_to "$target" "$mode"
  cp "$target" "$ARTIFACT_DIR/latest.xml"
  if [[ "$stdout" == "1" ]]; then
    log "UI XML: $target"
    cat "$target"
  else
    printf '%s\n' "$target"
  fi
}

cmd_summary() {
  local file=""
  local fresh=0
  local -a opts=()
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --fresh) fresh=1; shift ;;
      --clickable|--unlabeled|--all|--json) opts+=("$1"); shift ;;
      --limit)
        [[ $# -ge 2 ]] || die "--limit 需要数字"
        opts+=("--limit" "$2"); shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      -*) die "summary 未知选项: $1" ;;
      *)
        [[ -z "$file" ]] || die "summary 多余参数: $1"
        file="$1"; shift
        ;;
    esac
  done
  if [[ -z "$file" ]]; then
    if [[ "$fresh" == "1" || ! -f "$ARTIFACT_DIR/latest.xml" ]]; then
      file=$(fresh_dump)
    else
      file="$ARTIFACT_DIR/latest.xml"
    fi
  fi
  [[ -f "$file" ]] || die "XML 文件不存在: $file"
  "$PYTHON_BIN" "$HELPER" summary "$file" "${opts[@]}"
}

cmd_find() {
  local query=""
  local file=""
  local json=0
  local -a opts=()
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --desc|--text|--id|--all-fields|--contains|--regex|--ignore-case|--clickable|--enabled|--include-empty)
        opts+=("$1"); shift
        ;;
      --nth)
        [[ $# -ge 2 ]] || die "--nth 需要参数"
        opts+=("--nth" "$2"); shift 2
        ;;
      --json) json=1; shift ;;
      --file)
        [[ $# -ge 2 ]] || die "--file 需要路径"
        file="$2"; shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      --)
        shift
        [[ $# -gt 0 ]] || die "缺少查询文本"
        query="$1"; shift
        ;;
      -*) die "find 未知选项: $1" ;;
      *)
        if [[ -z "$query" ]]; then
          query="$1"
        else
          die "find 多余参数: $1"
        fi
        shift
        ;;
    esac
  done
  [[ -n "$query" ]] || die "用法: ui.sh find <text|content-desc> [选项]"
  if [[ -z "$file" ]]; then
    file=$(fresh_dump)
  fi
  [[ -f "$file" ]] || die "XML 文件不存在: $file"
  [[ "$json" == "1" ]] && opts+=(--json)
  if "$PYTHON_BIN" "$HELPER" find "$file" "${opts[@]}" -- "$query"; then
    return 0
  fi
  print_hint "$file"
  return 1
}

cmd_labels() {
  local file=""
  local fresh=0
  local -a opts=()
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --fresh) fresh=1; shift ;;
      --limit)
        [[ $# -ge 2 ]] || die "--limit 需要数字"
        opts+=("--limit" "$2"); shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      -*) die "labels 未知选项: $1" ;;
      *)
        [[ -z "$file" ]] || die "labels 多余参数: $1"
        file="$1"; shift
        ;;
    esac
  done
  if [[ -z "$file" ]]; then
    if [[ "$fresh" == "1" || ! -f "$ARTIFACT_DIR/latest.xml" ]]; then
      file=$(fresh_dump)
    else
      file="$ARTIFACT_DIR/latest.xml"
    fi
  fi
  [[ -f "$file" ]] || die "XML 文件不存在: $file"
  "$PYTHON_BIN" "$HELPER" labels "$file" "${opts[@]}"
}

cmd_screenshot() {
  local file="${1:-}"
  [[ $# -le 1 ]] || die "用法: ui.sh screenshot [file]"
  case "$file" in
    -h|--help) usage; exit 0 ;;
  esac
  ensure_device
  ensure_artifact_dir
  if [[ -z "$file" ]]; then
    file="$ARTIFACT_DIR/screenshot-$(date +%Y%m%d-%H%M%S).png"
  else
    mkdir -p "$(dirname "$file")"
  fi
  "$ADB_BIN" -s "$SERIAL" exec-out screencap -p > "$file" || die "screencap 失败"
  [[ -s "$file" ]] || die "截图文件为空: $file"
  local magic=""
  magic=$(head -c 4 "$file" | od -An -tx1 | tr -d ' \n')
  if [[ "$magic" != "89504e47" ]]; then
    die "截图不是 PNG（magic=$magic）: $file"
  fi
  log "截图: $file"
  printf '%s\n' "$file"
}

cmd_current() {
  ensure_device
  current_focus
}

cmd_logcat() {
  local clear=0
  local tail=200
  local pattern=""
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --clear) clear=1; shift ;;
      --tail)
        [[ $# -ge 2 ]] || die "--tail 需要数字"
        tail="$2"; shift 2
        ;;
      --grep)
        [[ $# -ge 2 ]] || die "--grep 需要正则"
        pattern="$2"; shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      *) die "logcat 未知参数: $1" ;;
    esac
  done
  ensure_device
  if [[ "$clear" == "1" ]]; then
    adb_shell logcat -c >/dev/null 2>&1 || true
    log "已清空 logcat"
    return 0
  fi
  local output=""
  output=$(adb_shell logcat -d -v time -t "$tail" 2>/dev/null | tr -d '\r' || true)
  if [[ -n "$pattern" ]]; then
    printf '%s\n' "$output" | grep -iE "$pattern" || true
  else
    printf '%s\n' "$output"
  fi
}

# ---------------------------------------------------------------------------
# Commands: interaction
# ---------------------------------------------------------------------------

cmd_tap() {
  do_tap "$@"
}

cmd_tap_desc() {
  local query="${1:-}"
  [[ -n "$query" ]] || die "用法: ui.sh tap-desc <content-desc> [选项]"
  shift
  do_tap "$query" --desc "$@"
}

cmd_tap_text() {
  local query="${1:-}"
  [[ -n "$query" ]] || die "用法: ui.sh tap-text <text> [选项]"
  shift
  do_tap "$query" --text "$@"
}

cmd_tap_xy() {
  [[ $# -eq 2 ]] || die "用法: ui.sh tap-xy <x> <y>"
  local x="$1" y="$2"
  [[ "$x" =~ ^-?[0-9]+$ && "$y" =~ ^-?[0-9]+$ ]] || die "坐标必须是整数: $x $y"
  ensure_device
  adb_shell input tap "$x" "$y" >/dev/null
  log "点击坐标 ($x, $y)"
  sleep "$TAP_SETTLE"
}

cmd_longpress() {
  local query="${1:-}"
  [[ -n "$query" ]] || die "用法: ui.sh longpress <query> [选项]"
  shift
  local wait_sec=0
  local duration=900
  local -a opts=()
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --desc|--text|--id|--all-fields|--contains|--regex|--ignore-case|--clickable|--enabled)
        opts+=("$1"); shift
        ;;
      --nth)
        [[ $# -ge 2 ]] || die "--nth 需要参数"
        opts+=("--nth" "$2"); shift 2
        ;;
      --wait)
        [[ $# -ge 2 ]] || die "--wait 需要秒数"
        wait_sec="$2"; shift 2
        ;;
      --duration)
        [[ $# -ge 2 ]] || die "--duration 需要毫秒数"
        duration="$2"; shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      -*) die "longpress 未知选项: $1" ;;
      *) die "longpress 多余参数: $1（查询文本含空格时请用引号包住）" ;;
    esac
  done
  local file="" found=0
  unset T_X T_Y T_INFO || true
  local deadline=$(( $(date +%s) + wait_sec ))
  while true; do
    file=$(fresh_dump)
    if target_lookup "$file" "$query" "${opts[@]}"; then
      found=1
      break
    fi
    if (( $(date +%s) >= deadline )); then
      break
    fi
    sleep "$POLL_INTERVAL"
  done
  if [[ "$found" != "1" ]]; then
    log "未找到可长按节点: $query"
    print_hint "$file"
    return 1
  fi
  log "长按: $T_INFO -> ($T_X, $T_Y) ${duration}ms"
  adb_shell input swipe "$T_X" "$T_Y" "$T_X" "$T_Y" "$duration" >/dev/null
  sleep "$TAP_SETTLE"
}

cmd_drag() {
  local -a positionals=()
  local -a opts=()
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --desc|--text|--id|--all-fields|--contains|--regex|--ignore-case|--clickable|--enabled)
        opts+=("$1"); shift
        ;;
      --nth)
        [[ $# -ge 2 ]] || die "--nth 需要参数"
        opts+=("--nth" "$2"); shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      -*) die "drag 未知选项: $1" ;;
      *)
        positionals+=("$1"); shift
        ;;
    esac
  done
  [[ "${#positionals[@]}" -ge 3 ]] || die "用法: ui.sh drag <query> <dx> <dy> [duration_ms] [查找选项]"
  local query="${positionals[0]}"
  local dx="${positionals[1]}"
  local dy="${positionals[2]}"
  local duration="${positionals[3]:-400}"
  [[ "${#positionals[@]}" -le 4 ]] || die "drag 多余参数: ${positionals[4]}"
  [[ "$dx" =~ ^-?[0-9]+$ && "$dy" =~ ^-?[0-9]+$ ]] || die "dx/dy 必须是整数: $dx $dy"
  [[ "$duration" =~ ^[0-9]+$ ]] || die "duration 必须是毫秒整数: $duration"
  local file=""
  file=$(fresh_dump)
  if ! target_lookup "$file" "$query" "${opts[@]}"; then
    log "未找到可拖动节点: $query"
    print_hint "$file"
    return 1
  fi
  local x2=$((T_X + dx))
  local y2=$((T_Y + dy))
  log "拖动: $T_INFO ($T_X,$T_Y) -> ($x2,$y2) ${duration}ms"
  adb_shell input swipe "$T_X" "$T_Y" "$x2" "$y2" "$duration" >/dev/null
  sleep "$TAP_SETTLE"
}

cmd_swipe() {
  [[ $# -ge 4 && $# -le 5 ]] || die "用法: ui.sh swipe <x1> <y1> <x2> <y2> [duration_ms]"
  local x1="$1" y1="$2" x2="$3" y2="$4" duration="${5:-300}"
  local value
  for value in "$x1" "$y1" "$x2" "$y2"; do
    [[ "$value" =~ ^-?[0-9]+$ ]] || die "坐标必须是整数: $value"
  done
  [[ "$duration" =~ ^[0-9]+$ ]] || die "duration 必须是毫秒整数: $duration"
  ensure_device
  adb_shell input swipe "$x1" "$y1" "$x2" "$y2" "$duration" >/dev/null
  log "滑动: ($x1,$y1) -> ($x2,$y2) ${duration}ms"
  sleep "$TAP_SETTLE"
}

cmd_scroll() {
  local direction="${1:-down}"
  local count="${2:-1}"
  [[ "$count" =~ ^[0-9]+$ ]] || die "count 必须是正整数: $count"
  case "$direction" in
    down|up|left|right) ;;
    *) die "用法: ui.sh scroll <down|up|left|right> [count]" ;;
  esac
  ensure_device
  local i=0
  while (( i < count )); do
    swipe_scroll "$direction"
    sleep "$SCROLL_SETTLE"
    i=$((i + 1))
  done
  log "滚动 $direction x$count"
}

cmd_text() {
  [[ $# -eq 1 ]] || die "用法: ui.sh text <内容>（请用引号包住）"
  local text="$1"
  [[ -n "$text" ]] || die "text 内容为空"
  if printf '%s' "$text" | LC_ALL=C grep -q '[^ -~]'; then
    log "警告: Android 'input text' 仅可靠支持 ASCII；中文/Emoji 可能无法输入。"
  fi
  local escaped="${text// /%s}"
  escaped="${escaped//\'/\'\\\'\'}"
  ensure_device
  adb_shell "input text '$escaped'" >/dev/null
  log "输入文本: $text"
  sleep "$TAP_SETTLE"
}

cmd_key() {
  [[ $# -eq 1 ]] || die "用法: ui.sh key <back|home|enter|del|tab|...|KEYCODE_xxx|数字>"
  local raw="$1"
  local key=""
  if [[ "$raw" =~ ^[0-9]+$ || "$raw" == KEYCODE_* ]]; then
    key="$raw"
  else
    case "${raw,,}" in
      back) key="KEYCODE_BACK" ;;
      home) key="KEYCODE_HOME" ;;
      enter|return) key="KEYCODE_ENTER" ;;
      del|delete|backspace) key="KEYCODE_DEL" ;;
      tab) key="KEYCODE_TAB" ;;
      space) key="KEYCODE_SPACE" ;;
      escape|esc) key="KEYCODE_ESCAPE" ;;
      power) key="KEYCODE_POWER" ;;
      menu) key="KEYCODE_MENU" ;;
      appswitch|recents) key="KEYCODE_APP_SWITCH" ;;
      volumeup) key="KEYCODE_VOLUME_UP" ;;
      volumedown) key="KEYCODE_VOLUME_DOWN" ;;
      *) key="KEYCODE_${raw^^}" ;;
    esac
  fi
  ensure_device
  adb_shell input keyevent "$key" >/dev/null
  log "按键: $key"
  sleep "$TAP_SETTLE"
}

# ---------------------------------------------------------------------------
# Commands: waiting
# ---------------------------------------------------------------------------

cmd_wait_text() {
  local query="${1:-}"
  [[ -n "$query" ]] || die "用法: ui.sh wait-text <query> [选项]"
  shift
  local timeout=20
  local -a opts=()
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --desc|--text|--id|--all-fields|--contains|--regex|--ignore-case|--clickable|--enabled)
        opts+=("$1"); shift
        ;;
      --nth)
        [[ $# -ge 2 ]] || die "--nth 需要参数"
        opts+=("--nth" "$2"); shift 2
        ;;
      --timeout)
        [[ $# -ge 2 ]] || die "--timeout 需要秒数"
        timeout="$2"; shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      -*) die "wait-text 未知选项: $1" ;;
      *) die "wait-text 多余参数: $1（查询文本含空格时请用引号包住）" ;;
    esac
  done
  if wait_for_target "$timeout" "$query" "${opts[@]}"; then
    printf 'FOUND: %s -> (%s,%s) %s\n' "$query" "$T_X" "$T_Y" "$T_INFO"
    return 0
  fi
  log "等待超时（${timeout}s）: $query"
  print_hint "$WAIT_FILE"
  return 1
}

cmd_wait_any() {
  local -a queries=()
  local -a opts=()
  local timeout=20
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --desc|--text|--id|--all-fields|--contains|--regex|--ignore-case|--clickable|--enabled)
        opts+=("$1"); shift
        ;;
      --timeout)
        [[ $# -ge 2 ]] || die "--timeout 需要秒数"
        timeout="$2"; shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      -*) die "wait-any 未知选项: $1" ;;
      *) queries+=("$1"); shift ;;
    esac
  done
  [[ "${#queries[@]}" -gt 0 ]] || die "用法: ui.sh wait-any <q1> [q2...] [--timeout SEC]"
  local deadline=$(( $(date +%s) + timeout ))
  local file=""
  while true; do
    file=$(fresh_dump)
    local query
    for query in "${queries[@]}"; do
      if target_lookup "$file" "$query" "${opts[@]}"; then
        printf 'FOUND: %s -> (%s,%s) %s\n' "$query" "$T_X" "$T_Y" "$T_INFO"
        return 0
      fi
    done
    if (( $(date +%s) >= deadline )); then
      break
    fi
    sleep "$POLL_INTERVAL"
  done
  log "等待超时（${timeout}s）: ${queries[*]}"
  print_hint "$file"
  return 1
}

cmd_wait_focus() {
  local pattern="${1:-$PACKAGE}"
  local timeout=15
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --timeout)
        [[ $# -ge 2 ]] || die "--timeout 需要秒数"
        timeout="$2"; shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      -*) die "wait-focus 未知选项: $1" ;;
      *) pattern="$1"; shift ;;
    esac
  done
  ensure_device
  local deadline=$(( $(date +%s) + timeout ))
  local focus=""
  while true; do
    focus=$(current_focus)
    if [[ "$focus" == *"$pattern"* ]]; then
      printf 'FOCUS: %s\n' "$focus"
      return 0
    fi
    if (( $(date +%s) >= deadline )); then
      break
    fi
    sleep 0.3
  done
  log "等待焦点超时（${timeout}s）: $pattern；当前: ${focus:-?}"
  return 1
}

# ---------------------------------------------------------------------------
# Commands: lifecycle / media / composite flows
# ---------------------------------------------------------------------------

cmd_start() {
  start_app
  log "已启动 $PACKAGE/$ACTIVITY"
}

cmd_stop() {
  stop_app
}

cmd_restart() {
  stop_app
  sleep 0.5
  start_app
  log "已重启 $PACKAGE/$ACTIVITY"
}

cmd_install() {
  local apk=""
  local no_grant=0
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --no-grant) no_grant=1; shift ;;
      -h|--help) usage; exit 0 ;;
      -*) die "install 未知选项: $1" ;;
      *)
        [[ -z "$apk" ]] || die "install 多余参数: $1"
        apk="$1"; shift
        ;;
    esac
  done
  ensure_device
  if [[ -z "$apk" ]]; then
    apk="$ROOT_DIR/app/build/outputs/apk/debug/app-debug.apk"
  fi
  [[ -f "$apk" ]] || die "APK 不存在: $apk。请先构建: ./gradlew :app:assembleDebug"
  log "安装 $apk -> $SERIAL"
  local output=""
  output=$(adb_cmd install -r "$apk" 2>&1 | tr -d '\r' || true)
  printf '%s\n' "$output" >&2
  if [[ "$output" != *"Success"* ]]; then
    die "安装失败: $(printf '%s' "$output" | tr '\n' ' ')"
  fi
  log "安装成功: $(app_version)"
  if [[ "$no_grant" != "1" ]]; then
    grant_permissions
  fi
}

cmd_grant() {
  [[ $# -eq 0 ]] || die "grant 不接受参数"
  grant_permissions
}

cmd_push_sample() {
  local source=""
  local destination=""
  while [[ $# -gt 0 ]]; do
    case "$1" in
      -h|--help) usage; exit 0 ;;
      -*) die "push-sample 未知选项: $1" ;;
      *)
        if [[ -z "$source" ]]; then
          source="$1"
        elif [[ -z "$destination" ]]; then
          destination="$1"
        else
          die "push-sample 多余参数: $1"
        fi
        shift
        ;;
    esac
  done
  ensure_device
  [[ -n "$source" ]] || source="$ROOT_DIR/app/src/androidTest/assets/sample.mp4"
  [[ -n "$destination" ]] || destination="/sdcard/Download/Volumen/Video/sample.mp4"
  [[ -f "$source" ]] || die "源文件不存在: $source"
  local remote_dir
  remote_dir=$(dirname "$destination")
  adb_shell mkdir -p "$remote_dir" >/dev/null
  log "推送 $source -> $destination"
  local output=""
  output=$(adb_cmd push "$source" "$destination" 2>&1 | tr -d '\r' || true)
  printf '%s\n' "$output" >&2
  if [[ "$output" != *"pushed"* && "$output" != *"1 file"* ]]; then
    die "adb push 失败: $(printf '%s' "$output" | tr '\n' ' ')"
  fi
  adb_shell ls -l "$destination" 2>/dev/null | tr -d '\r' | sed 's/^/  /' >&2 || true
  scan_media_path "$destination"
}

cmd_scan_media() {
  local path=""
  local volume=0
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --volume) volume=1; shift ;;
      -h|--help) usage; exit 0 ;;
      -*) die "scan-media 未知选项: $1" ;;
      *)
        [[ -z "$path" ]] || die "scan-media 多余参数: $1"
        path="$1"; shift
        ;;
    esac
  done
  ensure_device
  if [[ "$volume" == "1" ]]; then
    adb_shell content call --uri content://media --method scan_volume --arg external_primary 2>&1 | tr -d '\r'
    return 0
  fi
  [[ -n "$path" ]] || path="/sdcard/Download/Volumen/Video/sample.mp4"
  scan_media_path "$path"
}

cmd_open_library() {
  ensure_device
  start_app
  if ! do_wait_any 30 "下载" "媒体库"; then
    print_hint "$WAIT_FILE"
    die "应用主界面未出现（等待“下载/媒体库”超时）"
  fi
  log "点击底部导航“媒体库”…"
  do_tap "媒体库" --wait 10 --nth 1 || die "无法点击“媒体库”"
  if ! do_wait_any 30 "本地媒体" "媒体库为空"; then
    print_hint "$WAIT_FILE"
    die "媒体库页面未就绪（等待“本地媒体/媒体库为空”超时）"
  fi
  local file=""
  file=$(fresh_dump)
  if target_lookup "$file" "授权并扫描" --enabled; then
    die "缺少媒体读取权限。请先执行: $(basename "$0") grant"
  fi
  if target_lookup "$file" "前往设置授权" --enabled; then
    die "媒体权限被永久拒绝，请在系统设置中为 $PACKAGE 开启权限，或卸载重装。"
  fi
  log "已进入媒体库"
}

cmd_open_sample() {
  local name="sample.mp4"
  local name_set=0
  local keep=0
  local timeout=30
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --name)
        [[ $# -ge 2 ]] || die "--name 需要参数"
        name="$2"; name_set=1; shift 2
        ;;
      --keep) keep=1; shift ;;
      --timeout)
        [[ $# -ge 2 ]] || die "--timeout 需要秒数"
        timeout="$2"; shift 2
        ;;
      -h|--help) usage; exit 0 ;;
      -*) die "open-sample 未知选项: $1" ;;
      *)
        [[ "$name_set" == "0" ]] || die "open-sample 多余参数: $1"
        name="$1"; name_set=1; shift
        ;;
    esac
  done
  ensure_device
  if ! app_installed; then
    die "应用 $PACKAGE 未安装。请先执行: $(basename "$0") install（默认 APK: app/build/outputs/apk/debug/app-debug.apk）"
  fi
  if [[ "$keep" != "1" ]]; then
    log "冷启动应用（force-stop 后重新打开）…"
    stop_app
    sleep 0.5
  fi
  start_app
  if ! do_wait_any 30 "下载" "媒体库"; then
    print_hint "$WAIT_FILE"
    die "应用主界面未出现（等待“下载/媒体库”超时）"
  fi
  log "进入媒体库…"
  do_tap "媒体库" --wait 10 --nth 1 || die "无法点击“媒体库”"
  if ! do_wait_any 30 "本地媒体" "媒体库为空"; then
    print_hint "$WAIT_FILE"
    die "媒体库页面未就绪（等待“本地媒体/媒体库为空”超时）"
  fi
  local file=""
  file=$(fresh_dump)
  if target_lookup "$file" "授权并扫描" --enabled; then
    die "缺少媒体读取权限。请先执行: $(basename "$0") grant"
  fi
  if target_lookup "$file" "前往设置授权" --enabled; then
    die "媒体权限被永久拒绝，请在系统设置中为 $PACKAGE 开启权限，或卸载重装。"
  fi
  if target_lookup "$file" "扫描" --enabled; then
    log "点击“扫描”刷新本地媒体…"
    adb_shell input tap "$T_X" "$T_Y" >/dev/null
    sleep 1.0
  fi
  log "等待并打开媒体项 $name …"
  if ! do_tap "$name" --wait 8 --scroll both --scroll-max 6 --nth 1; then
    die "未找到媒体项 $name。请确认已执行 push-sample 并授予媒体权限；可先运行: $(basename "$0") push-sample"
  fi
  log "等待媒体详情面板（“剪辑/裁剪”）…"
  if ! do_wait_any 20 "剪辑" "裁剪"; then
    print_hint "$WAIT_FILE"
    die "媒体详情面板未出现（未找到“剪辑/裁剪”）。请检查 $name 是否为视频/动图，或查看 $(basename "$0") summary --fresh"
  fi
  local open_action="$WAIT_MATCH"
  log "点击“$open_action”进入剪辑器…"
  do_tap "$open_action" --wait 5 --scroll down --nth 1 || die "无法点击“$open_action”"
  log "等待剪辑器就绪…"
  # “剪辑”也是详情页动作文案，刚点击后可能仍在过渡；用只在剪辑器出现的
  # “导出”/“画布”判断就绪，避免误判。
  if ! do_wait_any "$timeout" "导出" "画布"; then
    print_hint "$WAIT_FILE"
    die "剪辑器未就绪（等待“导出/画布”超时）。可能加载失败或 UI 标签已变化，请查看 $(basename "$0") summary --fresh"
  fi
  ensure_artifact_dir
  local shot="$ARTIFACT_DIR/open-sample.png"
  "$ADB_BIN" -s "$SERIAL" exec-out screencap -p > "$shot" 2>/dev/null || true
  log "已进入剪辑器；UI XML: $WAIT_FILE；截图: $shot"
  printf 'OPEN_SAMPLE_OK\tname=%s\tfocus=%s\txml=%s\tscreenshot=%s\n' \
    "$name" "$(current_focus)" "$WAIT_FILE" "$shot"
}

cmd_rotate() {
  [[ $# -eq 1 ]] || die "用法: ui.sh rotate <portrait|landscape|auto>"
  local mode="$1"
  ensure_device
  case "$mode" in
    portrait)
      adb_shell wm user-rotation lock 0 >/dev/null
      ;;
    landscape)
      adb_shell wm user-rotation lock 1 >/dev/null
      ;;
    auto)
      adb_shell wm user-rotation free >/dev/null
      ;;
    *)
      die "用法: ui.sh rotate <portrait|landscape|auto>"
      ;;
  esac
  sleep 1.0
  log "旋转已设置: $mode；当前显示尺寸: $(display_size | tr ' ' 'x')"
}

cmd_animations() {
  [[ $# -eq 1 ]] || die "用法: ui.sh animations <on|off>"
  local mode="$1"
  local value=""
  case "$mode" in
    on) value=1 ;;
    off) value=0 ;;
    *) die "用法: ui.sh animations <on|off>" ;;
  esac
  ensure_device
  adb_shell settings put global window_animation_scale "$value" >/dev/null
  adb_shell settings put global transition_animation_scale "$value" >/dev/null
  adb_shell settings put global animator_duration_scale "$value" >/dev/null
  log "系统动画已${mode}（window/transition/animator=$value）"
}

# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------

main() {
  while [[ $# -gt 0 ]]; do
    case "$1" in
      -s|--serial)
        [[ $# -ge 2 ]] || die "-s/--serial 需要参数"
        SERIAL="$2"; shift 2
        ;;
      --package)
        [[ $# -ge 2 ]] || die "--package 需要参数"
        PACKAGE="$2"; shift 2
        ;;
      --activity)
        [[ $# -ge 2 ]] || die "--activity 需要参数"
        ACTIVITY="$2"; shift 2
        ;;
      --out-dir)
        [[ $# -ge 2 ]] || die "--out-dir 需要参数"
        ARTIFACT_DIR="$2"; shift 2
        ;;
      -h|--help)
        usage; exit 0
        ;;
      --)
        shift; break
        ;;
      -*)
        die "未知全局选项: $1（全局选项必须写在命令之前；子命令选项请写在子命令之后）"
        ;;
      *)
        break
        ;;
    esac
  done
  local command="${1:-}"
  if [[ -z "$command" ]]; then
    usage
    exit 1
  fi
  shift
  if [[ "$command" == "help" ]]; then
    usage
    exit 0
  fi
  if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
    usage
    exit 0
  fi
  resolve_adb
  ensure_python
  case "$command" in
    info) cmd_info "$@" ;;
    dump) cmd_dump "$@" ;;
    summary) cmd_summary "$@" ;;
    find) cmd_find "$@" ;;
    labels) cmd_labels "$@" ;;
    screenshot) cmd_screenshot "$@" ;;
    current) cmd_current "$@" ;;
    logcat) cmd_logcat "$@" ;;
    tap) cmd_tap "$@" ;;
    tap-desc) cmd_tap_desc "$@" ;;
    tap-text) cmd_tap_text "$@" ;;
    tap-xy) cmd_tap_xy "$@" ;;
    longpress) cmd_longpress "$@" ;;
    drag) cmd_drag "$@" ;;
    swipe) cmd_swipe "$@" ;;
    scroll) cmd_scroll "$@" ;;
    text) cmd_text "$@" ;;
    key) cmd_key "$@" ;;
    wait-text) cmd_wait_text "$@" ;;
    wait-any) cmd_wait_any "$@" ;;
    wait-focus) cmd_wait_focus "$@" ;;
    start) cmd_start "$@" ;;
    stop) cmd_stop "$@" ;;
    restart) cmd_restart "$@" ;;
    install) cmd_install "$@" ;;
    grant) cmd_grant "$@" ;;
    push-sample) cmd_push_sample "$@" ;;
    scan-media) cmd_scan_media "$@" ;;
    open-library) cmd_open_library "$@" ;;
    open-sample) cmd_open_sample "$@" ;;
    rotate) cmd_rotate "$@" ;;
    animations) cmd_animations "$@" ;;
    *)
      die "未知命令: $command。运行 '$(basename "$0") help' 查看用法。"
      ;;
  esac
}

main "$@"
