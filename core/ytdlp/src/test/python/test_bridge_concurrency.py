import importlib.util
import json
import logging
import sys
import tempfile
import threading
import time
import types
import unittest
from pathlib import Path
from unittest import mock


BRIDGE_PATH = Path(__file__).resolve().parents[2] / "main" / "python" / "volumen_bridge.py"
SPEC = importlib.util.spec_from_file_location("volumen_bridge_concurrency_test", BRIDGE_PATH)
BRIDGE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BRIDGE)


def _media_info():
    return {
        "id": "1",
        "title": "video",
        "formats": [{
            "url": "https://example.com/video.mp4",
            "ext": "mp4",
            "vcodec": "h264",
            "acodec": "aac",
        }],
    }


class BridgeConcurrencyTests(unittest.TestCase):
    def setUp(self):
        self.options = json.dumps({
            "url": "https://example.com/post/1",
            "archive_path": "/unused/yt-dlp.egg",
            "gallery_dl_path": None,
        })

    def test_inspect_operations_run_concurrently(self):
        lock = threading.Lock()
        state = {"active": 0, "peak": 0}

        class SlowYoutubeDL:
            def __init__(self, options):
                pass

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def extract_info(self, url, download=False):
                with lock:
                    state["active"] += 1
                    state["peak"] = max(state["peak"], state["active"])
                time.sleep(0.15)
                with lock:
                    state["active"] -= 1
                return _media_info()

        fake_yt_dlp = types.SimpleNamespace(YoutubeDL=SlowYoutubeDL)
        results = []
        with mock.patch.object(BRIDGE, "_ACTIVE_ARCHIVE", "/unused/yt-dlp.egg"), mock.patch.dict(
            sys.modules, {"yt_dlp": fake_yt_dlp},
        ), mock.patch.object(BRIDGE, "_activate", return_value=fake_yt_dlp):
            threads = [
                threading.Thread(target=lambda: results.append(BRIDGE.inspect(self.options)))
                for _ in range(2)
            ]
            for thread in threads:
                thread.start()
            for thread in threads:
                thread.join(3)
        self.assertEqual(2, len(results))
        # Downloads and inspections must overlap; only runtime switches are exclusive.
        self.assertEqual(2, state["peak"])

    def test_ytdlp_and_gallery_locks_are_independent(self):
        fake_yt_dlp = types.SimpleNamespace(YoutubeDL=None)

        class ImmediateYoutubeDL:
            def __init__(self, options):
                pass

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def extract_info(self, url, download=False):
                return _media_info()

        fake_yt_dlp = types.SimpleNamespace(YoutubeDL=ImmediateYoutubeDL)
        discovery = (
            [("https://example.com/1.png", {"extension": "png"})],
            {},
            types.SimpleNamespace(category="generic"),
        )
        with mock.patch.object(BRIDGE, "_gallery_discover", return_value=discovery):
            with BRIDGE._YTDLP_LOCK.write_lock():
                result = []
                thread = threading.Thread(
                    target=lambda: result.append(BRIDGE._gallery_info("https://example.com/1", None)),
                )
                thread.start()
                thread.join(1)
                self.assertFalse(thread.is_alive())
                self.assertEqual("generic", result[0]["extractor"])
        with mock.patch.object(BRIDGE, "_activate", return_value=fake_yt_dlp):
            with BRIDGE._GALLERY_LOCK:
                result = []
                thread = threading.Thread(
                    target=lambda: result.append(json.loads(BRIDGE.inspect(self.options))),
                )
                thread.start()
                thread.join(1)
                self.assertFalse(thread.is_alive())
                self.assertEqual("yt-dlp", result[0]["engine"])

    def test_gallery_operations_serialize_on_gallery_lock(self):
        lock = threading.Lock()
        state = {"active": 0, "peak": 0}

        def slow_discover(*args, **kwargs):
            with lock:
                state["active"] += 1
                state["peak"] = max(state["peak"], state["active"])
            time.sleep(0.15)
            with lock:
                state["active"] -= 1
            return (
                [("https://example.com/1.png", {"extension": "png"})],
                {},
                types.SimpleNamespace(category="generic"),
            )

        results = []
        with mock.patch.object(BRIDGE, "_gallery_discover", side_effect=slow_discover):
            threads = [
                threading.Thread(
                    target=lambda: results.append(BRIDGE._gallery_info("https://example.com/1", None)),
                )
                for _ in range(2)
            ]
            for thread in threads:
                thread.start()
            for thread in threads:
                thread.join(3)
        self.assertEqual(2, len(results))
        self.assertEqual(1, state["peak"])

    def test_gallery_info_passes_explicit_runtime_path(self):
        discovery = (
            [("https://example.com/1.png", {"extension": "png"})],
            {},
            types.SimpleNamespace(category="generic"),
        )
        with mock.patch.object(BRIDGE, "_gallery_discover", return_value=discovery) as discover:
            BRIDGE._gallery_info("https://example.com/post", "/runtime/gallery")
        discover.assert_called_once_with(
            "https://example.com/post", "/runtime/gallery", private=False,
        )

    def test_probe_activates_gallery_under_gallery_lock(self):
        fake_yt_dlp = types.SimpleNamespace(version=types.SimpleNamespace(__version__="2026.12.12"))
        previous = sys.modules.get("yt_dlp_ejs")
        sys.modules["yt_dlp_ejs"] = types.SimpleNamespace(__version__="0.1")
        entered = threading.Event()

        def activate_gallery(path):
            entered.set()
            return None

        options = json.dumps({
            "archive_path": "/unused/yt-dlp.egg",
            "expected_version": "2026.12.12",
            "gallery_dl_path": None,
        })
        held = False
        try:
            with mock.patch.object(BRIDGE, "_activate", return_value=fake_yt_dlp), mock.patch.object(
                BRIDGE, "_activate_gallery_dl", side_effect=activate_gallery,
            ):
                BRIDGE._GALLERY_LOCK.acquire()
                held = True
                result = []
                worker = threading.Thread(target=lambda: result.append(json.loads(BRIDGE.probe(options))))
                worker.start()
                self.assertFalse(entered.wait(0.3))
                BRIDGE._GALLERY_LOCK.release()
                held = False
                worker.join(2)
                self.assertFalse(worker.is_alive())
                self.assertTrue(entered.is_set())
                self.assertEqual("2026.12.12", result[0]["version"])
        finally:
            if held:
                BRIDGE._GALLERY_LOCK.release()
            if previous is None:
                sys.modules.pop("yt_dlp_ejs", None)
            else:
                sys.modules["yt_dlp_ejs"] = previous

    def test_gallery_download_propagates_http_error(self):
        class FailingDownloadJob:
            def __init__(self, url, parent=None):
                pass

            def run(self):
                logging.getLogger("download").warning(
                    "'403 Forbidden' for 'https://example.com/1.png'",
                )
                return 4

        names = ("gallery_dl", "gallery_dl.job", "gallery_dl.output")
        previous = {name: sys.modules.get(name) for name in names}
        gallery = types.ModuleType("gallery_dl")
        gallery.__path__ = []
        gallery.config = types.SimpleNamespace(clear=lambda: None, set=lambda *a, **k: None)
        gallery.version = types.SimpleNamespace(__version__="1.32.22")
        job = types.ModuleType("gallery_dl.job")
        job.DownloadJob = FailingDownloadJob
        output = types.ModuleType("gallery_dl.output")

        class NullOutput:
            pass

        output.NullOutput = NullOutput
        sys.modules["gallery_dl"] = gallery
        sys.modules["gallery_dl.job"] = job
        sys.modules["gallery_dl.output"] = output
        try:
            with tempfile.TemporaryDirectory() as directory:
                options = {
                    "task_id": "task-1",
                    "output_directory": directory,
                    "media_kind": "IMAGE",
                    "gallery_dl_path": None,
                }
                with mock.patch.object(BRIDGE, "_activate_gallery_dl", return_value=gallery), mock.patch.object(
                    BRIDGE, "_find_gallery_extractor", return_value=object(),
                ):
                    with self.assertRaises(RuntimeError) as raised:
                        BRIDGE._download_images(options, "token", "https://example.com/post")
            self.assertIn("403 Forbidden", str(raised.exception))
            self.assertIn("status 4", str(raised.exception))
            self.assertEqual("ACCESS_DENIED", BRIDGE._classify_error(raised.exception)[0])
        finally:
            for name, module in previous.items():
                if module is None:
                    sys.modules.pop(name, None)
                else:
                    sys.modules[name] = module

    def test_gallery_download_checks_cancellation(self):
        options = {
            "task_id": "task-1",
            "output_directory": "/tmp",
            "media_kind": "IMAGE",
            "gallery_dl_path": None,
        }
        with mock.patch.object(BRIDGE, "_cancelled", return_value=True):
            with mock.patch.object(BRIDGE, "_activate_gallery_dl") as activate:
                with self.assertRaisesRegex(RuntimeError, "__VOLUMEN_CANCELLED__"):
                    BRIDGE._download_images(options, "token", "https://example.com/post")
            activate.assert_not_called()

    def test_error_classification_avoids_url_and_id_false_positives(self):
        self.assertEqual(
            "EXTRACTION_FAILED",
            BRIDGE._classify_error("Unable to extract https://example.com/video/403")[0],
        )
        self.assertEqual(
            "EXTRACTION_FAILED",
            BRIDGE._classify_error("Unable to extract https://example.com/geocities/404")[0],
        )
        self.assertEqual(
            "EXTRACTION_FAILED",
            BRIDGE._classify_error("Video id 403123 is unavailable")[0],
        )
        self.assertEqual(
            "EXTRACTION_FAILED",
            BRIDGE._classify_error("Channel george posted a video")[0],
        )
        self.assertEqual(
            "EXTRACTION_FAILED",
            BRIDGE._classify_error("Unable to parse design in page")[0],
        )
        self.assertEqual("ACCESS_DENIED", BRIDGE._classify_error("HTTP Error 403: Forbidden")[0])
        self.assertEqual(
            "ACCESS_DENIED",
            BRIDGE._classify_error("'403 Forbidden' for 'https://example.com/a.png'")[0],
        )
        self.assertEqual("ACCESS_DENIED", BRIDGE._classify_error("HTTP Error 401: Unauthorized")[0])
        self.assertEqual("NOT_FOUND", BRIDGE._classify_error("HTTP Error 404: Not Found")[0])
        self.assertEqual("RATE_LIMITED", BRIDGE._classify_error("429 Too Many Requests")[0])
        self.assertEqual(
            "GEO_RESTRICTED",
            BRIDGE._classify_error(
                "The uploader has not made this video available in your country",
            )[0],
        )


if __name__ == "__main__":
    unittest.main()
