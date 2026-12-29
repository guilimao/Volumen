import copy
import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import threading
import time
import types
import unittest
from unittest import mock


BRIDGE_PATH = Path(__file__).resolve().parents[2] / "main" / "python" / "volumen_bridge.py"
SPEC = importlib.util.spec_from_file_location("volumen_bridge_parallel_test", BRIDGE_PATH)
BRIDGE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BRIDGE)


def _write_bytes(path, payload):
    directory = os.path.dirname(path)
    if directory:
        os.makedirs(directory, exist_ok=True)
    with open(path, "wb") as file:
        file.write(payload)


class FakeYtDlpEngine:
    """A tiny yt-dlp stand-in that exposes the APIs the parallel bridge uses."""

    def __init__(self, output_directory, final_name="Test Video [abc].mkv"):
        self.output_directory = output_directory
        self.final_path = os.path.join(output_directory, final_name)
        self.serial_path = self.final_path
        self.version = types.SimpleNamespace(__version__="2026.12.12")
        self.cookiejar = object()
        self.cancel_event = threading.Event()
        self.resolved_info = None
        self.extract_hook = None
        self.extract_returns_none = False
        self.serial_error = None
        self.serial_writes_file = True
        self.prepare_error = None
        self.merge_error = None
        self.merge_writes_final_before_error = False
        self.merge_creates_file = True
        self.merge_hook = None
        self.merger_available = True
        self.worker_barrier = None
        self.stream_behaviors = {}
        self.extract_calls = []
        self.extract_opts = []
        self.worker_calls = []
        self.worker_opts = []
        self.worker_cookiejars = []
        self.post_process_calls = []
        self.serial_downloads = []
        self.serial_seen_files = []
        self.lock = threading.Lock()
        self.active_workers = 0
        self.peak_workers = 0
        self.YoutubeDL = self._youtube_dl
        self.postprocessor = types.SimpleNamespace(FFmpegMergerPP=self._merger_class())

    def resolved(self, formats, ext="mkv", requested_formats=None, title="Test Video", video_id="abc"):
        info = {
            "id": video_id,
            "title": title,
            "ext": ext,
            "extractor": "generic",
            "extractor_key": "Generic",
            "webpage_url": "https://example.com/video",
            "formats": formats,
        }
        if requested_formats is not None:
            info["requested_formats"] = requested_formats
        return info

    def _youtube_dl(self, opts):
        return _FakeYDL(self, opts)

    def _merger_class(self):
        engine = self

        class FakeMerger:
            def __init__(self, ydl):
                self.ydl = ydl
                self.available = engine.merger_available

        return FakeMerger


class _FakeYDL:
    def __init__(self, engine, opts):
        self.engine = engine
        self.opts = opts
        self.is_worker = "progress_hooks" in opts and "format" not in opts
        if self.is_worker:
            self.hook = opts["progress_hooks"][0]
            self.cookiejar = None
            engine.worker_opts.append(dict(opts))
        else:
            self.cookiejar = engine.cookiejar
            engine.extract_opts.append(dict(opts))

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def extract_info(self, url, download=False):
        engine = self.engine
        engine.extract_calls.append((url, download))
        if engine.extract_hook is not None:
            engine.extract_hook(self, url, download)
        if download:
            engine.serial_seen_files.append(sorted(os.listdir(engine.output_directory)))
            if engine.serial_error is not None:
                raise engine.serial_error
            path = engine.serial_path
            if engine.serial_writes_file:
                _write_bytes(path, b"serial")
            engine.serial_downloads.append(path)
            info = dict(engine.resolved_info or {})
            info["requested_downloads"] = [{"filepath": path}]
            info["_filename"] = path
            return info
        if engine.extract_returns_none or engine.resolved_info is None:
            return None
        return copy.deepcopy(engine.resolved_info)

    def prepare_filename(self, info):
        if self.engine.prepare_error is not None:
            raise self.engine.prepare_error
        return self.engine.final_path

    def dl(self, filename, info):
        engine = self.engine
        format_id = info.get("format_id")
        engine.worker_calls.append((filename, format_id))
        engine.worker_cookiejars.append(getattr(self, "cookiejar", None))
        behavior = engine.stream_behaviors.get(format_id, {})
        with engine.lock:
            engine.active_workers += 1
            engine.peak_workers = max(engine.peak_workers, engine.active_workers)
        try:
            if behavior.get("barrier"):
                engine.worker_barrier.wait(timeout=3)
            if behavior.get("delay"):
                time.sleep(behavior["delay"])
            if behavior.get("return_false"):
                _write_bytes(filename + ".part", b"partial")
                return (False, True)
            if behavior.get("fail"):
                _write_bytes(filename + ".part", b"partial")
                raise RuntimeError(behavior.get("fail_message", "HTTP Error 403: Forbidden"))
            total = behavior.get("total", info.get("filesize") or 1000)
            steps = behavior.get("steps") or [max(1, total // 2), total]
            for value in steps:
                self.hook({
                    "status": "downloading",
                    "downloaded_bytes": value,
                    "total_bytes": total,
                    "speed": behavior.get("speed", 10.0),
                    "eta": behavior.get("eta", 5.0),
                    "fragment_index": behavior.get("fragment_index"),
                    "fragment_count": behavior.get("fragment_count"),
                })
            if behavior.get("cancel"):
                _write_bytes(filename + ".part", b"partial")
                engine.cancel_event.set()
                self.hook({
                    "status": "downloading",
                    "downloaded_bytes": total,
                    "total_bytes": total,
                    "speed": 10.0,
                    "eta": 0.0,
                })
            if behavior.get("no_file"):
                return (True, True)
            _write_bytes(filename, b"x" * total)
            self.hook({
                "status": "finished",
                "downloaded_bytes": total,
                "total_bytes": total,
                "filename": filename,
            })
            return (True, True)
        finally:
            with engine.lock:
                engine.active_workers -= 1

    def post_process(self, filename, info):
        engine = self.engine
        engine.post_process_calls.append((filename, info))
        if engine.merge_hook is not None:
            engine.merge_hook(self, filename, info)
        if engine.merge_error is not None:
            if engine.merge_writes_final_before_error:
                _write_bytes(filename, b"partial-merge")
            raise engine.merge_error
        if not engine.merge_creates_file:
            return {**info, "filepath": filename}
        data = b""
        parts = list(info.get("__files_to_merge") or [])
        for part in parts:
            if os.path.isfile(part):
                with open(part, "rb") as file:
                    data += file.read()
        _write_bytes(filename, data or b"merged")
        for part in parts:
            try:
                os.remove(part)
            except OSError:
                pass
        return {**info, "filepath": filename}


class ParallelDownloadTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.output_directory = self.temporary.name
        self.engine = FakeYtDlpEngine(self.output_directory)
        self.events = []
        self.options = {
            "task_id": "task-1",
            "url": "https://example.com/watch?v=1",
            "archive_path": "/unused/yt-dlp.egg",
            "output_directory": self.output_directory,
            "format_selector": "bv*+ba/b",
            "merge_output_format": "mkv",
            "extract_audio_m4a": False,
            "quickjs_path": None,
            "ffmpeg_path": "/usr/bin/ffmpeg",
            "engine": "yt-dlp",
            "media_kind": "VIDEO",
        }

    def tearDown(self):
        self.temporary.cleanup()

    def run_download(self, token="token-1"):
        payload = json.dumps(self.options)
        with mock.patch.object(BRIDGE, "_activate", return_value=self.engine), mock.patch.object(
            BRIDGE, "_ACTIVE_ARCHIVE", self.options["archive_path"],
        ), mock.patch.dict(sys.modules, {"yt_dlp": self.engine}), mock.patch.object(
            BRIDGE, "_emit", side_effect=self.events.append,
        ), mock.patch.object(
            BRIDGE, "_cancelled", side_effect=lambda _token: self.engine.cancel_event.is_set(),
        ):
            return BRIDGE.download(payload, token)

    def two_stream_info(self, video_total=1000, audio_total=500):
        video = {
            "format_id": "137",
            "url": "https://example.com/video.mp4",
            "ext": "mp4",
            "vcodec": "avc1",
            "acodec": "none",
            "filesize": video_total,
            "protocol": "https",
        }
        audio = {
            "format_id": "140",
            "url": "https://example.com/audio.m4a",
            "ext": "m4a",
            "vcodec": "none",
            "acodec": "mp4a",
            "filesize": audio_total,
            "protocol": "https",
        }
        self.engine.resolved_info = self.engine.resolved(
            [video, audio], requested_formats=[video, audio],
        )
        return video, audio

    def test_parallel_downloads_video_and_audio_concurrently(self):
        self.two_stream_info()
        self.engine.worker_barrier = threading.Barrier(2)
        self.engine.stream_behaviors = {"137": {"barrier": True}, "140": {"barrier": True}}
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual("2026.12.12", result["runtime_version"])
        self.assertEqual(2, self.engine.peak_workers)
        self.assertEqual(2, len(self.engine.worker_calls))
        part_names = {os.path.basename(name) for name, _ in self.engine.worker_calls}
        self.assertEqual(
            {"Test Video [abc].f137.mkv", "Test Video [abc].f140.mkv"},
            part_names,
        )
        self.assertEqual([(self.options["url"], False)], self.engine.extract_calls)
        self.assertEqual([], self.engine.serial_downloads)
        self.assertEqual(1, len(self.engine.post_process_calls))
        merge_path, merge_info = self.engine.post_process_calls[0]
        self.assertEqual(self.engine.final_path, merge_path)
        self.assertEqual("mkv", merge_info["ext"])
        self.assertEqual(2, len(merge_info["requested_formats"]))
        self.assertEqual(
            {os.path.join(self.output_directory, name) for name in part_names},
            set(merge_info["__files_to_merge"]),
        )
        self.assertEqual(
            {os.path.join(self.output_directory, name) for name in part_names},
            {item["filepath"] for item in merge_info["requested_formats"]},
        )
        self.assertEqual(1, len(merge_info["__postprocessors"]))
        self.assertTrue(merge_info["__postprocessors"][0].available)
        for opts in self.engine.worker_opts:
            self.assertNotIn("format", opts)
            self.assertNotIn("postprocessors", opts)
            self.assertTrue(opts["noprogress"])
            self.assertEqual(1, len(opts["progress_hooks"]))
        self.assertTrue(
            all(jar is self.engine.cookiejar for jar in self.engine.worker_cookiejars),
        )
        self.assertEqual(
            [{"key": "FFmpegMetadata"}],
            self.engine.extract_opts[0]["postprocessors"],
        )
        self.assertTrue(os.path.isfile(self.engine.final_path))
        self.assertEqual(1500, os.path.getsize(self.engine.final_path))
        self.assertEqual(["Test Video [abc].mkv"], sorted(os.listdir(self.output_directory)))
        progress = [event for event in self.events if event.get("type") == "progress"]
        finished = [event for event in self.events if event.get("type") == "finished"]
        self.assertTrue(progress)
        self.assertTrue(all(event["task_id"] == "task-1" for event in progress))
        self.assertTrue(all(event["total_bytes"] == 1500 for event in progress))
        downloaded = [event["downloaded_bytes"] for event in progress]
        self.assertEqual(sorted(downloaded), downloaded)
        self.assertTrue(any(0 < value < 1500 for value in downloaded))
        self.assertIn(1500, downloaded)
        for event in progress:
            self.assertIn("speed", event)
            self.assertIn("eta", event)
        self.assertEqual(1, len(finished))
        self.assertEqual(1500, finished[0]["downloaded_bytes"])
        self.assertFalse(any(event.get("level") == "error" for event in self.events))

    def test_cancellation_stops_both_streams_and_keeps_resumable_parts(self):
        self.two_stream_info()
        self.engine.worker_barrier = threading.Barrier(2)
        self.engine.stream_behaviors = {
            "137": {"barrier": True, "cancel": True},
            "140": {"barrier": True, "cancel": True},
        }
        with self.assertRaises(RuntimeError) as raised:
            self.run_download()
        self.assertIn("__VOLUMEN_CANCELLED__", str(raised.exception))
        self.assertEqual(2, self.engine.peak_workers)
        self.assertEqual(2, len(self.engine.worker_calls))
        self.assertEqual([], self.engine.serial_downloads)
        self.assertEqual([], self.engine.post_process_calls)
        self.assertEqual(
            [
                "Test Video [abc].f137.mkv.part",
                "Test Video [abc].f140.mkv.part",
            ],
            sorted(os.listdir(self.output_directory)),
        )
        self.assertFalse(os.path.exists(self.engine.final_path))
        self.assertFalse(any(event.get("level") == "warning" for event in self.events))

    def test_cancellation_during_extraction_returns_cancelled(self):
        self.two_stream_info()

        def cancel_on_extract(ydl, url, download):
            if not download:
                self.engine.cancel_event.set()

        self.engine.extract_hook = cancel_on_extract
        with self.assertRaises(RuntimeError) as raised:
            self.run_download()
        self.assertIn("__VOLUMEN_CANCELLED__", str(raised.exception))
        self.assertEqual([], self.engine.worker_calls)
        self.assertEqual([], self.engine.serial_downloads)
        self.assertEqual([], os.listdir(self.output_directory))

    def test_stream_failure_aborts_sibling_cleans_parts_and_falls_back(self):
        self.two_stream_info(video_total=100, audio_total=50)
        self.engine.worker_barrier = threading.Barrier(2)
        self.engine.stream_behaviors = {
            "137": {"barrier": True, "delay": 0.15, "total": 100},
            "140": {"barrier": True, "fail": True, "total": 50},
        }
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual(2, len(self.engine.worker_calls))
        self.assertEqual(2, self.engine.peak_workers)
        self.assertEqual([[]], self.engine.serial_seen_files)
        self.assertEqual([self.engine.final_path], self.engine.serial_downloads)
        self.assertEqual(["Test Video [abc].mkv"], sorted(os.listdir(self.output_directory)))
        self.assertTrue(any(
            event.get("level") == "warning" and "回退" in event.get("message", "")
            for event in self.events
        ))

    def test_stream_returning_false_falls_back_to_serial(self):
        self.two_stream_info(video_total=100, audio_total=50)
        self.engine.worker_barrier = threading.Barrier(2)
        self.engine.stream_behaviors = {
            "137": {"barrier": True, "delay": 0.1, "total": 100},
            "140": {"barrier": True, "return_false": True, "total": 50},
        }
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual(2, len(self.engine.worker_calls))
        self.assertEqual([[]], self.engine.serial_seen_files)
        self.assertTrue(any(event.get("level") == "warning" for event in self.events))

    def test_stream_without_output_file_falls_back_to_serial(self):
        self.two_stream_info(video_total=100, audio_total=50)
        self.engine.worker_barrier = threading.Barrier(2)
        self.engine.stream_behaviors = {
            "137": {"barrier": True, "delay": 0.1, "total": 100},
            "140": {"barrier": True, "no_file": True, "total": 50},
        }
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual(2, len(self.engine.worker_calls))
        self.assertEqual([[]], self.engine.serial_seen_files)
        self.assertTrue(any(event.get("level") == "warning" for event in self.events))

    def test_merge_failure_removes_partial_final_and_parts_before_fallback(self):
        self.two_stream_info(video_total=100, audio_total=50)
        self.engine.worker_barrier = threading.Barrier(2)
        self.engine.stream_behaviors = {"137": {"barrier": True}, "140": {"barrier": True}}
        self.engine.merge_error = RuntimeError("ffmpeg failed")
        self.engine.merge_writes_final_before_error = True
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual([[]], self.engine.serial_seen_files)
        self.assertEqual(["Test Video [abc].mkv"], sorted(os.listdir(self.output_directory)))
        self.assertEqual(1, len(self.engine.post_process_calls))
        self.assertTrue(any(
            event.get("level") == "warning" and "回退" in event.get("message", "")
            for event in self.events
        ))

    def test_merge_that_produces_no_file_falls_back_to_serial(self):
        self.two_stream_info(video_total=100, audio_total=50)
        self.engine.worker_barrier = threading.Barrier(2)
        self.engine.stream_behaviors = {"137": {"barrier": True}, "140": {"barrier": True}}
        self.engine.merge_creates_file = False
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual([[]], self.engine.serial_seen_files)
        self.assertEqual(["Test Video [abc].mkv"], sorted(os.listdir(self.output_directory)))
        self.assertTrue(any(event.get("level") == "warning" for event in self.events))

    def test_unavailable_ffmpeg_merger_falls_back_without_downloading(self):
        self.two_stream_info()
        self.engine.merger_available = False
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual([], self.engine.worker_calls)
        self.assertEqual(
            [(self.options["url"], False), (self.options["url"], True)],
            self.engine.extract_calls,
        )
        self.assertEqual([[]], self.engine.serial_seen_files)
        self.assertFalse(any(event.get("level") == "warning" for event in self.events))

    def test_existing_final_file_falls_back_to_serial(self):
        self.two_stream_info()
        _write_bytes(self.engine.final_path, b"existing")
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual([], self.engine.worker_calls)
        self.assertEqual([["Test Video [abc].mkv"]], self.engine.serial_seen_files)
        self.assertFalse(any(event.get("level") == "warning" for event in self.events))

    def test_extraction_failure_falls_back_to_serial(self):
        self.two_stream_info()

        def fail_parallel_extraction(ydl, url, download):
            if not download:
                raise RuntimeError("network down")

        self.engine.extract_hook = fail_parallel_extraction
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual([], self.engine.worker_calls)
        self.assertEqual(
            [(self.options["url"], False), (self.options["url"], True)],
            self.engine.extract_calls,
        )
        self.assertEqual([[]], self.engine.serial_seen_files)
        self.assertFalse(any(event.get("level") == "warning" for event in self.events))

    def test_merge_selector_resolving_to_single_format_uses_serial_path(self):
        muxed = {
            "format_id": "18",
            "url": "https://example.com/mux.mp4",
            "ext": "mp4",
            "vcodec": "avc1",
            "acodec": "mp4a",
            "filesize": 300,
        }
        self.engine.final_path = os.path.join(self.output_directory, "Test Video [abc].mp4")
        self.engine.serial_path = self.engine.final_path
        self.engine.resolved_info = self.engine.resolved([muxed], ext="mp4")
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual([], self.engine.worker_calls)
        self.assertEqual(
            [(self.options["url"], False), (self.options["url"], True)],
            self.engine.extract_calls,
        )
        self.assertEqual([[]], self.engine.serial_seen_files)
        self.assertFalse(any(event.get("level") == "warning" for event in self.events))

    def test_cancellation_after_merge_keeps_complete_final_file(self):
        self.two_stream_info(video_total=100, audio_total=50)
        self.engine.worker_barrier = threading.Barrier(2)
        self.engine.stream_behaviors = {"137": {"barrier": True}, "140": {"barrier": True}}
        self.engine.merge_hook = lambda ydl, filename, info: self.engine.cancel_event.set()
        with self.assertRaises(RuntimeError) as raised:
            self.run_download()
        self.assertIn("__VOLUMEN_CANCELLED__", str(raised.exception))
        self.assertTrue(os.path.isfile(self.engine.final_path))
        self.assertEqual(150, os.path.getsize(self.engine.final_path))
        self.assertEqual(["Test Video [abc].mkv"], sorted(os.listdir(self.output_directory)))
        self.assertEqual([], self.engine.serial_downloads)

    def test_cancellation_during_failed_merge_removes_partial_final_but_keeps_parts(self):
        self.two_stream_info(video_total=100, audio_total=50)
        self.engine.worker_barrier = threading.Barrier(2)
        self.engine.stream_behaviors = {"137": {"barrier": True}, "140": {"barrier": True}}
        self.engine.merge_error = RuntimeError("ffmpeg failed")
        self.engine.merge_writes_final_before_error = True
        self.engine.merge_hook = lambda ydl, filename, info: self.engine.cancel_event.set()
        with self.assertRaises(RuntimeError) as raised:
            self.run_download()
        self.assertIn("__VOLUMEN_CANCELLED__", str(raised.exception))
        self.assertFalse(os.path.exists(self.engine.final_path))
        self.assertEqual(
            [
                "Test Video [abc].f137.mkv",
                "Test Video [abc].f140.mkv",
            ],
            sorted(os.listdir(self.output_directory)),
        )

    def test_audio_only_download_remains_serial(self):
        audio = {
            "format_id": "140",
            "url": "https://example.com/audio.m4a",
            "ext": "m4a",
            "vcodec": "none",
            "acodec": "mp4a",
            "filesize": 50,
        }
        self.engine.final_path = os.path.join(self.output_directory, "Test Video [abc].m4a")
        self.engine.serial_path = self.engine.final_path
        self.engine.resolved_info = self.engine.resolved([audio], ext="m4a")
        self.options["format_selector"] = "ba"
        self.options["media_kind"] = "AUDIO"
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual([], self.engine.worker_calls)
        self.assertEqual([(self.options["url"], True)], self.engine.extract_calls)
        self.assertEqual([[]], self.engine.serial_seen_files)

    def test_single_format_selector_remains_serial(self):
        muxed = {
            "format_id": "18",
            "url": "https://example.com/mux.mp4",
            "ext": "mp4",
            "vcodec": "avc1",
            "acodec": "mp4a",
            "filesize": 300,
        }
        self.engine.final_path = os.path.join(self.output_directory, "Test Video [abc].mp4")
        self.engine.serial_path = self.engine.final_path
        self.engine.resolved_info = self.engine.resolved([muxed], ext="mp4")
        self.options["format_selector"] = "b[ext=mp4]"
        self.options["merge_output_format"] = None
        result = json.loads(self.run_download())
        self.assertEqual(self.engine.final_path, result["file_path"])
        self.assertEqual([], self.engine.worker_calls)
        self.assertEqual([(self.options["url"], True)], self.engine.extract_calls)
        self.assertEqual([[]], self.engine.serial_seen_files)

    def test_image_and_gallery_media_bypass_parallel_download(self):
        base = {
            "task_id": "task-1",
            "url": "https://example.com/post",
            "direct_url": "https://example.com/1.png",
            "media_kind": "IMAGE",
            "engine": "yt-dlp",
            "gallery_dl_path": None,
        }
        variants = [
            base,
            dict(base, media_kind="GIF"),
            dict(base, media_kind="GALLERY"),
            dict(base, engine="gallery-dl", media_kind="VIDEO", direct_url=None),
        ]
        for options in variants:
            with self.subTest(options=options):
                with mock.patch.object(
                    BRIDGE, "_download_images", return_value="images",
                ) as images, mock.patch.object(BRIDGE, "download") as download:
                    self.assertEqual("images", BRIDGE.download_media(json.dumps(options), "token"))
                images.assert_called_once()
                download.assert_not_called()


class ParallelProgressTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.events = []
        self.cancelled = False
        self.emit_patch = mock.patch.object(BRIDGE, "_emit", side_effect=self.events.append)
        self.cancel_patch = mock.patch.object(
            BRIDGE, "_cancelled", side_effect=lambda _token: self.cancelled,
        )
        self.emit_patch.start()
        self.cancel_patch.start()

    def tearDown(self):
        self.cancel_patch.stop()
        self.emit_patch.stop()
        self.temporary.cleanup()

    def tracker(self, formats):
        parts = [
            os.path.join(self.temporary.name, f"part-{index}.bin")
            for index in range(len(formats))
        ]
        return BRIDGE._ParallelProgress("task-1", "token-1", formats, parts)

    def test_combines_stream_progress_into_task_totals(self):
        tracker = self.tracker([
            {"format_id": "137", "filesize": 1000},
            {"format_id": "140", "filesize": 500},
        ])
        tracker.hook(0)({
            "status": "downloading",
            "downloaded_bytes": 100,
            "total_bytes": 1000,
            "speed": 10.0,
            "eta": 90.0,
            "fragment_index": 1,
            "fragment_count": 10,
        })
        tracker.hook(1)({
            "status": "downloading",
            "downloaded_bytes": 50,
            "total_bytes": 500,
            "speed": 5.0,
            "eta": 90.0,
            "fragment_index": 2,
            "fragment_count": 20,
        })
        event = self.events[-1]
        self.assertEqual("progress", event["type"])
        self.assertEqual("task-1", event["task_id"])
        self.assertEqual(150, event["downloaded_bytes"])
        self.assertEqual(1500, event["total_bytes"])
        self.assertAlmostEqual(15.0, event["speed"])
        self.assertEqual(90, event["eta"])
        self.assertIsInstance(event["eta"], int)
        self.assertEqual(3, event["fragment_index"])
        self.assertEqual(30, event["fragment_count"])

        video_part = tracker.part_paths[0]
        _write_bytes(video_part, b"x" * 1000)
        tracker.hook(0)({
            "status": "finished",
            "downloaded_bytes": 1000,
            "total_bytes": 1000,
            "filename": video_part,
        })
        event = self.events[-1]
        self.assertEqual(1050, event["downloaded_bytes"])
        self.assertEqual(1500, event["total_bytes"])
        self.assertAlmostEqual(5.0, event["speed"])
        self.assertEqual(90, event["eta"])
        self.assertEqual(3, event["fragment_index"])
        self.assertEqual(30, event["fragment_count"])

        audio_part = tracker.part_paths[1]
        _write_bytes(audio_part, b"x" * 500)
        tracker.hook(1)({
            "status": "finished",
            "downloaded_bytes": 500,
            "total_bytes": 500,
            "filename": audio_part,
        })
        event = self.events[-1]
        self.assertEqual(1500, event["downloaded_bytes"])
        self.assertEqual(1500, event["total_bytes"])
        self.assertEqual(0.0, event["speed"])
        self.assertEqual(0, event["eta"])

    def test_unknown_stream_size_keeps_total_unknown_until_known(self):
        tracker = self.tracker([
            {"format_id": "137"},
            {"format_id": "140"},
        ])
        tracker.hook(0)({
            "status": "downloading",
            "downloaded_bytes": 100,
            "total_bytes": None,
            "speed": 10.0,
        })
        tracker.hook(1)({
            "status": "downloading",
            "downloaded_bytes": 50,
            "total_bytes": None,
            "speed": 5.0,
        })
        event = self.events[-1]
        self.assertEqual(150, event["downloaded_bytes"])
        self.assertIsNone(event["total_bytes"])
        self.assertAlmostEqual(15.0, event["speed"])
        self.assertIsNone(event["eta"])
        self.assertIsNone(event["fragment_index"])
        self.assertIsNone(event["fragment_count"])

        tracker.hook(1)({
            "status": "downloading",
            "downloaded_bytes": 50,
            "total_bytes": 500,
            "speed": 5.0,
        })
        self.assertIsNone(self.events[-1]["total_bytes"])

        tracker.hook(0)({
            "status": "finished",
            "downloaded_bytes": 100,
            "total_bytes": 100,
        })
        event = self.events[-1]
        self.assertEqual(150, event["downloaded_bytes"])
        self.assertEqual(600, event["total_bytes"])
        self.assertAlmostEqual(5.0, event["speed"])
        self.assertEqual(90, event["eta"])

    def test_metadata_size_initializes_combined_total(self):
        tracker = self.tracker([
            {"format_id": "137", "filesize": 1000},
            {"format_id": "140", "filesize_approx": 500},
        ])
        tracker.hook(0)({
            "status": "downloading",
            "downloaded_bytes": 100,
            "total_bytes": None,
            "speed": 10.0,
        })
        event = self.events[-1]
        self.assertEqual(100, event["downloaded_bytes"])
        self.assertEqual(1500, event["total_bytes"])
        self.assertEqual(140, event["eta"])

    def test_cancellation_and_sibling_failure_raise_from_hooks(self):
        tracker = self.tracker([{"format_id": "137"}, {"format_id": "140"}])
        self.cancelled = True
        with self.assertRaisesRegex(RuntimeError, "__VOLUMEN_CANCELLED__"):
            tracker.hook(0)({"status": "downloading", "downloaded_bytes": 1})
        self.assertTrue(tracker.cancelled)

        self.cancelled = False
        tracker = self.tracker([{"format_id": "137"}, {"format_id": "140"}])
        tracker.fail(RuntimeError("boom"))
        self.assertTrue(tracker.aborted)
        with self.assertRaises(BRIDGE._ParallelAbort):
            tracker.hook(1)({"status": "downloading", "downloaded_bytes": 1})
        self.assertEqual("boom", str(tracker.failure))

    def test_cancellation_cleanup_keeps_resumable_parts_and_finished_streams(self):
        with tempfile.TemporaryDirectory() as directory:
            finished_part = os.path.join(directory, "Video [id].f137.mkv")
            unfinished_part = os.path.join(directory, "Video [id].f140.mkv")
            final = os.path.join(directory, "Video [id].mkv")
            temp_merge = os.path.join(directory, "Video [id].temp.mkv")
            for path in (
                finished_part,
                finished_part + ".part",
                unfinished_part,
                unfinished_part + ".part",
                unfinished_part + ".ytdl",
                final,
                temp_merge,
            ):
                _write_bytes(path, b"x")
            tracker = BRIDGE._ParallelProgress(
                "task-1", "token-1",
                [{"format_id": "137"}, {"format_id": "140"}],
                [finished_part, unfinished_part],
            )
            tracker.hook(0)({
                "status": "finished",
                "downloaded_bytes": 1,
                "total_bytes": 1,
                "filename": finished_part,
            })
            BRIDGE._cleanup_cancelled_parallel([finished_part, unfinished_part], final, tracker)
            self.assertTrue(os.path.exists(finished_part))
            self.assertTrue(os.path.exists(finished_part + ".part"))
            self.assertFalse(os.path.exists(unfinished_part))
            self.assertTrue(os.path.exists(unfinished_part + ".part"))
            self.assertTrue(os.path.exists(unfinished_part + ".ytdl"))
            self.assertTrue(os.path.exists(final))
            self.assertFalse(os.path.exists(temp_merge))


class ParallelHelperTests(unittest.TestCase):
    def test_selector_merge_detection(self):
        self.assertTrue(BRIDGE._selector_uses_merge("bv*+ba/b"))
        self.assertTrue(BRIDGE._selector_uses_merge("(bv*+ba)/b"))
        self.assertFalse(BRIDGE._selector_uses_merge("b[format_note*=a+b]"))
        self.assertFalse(BRIDGE._selector_uses_merge("ba"))
        self.assertFalse(BRIDGE._selector_uses_merge(None))

    def test_parallel_eligibility_only_for_merged_video_with_ffmpeg(self):
        base = {
            "ffmpeg_path": "/ffmpeg",
            "format_selector": "bv*+ba/b",
            "media_kind": "VIDEO",
            "engine": "yt-dlp",
        }
        self.assertTrue(BRIDGE._parallel_download_eligible(base))
        self.assertFalse(BRIDGE._parallel_download_eligible(dict(base, ffmpeg_path=None)))
        self.assertFalse(BRIDGE._parallel_download_eligible(dict(base, extract_audio_m4a=True)))
        self.assertFalse(BRIDGE._parallel_download_eligible(dict(base, media_kind="AUDIO")))
        self.assertFalse(BRIDGE._parallel_download_eligible(dict(base, media_kind="IMAGE")))
        self.assertFalse(BRIDGE._parallel_download_eligible(dict(base, media_kind="GIF")))
        self.assertFalse(BRIDGE._parallel_download_eligible(dict(base, media_kind="GALLERY")))
        self.assertFalse(BRIDGE._parallel_download_eligible(dict(base, engine="gallery-dl")))
        self.assertFalse(BRIDGE._parallel_download_eligible(dict(base, format_selector="ba")))
        self.assertFalse(BRIDGE._parallel_download_eligible(dict(base, format_selector="b[ext=mp4]")))

    def test_stream_part_paths_mirror_yt_dlp_naming(self):
        self.assertEqual(
            "/out/Title [id].f137.mkv",
            BRIDGE._stream_part_path("/out/Title [id].mkv", "137", "mkv"),
        )
        self.assertEqual(
            "/out/Title [id].f137.mp4",
            BRIDGE._stream_part_path("/out/Title [id].mkv", "137", "mp4"),
        )
        self.assertFalse(BRIDGE._safe_stream_format_id("bad/id"))
        self.assertFalse(BRIDGE._safe_stream_format_id(""))
        self.assertTrue(BRIDGE._safe_stream_format_id("137-drc"))

    def test_cleanup_removes_only_parallel_artifacts(self):
        with tempfile.TemporaryDirectory() as directory:
            final = os.path.join(directory, "Title [id].mkv")
            part = os.path.join(directory, "Title [id].f137.mkv")
            temp_merge = os.path.join(directory, "Title [id].temp.mkv")
            unrelated = os.path.join(directory, "unrelated.txt")
            artifacts = (part, part + ".part", part + ".ytdl", part + ".part-Frag3", final, temp_merge, unrelated)
            for path in artifacts:
                _write_bytes(path, b"x")

            BRIDGE._cleanup_parallel_artifacts([part], final, remove_parts=False, remove_final=False)
            self.assertTrue(os.path.exists(part))
            self.assertTrue(os.path.exists(part + ".part"))
            self.assertTrue(os.path.exists(part + ".ytdl"))
            self.assertTrue(os.path.exists(part + ".part-Frag3"))
            self.assertTrue(os.path.exists(final))
            self.assertFalse(os.path.exists(temp_merge))

            BRIDGE._cleanup_parallel_artifacts([part], final, remove_parts=True, remove_final=True)
            self.assertFalse(os.path.exists(part))
            self.assertFalse(os.path.exists(part + ".part"))
            self.assertFalse(os.path.exists(part + ".ytdl"))
            self.assertFalse(os.path.exists(part + ".part-Frag3"))
            self.assertFalse(os.path.exists(final))
            self.assertTrue(os.path.exists(unrelated))


if __name__ == "__main__":
    unittest.main()
