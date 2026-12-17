"""Structured bridge between Kotlin and yt-dlp's Python API.

The engine archive is selected afresh for every call because Python's
sys.modules cache takes precedence over sys.path after a runtime update.
"""

import importlib
import json
import math
import os
import subprocess
import sys

_ACTIVE_ARCHIVE = None


def _emit(event):
    try:
        from com.volumen.ytdlp import YtDlpEventBridge
        YtDlpEventBridge.emit(json.dumps(event, ensure_ascii=False))
    except Exception:
        pass


def _cancelled(token):
    try:
        from com.volumen.ytdlp import YtDlpCancellation
        return YtDlpCancellation.isCancelled(token)
    except Exception:
        return False


def _activate(archive_path):
    global _ACTIVE_ARCHIVE
    archive_path = os.path.abspath(archive_path)
    if not os.path.isfile(archive_path):
        raise RuntimeError("The selected yt-dlp runtime does not exist")
    for name in list(sys.modules):
        if name == "yt_dlp" or name.startswith("yt_dlp.") or name == "yt_dlp_ejs" or name.startswith("yt_dlp_ejs."):
            del sys.modules[name]
    if _ACTIVE_ARCHIVE:
        while _ACTIVE_ARCHIVE in sys.path:
            sys.path.remove(_ACTIVE_ARCHIVE)
    sys.path.insert(0, archive_path)
    _ACTIVE_ARCHIVE = archive_path
    importlib.invalidate_caches()

    import yt_dlp
    if not os.path.abspath(yt_dlp.__file__).startswith(archive_path + os.sep):
        raise RuntimeError("yt-dlp was not loaded from the selected runtime")
    return yt_dlp


def _runtime_options(options):
    runtime = {}
    if options.get("quickjs_path"):
        runtime["quickjs"] = {"path": options["quickjs_path"]}
    result = {
        "quiet": True,
        "no_color": True,
        "noplaylist": True,
        "cachedir": False,
        "warn_when_outdated": False,
        "socket_timeout": 20,
        "retries": 3,
        "fragment_retries": 5,
        "extractor_retries": 2,
        "concurrent_fragment_downloads": 3,
        "http_chunk_size": 10 * 1024 * 1024,
        "remote_components": {},
    }
    if runtime:
        result["js_runtimes"] = runtime
    if options.get("ffmpeg_path"):
        result["ffmpeg_location"] = options["ffmpeg_path"]
    return result


class _Logger:
    def __init__(self, task_id):
        self.task_id = task_id

    def debug(self, message):
        self._log("debug", message)

    def info(self, message):
        self._log("info", message)

    def warning(self, message):
        self._log("warning", message)

    def error(self, message):
        self._log("error", message)

    def _log(self, level, message):
        if level == "debug":
            return
        _emit({"type": "log", "task_id": self.task_id, "level": level, "message": str(message)[:4000]})


def _number(value):
    if isinstance(value, (int, float)) and math.isfinite(value):
        return value
    return None


def _text(value):
    return value if isinstance(value, str) else None


def _media_info(info):
    formats = []
    for item in info.get("formats") or []:
        if item.get("vcodec") == "none" and item.get("acodec") == "none":
            continue
        formats.append({
            "format_id": str(item.get("format_id", "")),
            "extension": str(item.get("ext", "")),
            "width": _number(item.get("width")),
            "height": _number(item.get("height")),
            "fps": _number(item.get("fps")),
            "video_codec": _text(item.get("vcodec")),
            "audio_codec": _text(item.get("acodec")),
            "size_bytes": _number(item.get("filesize") or item.get("filesize_approx")),
            "bitrate": _number(item.get("tbr")),
            "note": _text(item.get("format_note")),
            "protocol": _text(item.get("protocol")),
        })
    return {
        "id": str(info.get("id", "")),
        "title": str(info.get("title") or "Untitled media"),
        "webpage_url": str(info.get("webpage_url") or info.get("original_url") or ""),
        "extractor": _text(info.get("extractor")),
        "uploader": _text(info.get("uploader") or info.get("channel")),
        "thumbnail": _text(info.get("thumbnail")),
        "duration": _number(info.get("duration")),
        "is_live": bool(info.get("is_live")),
        "formats": formats,
    }


def inspect(options_json):
    options = json.loads(options_json)
    yt_dlp = _activate(options["archive_path"])
    task_id = "inspect"
    opts = _runtime_options(options)
    opts.update({
        "skip_download": True,
        "extract_flat": False,
        "playlistend": 1,
        "logger": _Logger(task_id),
    })
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(options["url"], download=False)
        return json.dumps(_media_info(info), ensure_ascii=False)
    except Exception as error:
        _emit({"type": "log", "task_id": task_id, "level": "error", "message": str(error)[:4000]})
        raise


def _progress_hook(task_id, token):
    def hook(data):
        if _cancelled(token):
            raise RuntimeError("__VOLUMEN_CANCELLED__")
        status = data.get("status")
        if status == "finished":
            _emit({
                "type": "finished",
                "task_id": task_id,
                "downloaded_bytes": int(_number(data.get("downloaded_bytes")) or 0),
            })
            return
        if status != "downloading":
            return
        total = _number(data.get("total_bytes")) or _number(data.get("total_bytes_estimate"))
        _emit({
            "type": "progress",
            "task_id": task_id,
            "downloaded_bytes": int(_number(data.get("downloaded_bytes")) or 0),
            "total_bytes": int(total) if total is not None else None,
            "speed": _number(data.get("speed")),
            "eta": _number(data.get("eta")),
            "fragment_index": _number(data.get("fragment_index")),
            "fragment_count": _number(data.get("fragment_count")),
        })
    return hook


def download(options_json, token):
    options = json.loads(options_json)
    if _cancelled(token):
        raise RuntimeError("__VOLUMEN_CANCELLED__")
    yt_dlp = _activate(options["archive_path"])
    task_id = options["task_id"]
    output_directory = os.path.abspath(options["output_directory"])
    os.makedirs(output_directory, exist_ok=True)
    opts = _runtime_options(options)
    opts.update({
        "format": options["format_selector"],
        "outtmpl": os.path.join(output_directory, "%(title).150B [%(id)s].%(ext)s"),
        "paths": {"home": output_directory, "temp": output_directory},
        "continuedl": True,
        "nopart": False,
        "overwrites": False,
        "windowsfilenames": True,
        "logger": _Logger(task_id),
        "progress_hooks": [_progress_hook(task_id, token)],
    })
    if options.get("merge_output_format"):
        opts["merge_output_format"] = options["merge_output_format"]
    postprocessors = []
    if options.get("extract_audio_m4a"):
        postprocessors.append({
            "key": "FFmpegExtractAudio",
            "preferredcodec": "m4a",
            "preferredquality": "0",
        })
    elif options.get("ffmpeg_path"):
        postprocessors.append({"key": "FFmpegMetadata"})
    if postprocessors:
        opts["postprocessors"] = postprocessors
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(options["url"], download=True)
        requested = info.get("requested_downloads") or []
        file_path = None
        if requested:
            file_path = requested[0].get("filepath") or requested[0].get("_filename")
        file_path = file_path or info.get("_filename")
        if not file_path or not os.path.isfile(file_path):
            raise RuntimeError("yt-dlp did not produce a media file")
        return json.dumps({
            "file_path": os.path.abspath(file_path),
            "runtime_version": yt_dlp.version.__version__,
        }, ensure_ascii=False)
    except Exception as error:
        if _cancelled(token) or "__VOLUMEN_CANCELLED__" in str(error):
            raise RuntimeError("__VOLUMEN_CANCELLED__") from None
        _emit({"type": "log", "task_id": task_id, "level": "error", "message": str(error)[:4000]})
        raise


def probe(options_json):
    options = json.loads(options_json)
    yt_dlp = _activate(options["archive_path"])
    version = yt_dlp.version.__version__
    if version != options["expected_version"]:
        raise RuntimeError("Runtime version does not match the expected release")
    import yt_dlp_ejs
    quickjs_path = options.get("quickjs_path")
    ffmpeg_path = options.get("ffmpeg_path")
    quickjs_available = False
    ffmpeg_available = False
    if quickjs_path and os.path.isfile(quickjs_path) and os.access(quickjs_path, os.X_OK):
        result = subprocess.run(
            [quickjs_path, "-e", "1 + 1"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            timeout=10, check=False,
        )
        quickjs_available = result.returncode == 0
    if ffmpeg_path and os.path.isfile(ffmpeg_path) and os.access(ffmpeg_path, os.X_OK):
        result = subprocess.run(
            [ffmpeg_path, "-version"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            timeout=10, check=False,
        )
        ffmpeg_available = result.returncode == 0
    return json.dumps({
        "version": version,
        "ejs_version": getattr(yt_dlp_ejs, "version", None),
        "quickjs_available": quickjs_available,
        "ffmpeg_available": ffmpeg_available,
    }, ensure_ascii=False)
