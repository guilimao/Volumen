"""Structured bridge between Kotlin and yt-dlp's Python API.

The engine archive is selected afresh for every call because Python's
sys.modules cache takes precedence over sys.path after a runtime update.
"""

import importlib
import concurrent.futures
from contextlib import contextmanager
import json
import logging
import math
import os
import re
import subprocess
import sys
import threading
from urllib.parse import urlparse

_ACTIVE_ARCHIVE = None
_ACTIVE_GALLERY_DL_PATH = None
_ACTIVATION_LOCK = threading.RLock()


class _ReadWriteLock:
    """Reader/writer lock: yt-dlp operations run concurrently, runtime switches are exclusive."""

    def __init__(self):
        self._condition = threading.Condition(threading.Lock())
        self._readers = 0
        self._writer = False
        self._waiting_writers = 0

    @contextmanager
    def read_lock(self):
        with self._condition:
            while self._writer or self._waiting_writers > 0:
                self._condition.wait()
            self._readers += 1
        try:
            yield
        finally:
            with self._condition:
                self._readers -= 1
                if self._readers == 0:
                    self._condition.notify_all()

    @contextmanager
    def write_lock(self):
        with self._condition:
            self._waiting_writers += 1
            try:
                while self._writer or self._readers > 0:
                    self._condition.wait()
                self._writer = True
            finally:
                self._waiting_writers -= 1
        try:
            yield
        finally:
            with self._condition:
                self._writer = False
                self._condition.notify_all()

    def downgrade_write_to_read(self):
        """Called while holding write_lock: keeps a read slot when the writer releases."""
        with self._condition:
            if not self._writer:
                raise RuntimeError("downgrade requires the write lock")
            self._readers += 1

    def release_downgraded_read(self):
        with self._condition:
            self._readers -= 1
            if self._readers == 0:
                self._condition.notify_all()


_YTDLP_LOCK = _ReadWriteLock()
_GALLERY_LOCK = threading.RLock()


def _serialized_gallery(function):
    def wrapped(*args, **kwargs):
        with _GALLERY_LOCK:
            return function(*args, **kwargs)
    return wrapped
IMAGE_EXTENSIONS = {"jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "bmp"}
AUDIO_EXTENSIONS = {"m4a", "mp3", "aac", "opus", "ogg", "flac", "wav", "mka"}


def _emit(event):
    try:
        from dev.volumen.ytdlp import YtDlpEventBridge
        YtDlpEventBridge.emit(json.dumps(event, ensure_ascii=False))
    except Exception:
        pass


def _cancelled(token):
    try:
        from dev.volumen.ytdlp import YtDlpCancellation
        return YtDlpCancellation.isCancelled(token)
    except Exception:
        return False


def _check_cancelled(token):
    if token and _cancelled(token):
        raise RuntimeError("__VOLUMEN_CANCELLED__")


class _LogCapture(logging.Handler):
    def __init__(self):
        logging.Handler.__init__(self, level=logging.WARNING)
        self.messages = []

    def emit(self, record):
        try:
            message = record.getMessage()
        except Exception:
            message = str(record.msg)
        if message:
            self.messages.append(message)


def _activate(archive_path):
    global _ACTIVE_ARCHIVE
    archive_path = os.path.abspath(archive_path)
    with _ACTIVATION_LOCK:
        if archive_path == _ACTIVE_ARCHIVE and "yt_dlp" in sys.modules:
            return sys.modules["yt_dlp"]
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


@contextmanager
def _ytdlp_runtime(archive_path):
    """Holds a shared yt-dlp lock, switching archives under an exclusive lock when needed."""
    target = os.path.abspath(archive_path)
    with _YTDLP_LOCK.read_lock():
        if _ACTIVE_ARCHIVE == target and "yt_dlp" in sys.modules:
            yield _activate(target)
            return
    with _YTDLP_LOCK.write_lock():
        module = _activate(target)
        # Downgrade atomically so concurrent operations can proceed while the selected runtime
        # cannot be switched until this operation finishes.
        _YTDLP_LOCK.downgrade_write_to_read()
    try:
        yield module if _ACTIVE_ARCHIVE != target else _activate(target)
    finally:
        _YTDLP_LOCK.release_downgraded_read()


def _activate_gallery_dl(runtime_path):
    global _ACTIVE_GALLERY_DL_PATH
    runtime_path = os.path.abspath(runtime_path) if runtime_path else None
    with _ACTIVATION_LOCK:
        if runtime_path == _ACTIVE_GALLERY_DL_PATH and "gallery_dl" in sys.modules:
            return sys.modules["gallery_dl"]
        if runtime_path and not os.path.isdir(runtime_path):
            raise RuntimeError("The selected gallery-dl runtime does not exist")
        for name in list(sys.modules):
            if name == "gallery_dl" or name.startswith("gallery_dl."):
                del sys.modules[name]
        if _ACTIVE_GALLERY_DL_PATH:
            while _ACTIVE_GALLERY_DL_PATH in sys.path:
                sys.path.remove(_ACTIVE_GALLERY_DL_PATH)
        if runtime_path:
            sys.path.insert(0, runtime_path)
        _ACTIVE_GALLERY_DL_PATH = runtime_path
        importlib.invalidate_caches()

        import gallery_dl
        if runtime_path and not os.path.abspath(gallery_dl.__file__).startswith(runtime_path + os.sep):
            raise RuntimeError("gallery-dl was not loaded from the selected runtime")
        return gallery_dl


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
        "http_chunk_size": 1024 * 1024,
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

def _int(value):
    number = _number(value)
    return int(number) if number is not None else None


def _text(value):
    return value if isinstance(value, str) else None


def _media_url(item):
    for key in ("url", "manifest_url"):
        value = item.get(key)
        if isinstance(value, str) and value.strip():
            return value
    return None


def _format_available(item):
    protocol = _text(item.get("protocol"))
    return (
        _media_url(item) is not None
        and not bool(item.get("has_drm"))
        and (protocol or "").strip().lower() not in ("mhtml", "embedded")
    )


def _format_resolution(item, width, height):
    resolution = _text(item.get("resolution"))
    if resolution and resolution.strip().lower() not in ("none", "unknown"):
        return resolution
    if width is not None and height is not None:
        return f"{width}x{height}"
    if height is not None:
        return f"{height}p"
    return None


def _media_format(item, fallback_id):
    width = _int(item.get("width"))
    height = _int(item.get("height"))
    return {
        "format_id": str(item.get("format_id") or fallback_id),
        "extension": str(item.get("ext") or "").lower(),
        "resolution": _format_resolution(item, width, height),
        "width": width,
        "height": height,
        "fps": _number(item.get("fps")),
        "video_codec": _text(item.get("vcodec")),
        "audio_codec": _text(item.get("acodec")),
        "size_bytes": _int(item.get("filesize") or item.get("filesize_approx")),
        "bitrate": _number(item.get("tbr")),
        "note": _text(item.get("format_note")),
        "protocol": _text(item.get("protocol")),
        "available": _format_available(item),
    }


def _has_codec(format_info, key):
    value = format_info.get(key)
    return isinstance(value, str) and bool(value.strip()) and value.strip().lower() != "none"


def _infer_missing_codecs(item):
    if _has_codec(item, "vcodec") or _has_codec(item, "acodec"):
        return item
    inferred = dict(item)
    extension = str(inferred.get("ext") or "").lower()
    video_none = str(inferred.get("vcodec") or "").lower() == "none"
    audio_none = str(inferred.get("acodec") or "").lower() == "none"
    if video_none and audio_none:
        if extension in AUDIO_EXTENSIONS:
            inferred["acodec"] = "unknown"
        elif extension not in IMAGE_EXTENSIONS:
            inferred["vcodec"] = "unknown"
    elif video_none:
        inferred["acodec"] = "unknown"
    elif audio_none:
        inferred["vcodec"] = "unknown"
    elif extension in AUDIO_EXTENSIONS:
        inferred["vcodec"] = "none"
        inferred["acodec"] = "unknown"
    elif extension not in IMAGE_EXTENSIONS:
        inferred["vcodec"] = "unknown"
        inferred["acodec"] = "none"
    return inferred


def _is_audio_only(format_info):
    return not _has_codec(format_info, "video_codec") and _has_codec(format_info, "audio_codec")


def _has_media_result(info):
    return bool(info.get("formats") or info.get("direct_url") or info.get("items"))


def _needs_gallery_discovery(info):
    if info.get("kind") in ("IMAGE", "GIF"):
        return True
    formats = info.get("formats") or []
    if not formats:
        return True
    video_formats = [item for item in formats if not _is_audio_only(item)]
    if not video_formats:
        return False
    # Separate audio streams mean the video is not actually silent.
    return not any(_has_codec(item, "audio_codec") for item in formats)


_URL_IN_ERROR = re.compile(r"https?://[^\s'\"<>]+", re.IGNORECASE)
_STATUS_PATTERNS = {
    code: re.compile(
        rf"(?:(?:http(?:\s+error)?|status(?:\s+code)?|error|failed|returned|responded)"
        rf"\s*(?:with|code|:|=|-)?\s*['\"(]?\s*{code}\b"
        rf"|(?:['\"(]\s*|\b){code}\s*[:=-]?\s*"
        rf"(?:forbidden|unauthorized|not found|too many requests|client error|access denied|rate limit))"
    )
    for code in ("401", "403", "404", "429")
}
_GEO_PATTERN = re.compile(
    r"(?:geo[- ]?(?:restricted|blocked|location|targeted)|"
    r"(?:not |un)?available (?:in|from) your (?:country|region|location)|"
    r"(?:blocked|restricted) (?:in|from) your (?:country|region|location)|"
    r"region[- ]?(?:locked|restricted|blocked)|country[- ]?(?:blocked|restricted)|"
    r"地区)"
)
_DRM_PATTERN = re.compile(r"\bdrm\b|protected content|digital rights management")
_LOGIN_PATTERN = re.compile(r"login required|\bsign[ -]?in\b|private video|members-only|需要登录")


def _classify_error(error):
    # Strip URLs first so path segments such as /403 or /geocities do not
    # get mistaken for HTTP status codes or geo restrictions.
    text = _URL_IN_ERROR.sub(" ", str(error).lower())
    if any(value in text for value in ("no downloadable media", "no images found", "no gallery-dl extractor", "no extractor")):
        return "NO_MEDIA", "链接中没有可下载的视频、音频或图片"
    if "unsupported url" in text or "no suitable extractor" in text:
        return "UNSUPPORTED_URL", "暂不支持这个链接，请检查地址或更换平台"
    if "is live" in text or "live stream" in text or "直播" in text:
        return "LIVE_UNSUPPORTED", "暂不支持下载直播流"
    if _DRM_PATTERN.search(text):
        return "DRM_UNSUPPORTED", "该内容受 DRM 保护，无法下载"
    if _LOGIN_PATTERN.search(text):
        return "LOGIN_REQUIRED", "该内容需要登录或会员权限，当前无法访问"
    if _STATUS_PATTERNS["429"].search(text) or any(
        value in text for value in ("too many requests", "rate limit", "ratelimit", "throttl")
    ):
        return "RATE_LIMITED", "请求过于频繁，请稍后再试"
    if _STATUS_PATTERNS["401"].search(text) or _STATUS_PATTERNS["403"].search(text) or any(
        value in text for value in ("forbidden", "access denied", "unauthorized")
    ):
        return "ACCESS_DENIED", "平台拒绝了访问，可能是链接失效或权限不足"
    if _STATUS_PATTERNS["404"].search(text) or "not found" in text:
        return "NOT_FOUND", "没有找到对应内容，链接可能已删除"
    if _GEO_PATTERN.search(text):
        return "GEO_RESTRICTED", "该内容受地区限制，当前网络无法访问"
    if any(value in text for value in ("timed out", "timeout", "超时")):
        return "TIMEOUT", "连接超时，请检查网络后重试"
    if any(value in text for value in ("failed to establish", "connection", "network", "name resolution", "unable to download webpage")):
        return "NETWORK", "网络连接失败，请检查网络后重试"
    return "EXTRACTION_FAILED", "解析失败，请稍后重试或更换链接"


def _raise_media_error(code, message, details):
    payload = json.dumps({"code": code, "message": message, "details": str(details)[:4000]}, ensure_ascii=False)
    raise RuntimeError("VOLUMEN_MEDIA_ERROR:" + payload)


def _media_info(info):
    extension = str(info.get("ext") or "").lower()
    formats = []
    for index, item in enumerate(info.get("formats") or [], 1):
        if not _format_available(item):
            continue
        format_info = _media_format(_infer_missing_codecs(item), f"format-{index}")
        formats.append(format_info)
    if not formats and _format_available(info):
        direct_info = _infer_missing_codecs(info)
        has_codec = _has_codec(direct_info, "vcodec") or _has_codec(direct_info, "acodec")
        if has_codec:
            formats.append(_media_format(direct_info, "direct"))

    images = []
    direct_url = _text(info.get("url")) if _format_available(info) else None
    if extension in IMAGE_EXTENSIONS and direct_url:
        images.insert(0, {
            "id": str(info.get("id") or "direct"),
            "url": direct_url,
            "extension": extension,
            "title": _text(info.get("title")),
            "thumbnail": _text(info.get("thumbnail")),
            "width": _int(info.get("width")),
            "height": _int(info.get("height")),
            "size_bytes": _int(info.get("filesize") or info.get("filesize_approx")),
        })
    if extension == "gif" and direct_url:
        kind = "GIF"
    elif extension in IMAGE_EXTENSIONS and direct_url:
        kind = "IMAGE"
    elif any(_has_codec(item, "video_codec") for item in formats):
        kind = "VIDEO"
    elif any(_has_codec(item, "audio_codec") for item in formats):
        kind = "AUDIO"
    else:
        kind = "VIDEO"
    return {
        "id": str(info.get("id", "")),
        "title": str(info.get("title") or "Untitled media"),
        "webpage_url": str(info.get("webpage_url") or info.get("original_url") or ""),
        "extractor": _text(info.get("extractor")),
        "uploader": _text(info.get("uploader") or info.get("channel")),
        "thumbnail": _text(info.get("thumbnail")),
        "duration": _number(info.get("duration")),
        "is_live": bool(info.get("is_live")),
        "kind": kind,
        "direct_url": direct_url if kind in ("IMAGE", "GIF") else None,
        "extension": extension or None,
        "engine": "yt-dlp",
        "items": images,
        "formats": formats,
    }


def inspect(options_json):
    options = json.loads(options_json)
    with _ytdlp_runtime(options["archive_path"]):
        return _inspect_locked(options)


def _inspect_locked(options):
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


def _merge_media_info(yt_info, gallery_info):
    merged = dict(yt_info)
    items = _dedupe_media_items(
        list(yt_info.get("items") or []) + list(gallery_info.get("items") or []),
    )
    merged["items"] = items
    merged["engine"] = "yt-dlp + gallery-dl"
    if not yt_info.get("formats") and yt_info.get("kind") not in ("IMAGE", "GIF"):
        merged["kind"] = gallery_info.get("kind", "IMAGE")
        merged["direct_url"] = gallery_info.get("direct_url")
        merged["extension"] = gallery_info.get("extension")
    return merged


def _dedupe_media_items(items):
    """Both engines can discover the same direct image/GIF; keep one stable item per URL."""
    result = []
    seen_urls = set()
    seen_ids = set()
    for item in items:
        url = item.get("url") if isinstance(item.get("url"), str) else ""
        if url and url in seen_urls:
            continue
        item = dict(item)
        item_id = str(item.get("id") or "")
        if item_id in seen_ids:
            suffix = 2
            candidate = f"{item_id}#{suffix}"
            while candidate in seen_ids:
                suffix += 1
                candidate = f"{item_id}#{suffix}"
            item["id"] = candidate
            item_id = candidate
        if url:
            seen_urls.add(url)
        seen_ids.add(item_id)
        result.append(item)
    return result


def inspect_media(options_json):
    options = json.loads(options_json)
    gallery_dl_path = options.get("gallery_dl_path")
    yt_error = None
    yt_info = None
    yt_payload = None
    gallery_error = None
    gallery_info = None
    executor = concurrent.futures.ThreadPoolExecutor(max_workers=2)
    try:
        yt_future = executor.submit(inspect, options_json)
        gallery_future = executor.submit(_gallery_info, options["url"], gallery_dl_path)
        try:
            yt_payload = yt_future.result()
            yt_info = json.loads(yt_payload)
            if not _has_media_result(yt_info):
                yt_error = "no downloadable media"
        except Exception as error:
            yt_error = str(error)
            _emit({"type": "log", "task_id": "inspect", "level": "warning", "message": f"yt-dlp: {yt_error}"[:4000]})
        # When yt-dlp already returned complete media there is no reason to
        # block on gallery-dl. The gallery request is still submitted eagerly
        # so slow yt-dlp extractions overlap with it.
        if yt_info is not None and _has_media_result(yt_info) and not _needs_gallery_discovery(yt_info):
            gallery_future.cancel()
            executor.shutdown(wait=False, cancel_futures=True)
            return yt_payload
        try:
            gallery_info = gallery_future.result()
        except Exception as error:
            gallery_error = error
        if gallery_error is not None:
            if yt_info is not None and _has_media_result(yt_info):
                return yt_payload
            yt_code, yt_message = _classify_error(yt_error)
            gallery_code, gallery_message = _classify_error(gallery_error)
            if gallery_code != "EXTRACTION_FAILED" or yt_code == "EXTRACTION_FAILED":
                code, message = gallery_code, gallery_message
            else:
                code, message = yt_code, yt_message
            _raise_media_error(code, message, f"yt-dlp: {yt_error}; gallery-dl: {gallery_error}")
        gallery_items = [
            item for item in gallery_info.get("items") or []
            if item.get("extension") in IMAGE_EXTENSIONS
        ]
        if not gallery_items:
            if yt_info is not None and _has_media_result(yt_info):
                return yt_payload
            _raise_media_error("NO_MEDIA", "链接中没有可下载的视频、音频或图片", "gallery-dl returned no image items")
        gallery_info = dict(gallery_info)
        gallery_info["items"] = gallery_items
        first = gallery_items[0]
        gallery_info["kind"] = "GALLERY" if len(gallery_items) > 1 else ("GIF" if first["extension"] == "gif" else "IMAGE")
        gallery_info["direct_url"] = first["url"] if len(gallery_items) == 1 else None
        gallery_info["extension"] = first["extension"]
        if yt_info is not None and _has_media_result(yt_info):
            return json.dumps(_merge_media_info(yt_info, gallery_info), ensure_ascii=False)
        return json.dumps(gallery_info, ensure_ascii=False)
    finally:
        executor.shutdown(wait=False, cancel_futures=True)


@_serialized_gallery
def _gallery_discover(url, runtime_path, token=None, private=False):
    _check_cancelled(token)
    _activate_gallery_dl(runtime_path)
    from gallery_dl import config
    from gallery_dl.extractor.message import Message
    from gallery_dl.job import DataJob

    config.clear()
    config.set(("extractor",), "input", False)
    config.set(("extractor",), "postprocessors", [])
    config.set(("extractor",), "sleep-request", 0)
    config.set(("extractor",), "retries", 2)
    config.set(("extractor",), "timeout", 30)
    config.set(("extractor",), "proxy-env", False)
    config.set(("output",), "private", private)
    config.set(("output",), "mode", "null")

    extr = _find_gallery_extractor(url)
    if not extr:
        raise RuntimeError("no gallery-dl extractor")

    class DiscoverJob(DataJob):
        def __init__(self, extractor, parent=None, file=sys.stdout, ensure_ascii=True, resolve=False):
            DataJob.__init__(self, extractor, parent, file, ensure_ascii, resolve)
            self._cancel_token = token if token is not None else getattr(parent, "_cancel_token", None)

        def _check(self):
            _check_cancelled(self._cancel_token)

        def handle_url(self, url, kwdict):
            self._check()
            DataJob.handle_url(self, url, kwdict)

        def handle_directory(self, kwdict):
            self._check()
            DataJob.handle_directory(self, kwdict)

        def handle_queue(self, url, kwdict):
            self._check()
            DataJob.handle_queue(self, url, kwdict)

        def handle_queue_resolve(self, url, kwdict):
            self._check()
            DataJob.handle_queue_resolve(self, url, kwdict)

    job = DiscoverJob(extr, file=None, resolve=True)
    job.run()
    _check_cancelled(token)
    if job.exception is not None:
        raise job.exception
    items = []
    directory = {}
    for record in job.data:
        _check_cancelled(token)
        if record[0] == -1:
            payload = record[1]
            message = payload.get("message") if isinstance(payload, dict) else payload
            raise RuntimeError(str(message))
        if record[0] == Message.Directory:
            directory.update(record[1] or {})
        elif record[0] == Message.Url:
            items.append((record[1], dict(record[2] or {})))
    return items, directory, extr


def _extension_from_url(url):
    extension = os.path.splitext(urlparse(url).path)[1].lstrip(".").lower()
    return extension if extension in IMAGE_EXTENSIONS else "jpg"


def _find_gallery_extractor(url):
    from gallery_dl import extractor
    extr = extractor.find(url)
    if extr:
        return extr
    extr = extractor.find("generic:" + url)
    if extr:
        # gallery-dl's generic pattern does not retain explicit ports. Restore
        # the original URL so local development servers and non-default ports work.
        extr.url = url
        parsed = urlparse(url)
        extr.root = f"{parsed.scheme}://{parsed.netloc}"
        extr.path = parsed.path
    return extr


@_serialized_gallery
def _gallery_info(url, runtime_path):
    discovered, directory, extr = _gallery_discover(url, runtime_path, private=False)
    if not discovered:
        raise RuntimeError("no images found")
    items = []
    for index, (file_url, meta) in enumerate(discovered, 1):
        extension = str(meta.get("extension") or _extension_from_url(file_url)).lower()
        items.append({
            "id": str(meta.get("id") or index),
            "url": file_url,
            "extension": extension,
            "title": _text(meta.get("title") or meta.get("content") or meta.get("description") or meta.get("filename")),
            "thumbnail": _text(meta.get("thumbnail") or meta.get("preview_file_url")),
            "width": _int(meta.get("width") or meta.get("image_width")),
            "height": _int(meta.get("height") or meta.get("image_height")),
            "size_bytes": _int(meta.get("size") or meta.get("filesize")),
        })
    items = [item for item in items if item["extension"] in IMAGE_EXTENSIONS]
    if not items:
        raise RuntimeError("no images found")
    first = items[0]
    kind = "GALLERY" if len(items) > 1 else ("GIF" if first["extension"] == "gif" else "IMAGE")
    return {
        "id": first["id"],
        "title": _text(directory.get("title")) or first["title"] or "Image gallery",
        "webpage_url": url,
        "extractor": _text(extr.category),
        "uploader": _text(directory.get("uploader") or directory.get("username")),
        "thumbnail": first["thumbnail"],
        "duration": None,
        "is_live": False,
        "kind": kind,
        "direct_url": first["url"] if len(items) == 1 else None,
        "extension": first["extension"],
        "engine": "gallery-dl",
        "items": items,
        "formats": [],
    }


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


_PARALLEL_CANCELLED = "__VOLUMEN_CANCELLED__"
_PARALLEL_ABORT = "__VOLUMEN_PARALLEL_ABORT__"
# A cancellation token also represents a pause: DownloadService keeps the staging directory so
# the task can resume, and deletes it when the task is really cancelled. Keep yt-dlp's resumable
# .part/.ytdl artifacts on pause; merge temporaries are still removed.
_KEEP_RESUMABLE_ON_CANCEL = True


class _ParallelFallback(Exception):
    """The parallel path cannot be used; the serial yt-dlp downloader should take over."""

    def __init__(self, reason, quiet=False):
        Exception.__init__(self, reason)
        self.reason = reason
        self.quiet = quiet


class _ParallelAbort(RuntimeError):
    """Raised from a stream hook once its sibling stream has failed."""


def _is_cancelled_error(error, token=None):
    return (token is not None and _cancelled(token)) or _PARALLEL_CANCELLED in str(error)


def _selector_uses_merge(selector):
    """Return True when a format selector combines streams with a top-level '+' operator."""
    if not isinstance(selector, str):
        return False
    depth = 0
    for char in selector:
        if char == "[":
            depth += 1
        elif char == "]" and depth:
            depth -= 1
        elif char == "+" and depth == 0:
            return True
    return False


def _parallel_download_eligible(options):
    """Only merged video+audio selectors can overlap; every other path stays unchanged."""
    if not options.get("ffmpeg_path"):
        return False
    if options.get("extract_audio_m4a"):
        return False
    if options.get("engine") == "gallery-dl":
        return False
    if (options.get("media_kind") or "VIDEO") != "VIDEO":
        return False
    return _selector_uses_merge(options.get("format_selector"))


def _safe_stream_format_id(format_id):
    return isinstance(format_id, str) and bool(format_id) and not any(
        value in format_id for value in ("/", "\\", "\x00")
    )


def _stream_part_path(final_path, format_id, extension):
    """Mirror yt-dlp's requested-formats part naming: <base>.f<format_id>.<merged_ext>."""
    base, real_extension = os.path.splitext(final_path)
    if real_extension[1:].lower() == extension.lower():
        return f"{base}.f{format_id}{real_extension}"
    return f"{base}.f{format_id}.{extension}"


def _part_artifact_paths(part_path):
    directory, name = os.path.split(part_path)
    paths = {part_path, part_path + ".part", part_path + ".ytdl"}
    try:
        entries = os.listdir(directory)
    except OSError:
        entries = []
    for entry in entries:
        if entry == name or entry.startswith(name + "."):
            paths.add(os.path.join(directory, entry))
    return paths


def _merge_artifact_paths(final_path):
    base, extension = os.path.splitext(final_path)
    return {final_path, f"{base}.temp{extension}"}


def _cleanup_parallel_artifacts(part_paths, final_path=None, remove_parts=True, remove_final=False):
    """Delete temporary parallel files; returns the paths that were removed."""
    removed = []
    if remove_parts:
        for part_path in part_paths:
            for path in _part_artifact_paths(part_path):
                try:
                    os.remove(path)
                    removed.append(path)
                except OSError:
                    pass
    if final_path:
        for path in _merge_artifact_paths(final_path):
            if path == final_path and not remove_final:
                continue
            try:
                os.remove(path)
                removed.append(path)
            except OSError:
                pass
    return removed


def _cleanup_cancelled_parallel(part_paths, final_path=None, tracker=None):
    if not _KEEP_RESUMABLE_ON_CANCEL:
        _cleanup_parallel_artifacts(part_paths, final_path, remove_parts=True, remove_final=False)
        return
    # Keep yt-dlp's .part/.ytdl/fragment resume state and any completed stream part. A stream
    # that did not finish should not leave a direct-write target file behind, because resume
    # would otherwise treat that partial file as already downloaded.
    for index, part_path in enumerate(part_paths):
        if tracker is not None and tracker.finished(index):
            continue
        try:
            os.remove(part_path)
        except OSError:
            pass
    _cleanup_parallel_artifacts(part_paths, final_path, remove_parts=False, remove_final=False)


def _share_cookiejar(worker, source):
    """The extractor may have received cookies that the stream downloaders also need."""
    try:
        cookiejar = source.cookiejar
    except Exception:
        return
    try:
        worker.cookiejar = cookiejar
    except Exception:
        pass


def _ffmpeg_merger(yt_dlp, ydl):
    postprocessor = getattr(yt_dlp, "postprocessor", None)
    merger_class = getattr(postprocessor, "FFmpegMergerPP", None)
    if merger_class is None:
        from yt_dlp.postprocessor import FFmpegMergerPP as merger_class
    return merger_class(ydl)


def _existing_size(path):
    for candidate in (path, path + ".part"):
        try:
            if os.path.isfile(candidate):
                return os.path.getsize(candidate)
        except OSError:
            pass
    return 0


class _ParallelProgress:
    """Combines both stream progress hooks into a single monotonic task progress stream."""

    def __init__(self, task_id, token, formats, part_paths):
        self.task_id = task_id
        self.token = token
        self.part_paths = list(part_paths)
        self._lock = threading.Lock()
        self._abort = threading.Event()
        self._cancelled = False
        self._failure = None
        self._states = []
        for format_info, part_path in zip(formats, part_paths):
            total = _int(format_info.get("filesize") or format_info.get("filesize_approx"))
            downloaded = _existing_size(part_path)
            if total is not None and downloaded > total:
                total = downloaded
            self._states.append({
                "downloaded": downloaded,
                "total": total,
                "speed": None,
                "eta": None,
                "fragment_index": None,
                "fragment_count": None,
                "finished": False,
            })

    def hook(self, index):
        def callback(data):
            self._on_progress(index, data)
        return callback

    def _finished_size(self, index, data):
        for candidate in (data.get("filename"), self.part_paths[index]):
            if not isinstance(candidate, str) or not candidate:
                continue
            try:
                if os.path.isfile(candidate):
                    return os.path.getsize(candidate)
            except OSError:
                pass
        return None

    def _on_progress(self, index, data):
        if _cancelled(self.token) or self._cancelled:
            self.cancel()
            raise RuntimeError(_PARALLEL_CANCELLED)
        if self._abort.is_set():
            raise _ParallelAbort(_PARALLEL_ABORT)
        if not isinstance(data, dict):
            return
        status = data.get("status")
        if status not in ("downloading", "finished"):
            return
        with self._lock:
            state = self._states[index]
            if status == "finished":
                downloaded = _int(data.get("downloaded_bytes"))
                file_size = self._finished_size(index, data)
                if file_size is not None and (downloaded is None or file_size > downloaded):
                    downloaded = file_size
                if downloaded is None:
                    downloaded = state["downloaded"]
                state["downloaded"] = max(downloaded, 0)
                state["total"] = state["downloaded"]
                state["finished"] = True
                state["speed"] = 0.0
                state["eta"] = 0.0
            else:
                downloaded = _int(data.get("downloaded_bytes"))
                if downloaded is not None:
                    state["downloaded"] = max(downloaded, 0)
                total = _number(data.get("total_bytes"))
                if total is None:
                    total = _number(data.get("total_bytes_estimate"))
                if total is not None:
                    state["total"] = max(total, state["downloaded"])
                state["speed"] = _number(data.get("speed"))
                state["eta"] = _number(data.get("eta"))
                state["fragment_index"] = _int(data.get("fragment_index"))
                state["fragment_count"] = _int(data.get("fragment_count"))
            _emit(self._combined_locked())

    def _combined_locked(self):
        downloaded = sum(state["downloaded"] for state in self._states)
        totals = [state["total"] for state in self._states]
        if all(total is not None for total in totals):
            total = sum(totals)
            if total < downloaded:
                total = downloaded
        else:
            total = None
        active = [state for state in self._states if not state["finished"]]
        if active:
            speeds = [state["speed"] for state in active if state["speed"] is not None]
            speed = sum(speeds) if speeds else None
        else:
            speed = 0.0
        if total is not None and speed:
            eta = max(0.0, (total - downloaded) / speed)
        elif total is not None and not active:
            eta = 0.0
        else:
            eta = None
        if all(
            state["fragment_index"] is not None and state["fragment_count"] is not None
            for state in self._states
        ):
            fragment_index = sum(state["fragment_index"] for state in self._states)
            fragment_count = sum(state["fragment_count"] for state in self._states)
        else:
            fragment_index = None
            fragment_count = None
        return {
            "type": "progress",
            "task_id": self.task_id,
            "downloaded_bytes": int(downloaded),
            "total_bytes": int(total) if total is not None else None,
            "speed": _number(speed),
            "eta": int(round(eta)) if eta is not None else None,
            "fragment_index": fragment_index,
            "fragment_count": fragment_count,
        }

    def fail(self, error):
        with self._lock:
            if self._failure is None:
                self._failure = error
        self._abort.set()

    def finished(self, index):
        with self._lock:
            if not 0 <= index < len(self._states):
                return False
            return self._states[index]["finished"]

    def cancel(self):
        with self._lock:
            self._cancelled = True
        self._abort.set()

    @property
    def cancelled(self):
        with self._lock:
            return self._cancelled

    @property
    def aborted(self):
        return self._abort.is_set()

    @property
    def failure(self):
        with self._lock:
            return self._failure


def _run_parallel_streams(yt_dlp, options, opts, info, formats, part_paths, source_ydl, tracker, token):
    """Download each resolved format with its own YoutubeDL instance and share one progress tracker."""

    def run_stream(index, format_info):
        part_path = part_paths[index]
        if tracker.aborted:
            return ("aborted", None)
        try:
            _check_cancelled(token)
        except Exception as error:
            tracker.cancel()
            return ("cancelled", error)
        stream_info = dict(info)
        stream_info.pop("requested_formats", None)
        stream_info.pop("requested_downloads", None)
        stream_info.update(format_info)
        stream_info["filepath"] = part_path
        worker_opts = dict(opts)
        worker_opts.pop("format", None)
        worker_opts.pop("postprocessors", None)
        worker_opts["progress_hooks"] = [tracker.hook(index)]
        worker_opts["noprogress"] = True
        try:
            with yt_dlp.YoutubeDL(worker_opts) as worker:
                _share_cookiejar(worker, source_ydl)
                if _cancelled(token):
                    tracker.cancel()
                    return ("cancelled", None)
                if tracker.aborted:
                    return ("aborted", None)
                result = worker.dl(part_path, stream_info)
        except BaseException as error:
            if _is_cancelled_error(error, token):
                tracker.cancel()
                return ("cancelled", error)
            if isinstance(error, _ParallelAbort) or tracker.aborted:
                return ("aborted", error)
            tracker.fail(error)
            return ("failed", error)
        if _cancelled(token) or tracker.cancelled:
            return ("cancelled", None)
        success = bool(result[0]) if isinstance(result, tuple) and result else bool(result)
        if not success:
            error = RuntimeError(f"yt-dlp did not finish format {format_info.get('format_id')}")
            tracker.fail(error)
            return ("failed", error)
        if not os.path.isfile(part_path):
            error = RuntimeError(f"format {format_info.get('format_id')} produced no media file")
            tracker.fail(error)
            return ("failed", error)
        return ("ok", part_path)

    executor = concurrent.futures.ThreadPoolExecutor(max_workers=max(1, len(formats)))
    try:
        futures = [
            executor.submit(run_stream, index, format_info)
            for index, format_info in enumerate(formats)
        ]
        results = []
        for future in futures:
            try:
                results.append(future.result())
            except BaseException as error:
                tracker.fail(error)
                results.append(("failed", error))
        return results
    finally:
        executor.shutdown(wait=True)


def _parallel_merge_info(info, formats, part_paths, final_path, merged_extension, merger):
    merge_info = dict(info)
    merge_info.pop("requested_downloads", None)
    requested_formats = []
    for format_info, part_path in zip(formats, part_paths):
        copied = dict(format_info)
        copied["filepath"] = part_path
        requested_formats.append(copied)
    merge_info["requested_formats"] = requested_formats
    merge_info["__files_to_merge"] = list(part_paths)
    merge_info["filepath"] = final_path
    merge_info["_filename"] = final_path
    merge_info["ext"] = merged_extension
    merge_info["__finaldir"] = os.path.dirname(final_path)
    merge_info["__real_download"] = True
    merge_info["__postprocessors"] = [merger]
    return merge_info


def _download_parallel(yt_dlp, options, opts, token):
    """Download a merged selector's streams concurrently and hand them to yt-dlp's merger.

    Returns the same JSON payload as the serial path. Any recoverable problem raises
    _ParallelFallback after cleaning the temporary parallel files so the caller can run the
    unchanged serial downloader. Cancellation raises RuntimeError("__VOLUMEN_CANCELLED__").
    """

    task_id = options["task_id"]
    part_paths = []
    final_path = None
    downloads_started = False
    tracker = None
    try:
        extract_opts = dict(opts)
        extract_opts.pop("progress_hooks", None)
        with yt_dlp.YoutubeDL(extract_opts) as ydl:
            try:
                info = ydl.extract_info(options["url"], download=False)
            except Exception as error:
                if _is_cancelled_error(error, token):
                    raise RuntimeError(_PARALLEL_CANCELLED) from None
                raise _ParallelFallback(f"extraction failed: {error}", quiet=True) from error
            if _cancelled(token):
                raise RuntimeError(_PARALLEL_CANCELLED)
            if not isinstance(info, dict):
                raise _ParallelFallback("extractor returned no media info", quiet=True)
            requested_formats = info.get("requested_formats") or []
            if len(requested_formats) < 2:
                raise _ParallelFallback("selector resolved to a single format", quiet=True)
            for format_info in requested_formats:
                if (
                    not isinstance(format_info, dict)
                    or not _safe_stream_format_id(format_info.get("format_id"))
                    or not isinstance(format_info.get("url"), str)
                    or not format_info.get("url")
                ):
                    raise _ParallelFallback("resolved formats are incomplete", quiet=True)
            try:
                final_path = ydl.prepare_filename(info)
            except Exception as error:
                raise _ParallelFallback(f"could not resolve output filename: {error}", quiet=True) from error
            if not isinstance(final_path, str) or not final_path:
                raise _ParallelFallback("could not resolve output filename", quiet=True)
            final_path = os.path.abspath(final_path)
            merged_extension = str(info.get("ext") or "")
            if not merged_extension:
                raise _ParallelFallback("merged output extension is unknown", quiet=True)
            if os.path.exists(final_path):
                raise _ParallelFallback("final file already exists", quiet=True)
            part_paths = [
                _stream_part_path(final_path, format_info["format_id"], merged_extension)
                for format_info in requested_formats
            ]
            if len(set(part_paths)) != len(part_paths):
                raise _ParallelFallback("resolved formats share an output filename", quiet=True)
            try:
                merger = _ffmpeg_merger(yt_dlp, ydl)
            except Exception as error:
                raise _ParallelFallback(f"ffmpeg merger is unavailable: {error}", quiet=True) from error
            if not getattr(merger, "available", True):
                raise _ParallelFallback("ffmpeg is not available for merging", quiet=True)
            if not callable(getattr(ydl, "post_process", None)):
                raise _ParallelFallback("yt-dlp post-processing is unavailable", quiet=True)
            tracker = _ParallelProgress(task_id, token, requested_formats, part_paths)
            downloads_started = True
            results = _run_parallel_streams(
                yt_dlp, options, opts, info, requested_formats, part_paths, ydl, tracker, token,
            )
            if _cancelled(token) or tracker.cancelled or any(result[0] == "cancelled" for result in results):
                _cleanup_cancelled_parallel(part_paths, final_path, tracker)
                raise RuntimeError(_PARALLEL_CANCELLED)
            failed = [result for result in results if result[0] in ("failed", "aborted")]
            if failed:
                error = tracker.failure
                if error is None:
                    error = (
                        failed[0][1]
                        if failed[0][1] is not None
                        else RuntimeError("parallel download failed")
                    )
                raise _ParallelFallback(f"parallel download failed: {error}", quiet=False)
            for index, part_path in enumerate(part_paths):
                try:
                    size = os.path.getsize(part_path)
                except OSError:
                    size = 0
                if size <= 0:
                    raise _ParallelFallback(
                        f"format {requested_formats[index].get('format_id')} produced no media file",
                        quiet=False,
                    )
            if _cancelled(token):
                _cleanup_cancelled_parallel(part_paths, final_path, tracker)
                raise RuntimeError(_PARALLEL_CANCELLED)
            merge_info = _parallel_merge_info(
                info, requested_formats, part_paths, final_path, merged_extension, merger,
            )
            try:
                postprocessed = ydl.post_process(final_path, merge_info)
            except Exception as error:
                if _is_cancelled_error(error, token):
                    # A failed post-processing step may have left a partial final file; never
                    # keep it, but preserve the resumable stream parts for a paused task.
                    _cleanup_parallel_artifacts(
                        part_paths, final_path, remove_parts=not _KEEP_RESUMABLE_ON_CANCEL,
                        remove_final=True,
                    )
                    raise RuntimeError(_PARALLEL_CANCELLED) from None
                _cleanup_parallel_artifacts(part_paths, final_path, remove_parts=True, remove_final=True)
                raise _ParallelFallback(f"merging failed: {error}", quiet=False) from error
            output_path = final_path
            if isinstance(postprocessed, dict):
                output_path = postprocessed.get("filepath") or postprocessed.get("_filename") or final_path
            output_path = os.path.abspath(output_path)
            if not os.path.isfile(output_path):
                _cleanup_parallel_artifacts(part_paths, final_path, remove_parts=True, remove_final=True)
                raise _ParallelFallback("merged media file was not produced", quiet=False)
            _cleanup_parallel_artifacts(part_paths, final_path, remove_parts=True, remove_final=False)
            if _cancelled(token):
                _cleanup_cancelled_parallel(part_paths, final_path, tracker)
                raise RuntimeError(_PARALLEL_CANCELLED)
            final_size = os.path.getsize(output_path)
            _emit({
                "type": "progress",
                "task_id": task_id,
                "downloaded_bytes": int(final_size),
                "total_bytes": int(final_size),
                "speed": None,
                "eta": None,
                "fragment_index": None,
                "fragment_count": None,
            })
            _emit({"type": "finished", "task_id": task_id, "downloaded_bytes": int(final_size)})
            return json.dumps({
                "file_path": output_path,
                "runtime_version": yt_dlp.version.__version__,
            }, ensure_ascii=False)
    except _ParallelFallback:
        if downloads_started:
            cancelled = (token is not None and _cancelled(token)) or (
                tracker is not None and tracker.cancelled
            )
            if cancelled:
                _cleanup_cancelled_parallel(part_paths, final_path, tracker)
            else:
                _cleanup_parallel_artifacts(part_paths, final_path, remove_parts=True, remove_final=False)
        raise
    except RuntimeError as error:
        if _is_cancelled_error(error, token):
            if downloads_started:
                _cleanup_cancelled_parallel(part_paths, final_path, tracker)
            raise RuntimeError(_PARALLEL_CANCELLED) from None
        if downloads_started:
            _cleanup_parallel_artifacts(part_paths, final_path, remove_parts=True, remove_final=False)
        raise
    except Exception as error:
        if _is_cancelled_error(error, token):
            if downloads_started:
                _cleanup_cancelled_parallel(part_paths, final_path, tracker)
            raise RuntimeError(_PARALLEL_CANCELLED) from None
        if downloads_started:
            _cleanup_parallel_artifacts(part_paths, final_path, remove_parts=True, remove_final=False)
        raise _ParallelFallback(f"parallel download failed: {error}", quiet=False) from error


def _download_serial(yt_dlp, options, opts, token):
    task_id = options["task_id"]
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
        if _cancelled(token) or _PARALLEL_CANCELLED in str(error):
            raise RuntimeError(_PARALLEL_CANCELLED) from None
        _emit({"type": "log", "task_id": task_id, "level": "error", "message": str(error)[:4000]})
        raise


def download(options_json, token):
    options = json.loads(options_json)
    _check_cancelled(token)
    with _ytdlp_runtime(options["archive_path"]):
        return _download_locked(options, token)


def _download_locked(options, token):
    _check_cancelled(token)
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
    if _parallel_download_eligible(options):
        try:
            return _download_parallel(yt_dlp, options, opts, token)
        except Exception as error:
            if _is_cancelled_error(error, token):
                raise RuntimeError(_PARALLEL_CANCELLED) from None
            if isinstance(error, _ParallelFallback):
                if not error.quiet:
                    _emit({
                        "type": "log",
                        "task_id": task_id,
                        "level": "warning",
                        "message": f"并行下载回退到串行路径：{error.reason}"[:4000],
                    })
            else:
                _emit({
                    "type": "log",
                    "task_id": task_id,
                    "level": "warning",
                    "message": f"并行下载异常，回退到串行路径：{error}"[:4000],
                })
    return _download_serial(yt_dlp, options, opts, token)


def download_media(options_json, token):
    options = json.loads(options_json)
    kind = options.get("media_kind", "VIDEO")
    try:
        if options.get("engine") == "gallery-dl" or kind in ("IMAGE", "GIF", "GALLERY"):
            url = options.get("direct_url") if kind in ("IMAGE", "GIF") else None
            return _download_images(options, token, url or options["url"])
        return download(options_json, token)
    except Exception as error:
        if "__VOLUMEN_CANCELLED__" in str(error):
            raise
        code, message = _classify_error(error)
        _raise_media_error(code, message, error)


def _sniff_image(path):
    with open(path, "rb") as file:
        header = file.read(12)
    if header.startswith((b"GIF87a", b"GIF89a")):
        return "gif"
    if header.startswith(b"\xff\xd8\xff"):
        return "jpg"
    if header.startswith(b"\x89PNG\r\n\x1a\n"):
        return "png"
    if len(header) >= 12 and header[:4] == b"RIFF" and header[8:12] == b"WEBP":
        return "webp"
    if header.startswith(b"BM"):
        return "bmp"
    return None


def _canonicalize_image(path):
    extension = _sniff_image(path)
    if not extension:
        return path
    current = os.path.splitext(path)[1].lstrip(".").lower()
    if current == extension or current in ("jpeg", "jpe", "jfif") and extension == "jpg":
        return path
    target = os.path.splitext(path)[0] + "." + extension
    if os.path.exists(target):
        target = os.path.splitext(path)[0] + " (1)." + extension
    os.rename(path, target)
    return target


@_serialized_gallery
def _download_images(options, token, url):
    _check_cancelled(token)
    runtime_path = options.get("gallery_dl_path")
    _activate_gallery_dl(runtime_path)
    from gallery_dl import config, version
    from gallery_dl.job import DownloadJob
    from gallery_dl.output import NullOutput

    task_id = options["task_id"]
    output_directory = os.path.abspath(options["output_directory"])
    os.makedirs(output_directory, exist_ok=True)
    kind = options.get("media_kind", "IMAGE")
    if kind == "GALLERY":
        discovered, _, _ = _gallery_discover(url, runtime_path, token, private=True)
        total = max(1, len(discovered))
    else:
        total = 1

    class Sink(NullOutput):
        def __init__(self):
            self.paths = []
            self.completed_bytes = 0

        def start(self, path):
            _check_cancelled(token)
            _emit({"type": "log", "task_id": task_id, "level": "info", "message": f"Downloading {os.path.basename(path)}"})

        def progress(self, bytes_total, bytes_downloaded, bytes_per_second):
            if _cancelled(token):
                raise RuntimeError("__VOLUMEN_CANCELLED__")
            _emit({
                "type": "progress",
                "task_id": task_id,
                "downloaded_bytes": int(self.completed_bytes + (bytes_downloaded or 0)),
                "total_bytes": None,
                "speed": _number(bytes_per_second),
                "eta": None,
                "fragment_index": len(self.paths),
                "fragment_count": total,
            })

        def success(self, path):
            _check_cancelled(token)
            self.completed_bytes += os.path.getsize(path)
            self.paths.append(path)
            self._completed()

        def skip(self, path):
            _check_cancelled(token)
            if os.path.isfile(path):
                self.completed_bytes += os.path.getsize(path)
                self.paths.append(path)
                self._completed()

        def _completed(self):
            _emit({
                "type": "progress",
                "task_id": task_id,
                "downloaded_bytes": int(self.completed_bytes),
                "total_bytes": None,
                "speed": None,
                "eta": None,
                "fragment_index": len(self.paths),
                "fragment_count": total,
            })

    class ReportingJob(DownloadJob):
        def __init__(self, url, parent=None, sink=None, token=None):
            DownloadJob.__init__(self, url, parent)
            self.out = sink if sink is not None else parent.out
            self._cancel_token = token if token is not None else getattr(parent, "_cancel_token", None)
            self.exception = None

        def _check(self):
            _check_cancelled(self._cancel_token)

        def handle_url(self, url, kwdict):
            self._check()
            return DownloadJob.handle_url(self, url, kwdict)

        def handle_directory(self, kwdict):
            self._check()
            return DownloadJob.handle_directory(self, kwdict)

        def handle_queue(self, url, kwdict):
            self._check()
            return DownloadJob.handle_queue(self, url, kwdict)

        def run(self):
            try:
                return DownloadJob.run(self)
            except BaseException as error:
                self.exception = error
                raise

    config.clear()
    config.set((), "base-directory", output_directory)
    config.set((), "directory", ())
    config.set(("extractor",), "input", False)
    config.set(("extractor",), "postprocessors", [])
    config.set(("extractor",), "sleep-request", 0)
    config.set(("extractor",), "retries", 2)
    config.set(("extractor",), "timeout", 30)
    config.set(("extractor",), "proxy-env", False)
    config.set(("downloader", "http"), "progress", 0.5)
    config.set(("output",), "mode", "null")
    config.set(("output",), "private", True)

    extr = _find_gallery_extractor(url)
    if not extr:
        raise RuntimeError("no gallery-dl extractor for download")
    sink = Sink()
    job = ReportingJob(extr, sink=sink, token=token)
    capture = _LogCapture()
    root_logger = logging.getLogger()
    previous_level = root_logger.level
    root_logger.addHandler(capture)
    if root_logger.getEffectiveLevel() > logging.WARNING:
        root_logger.setLevel(logging.WARNING)
    try:
        status = job.run()
        _check_cancelled(token)
        if job.exception is not None:
            raise job.exception
        if status != 0 or not sink.paths:
            detail = "; ".join(capture.messages[-5:])
            message = f"gallery-dl download failed (status {status})"
            if detail:
                message = f"{message}: {detail}"
            raise RuntimeError(message)
        files = [_canonicalize_image(path) for path in sink.paths]
        return json.dumps({
            "files": files,
            "runtime_version": version.__version__,
        }, ensure_ascii=False)
    finally:
        root_logger.removeHandler(capture)
        root_logger.setLevel(previous_level)


def probe(options_json):
    options = json.loads(options_json)
    with _YTDLP_LOCK.write_lock():
        yt_dlp = _activate(options["archive_path"])
        version = yt_dlp.version.__version__
        if version != options["expected_version"]:
            raise RuntimeError("Runtime version does not match the expected release")
        import yt_dlp_ejs
        ejs_version = getattr(yt_dlp_ejs, "version", None)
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
    gallery_dl_available = False
    gallery_dl_version = None
    with _GALLERY_LOCK:
        try:
            _activate_gallery_dl(options.get("gallery_dl_path"))
            from gallery_dl import version as gallery_version
            gallery_dl_available = True
            gallery_dl_version = gallery_version.__version__
        except Exception:
            pass
    return json.dumps({
        "version": version,
        "ejs_version": ejs_version,
        "quickjs_available": quickjs_available,
        "ffmpeg_available": ffmpeg_available,
        "gallery_dl_available": gallery_dl_available,
        "gallery_dl_version": gallery_dl_version,
    }, ensure_ascii=False)


@_serialized_gallery
def probe_gallery_dl(options_json):
    options = json.loads(options_json)
    gallery_dl = _activate_gallery_dl(options.get("gallery_dl_path"))
    from gallery_dl import version as gallery_version
    version = gallery_version.__version__
    expected = options.get("expected_version")
    if expected and version != expected:
        raise RuntimeError("gallery-dl version does not match the expected release")
    return json.dumps({
        "version": version,
        "module_path": os.path.abspath(gallery_dl.__file__),
    }, ensure_ascii=False)
