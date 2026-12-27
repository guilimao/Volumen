import importlib.util
import json
from pathlib import Path
import threading
import unittest
from unittest import mock


BRIDGE_PATH = Path(__file__).resolve().parents[2] / "main" / "python" / "volumen_bridge.py"
SPEC = importlib.util.spec_from_file_location("volumen_bridge_discovery_test", BRIDGE_PATH)
BRIDGE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BRIDGE)


class DualEngineDiscoveryTests(unittest.TestCase):
    def setUp(self):
        self.url = "https://example.com/post/123"
        self.options = json.dumps({
            "url": self.url,
            "archive_path": "/unused/yt-dlp.egg",
            "gallery_dl_path": None,
        })

    def test_silent_yt_dlp_video_merges_gallery_gif(self):
        yt_info = {
            "id": "123",
            "title": "yt-dlp title",
            "webpage_url": self.url,
            "thumbnail": "https://example.com/yt-thumb.jpg",
            "duration": 12.5,
            "ext": "mp4",
            "formats": [{
                "format_id": "silent-mp4",
                "url": "https://example.com/silent.mp4",
                "ext": "mp4",
                "width": 1280,
                "height": 720,
                "vcodec": "h264",
                "acodec": "none",
                "protocol": "https",
            }],
        }
        yt_payload = self.yt_payload(yt_info)
        gallery_info = self.gallery_info([self.gallery_item("gif-1", "https://example.com/image.gif", "gif")])

        with mock.patch.object(BRIDGE, "inspect", return_value=yt_payload), mock.patch.object(
            BRIDGE, "_gallery_info", return_value=gallery_info,
        ) as discover:
            result = json.loads(BRIDGE.inspect_media(self.options))

        discover.assert_called_once_with(self.url, None)
        self.assertEqual("yt-dlp + gallery-dl", result["engine"])
        self.assertEqual("yt-dlp title", result["title"])
        self.assertEqual(self.url, result["webpage_url"])
        self.assertEqual("https://example.com/yt-thumb.jpg", result["thumbnail"])
        self.assertEqual(12.5, result["duration"])
        self.assertEqual(json.loads(yt_payload)["formats"], result["formats"])
        self.assertEqual(gallery_info["items"], result["items"])
        self.assertEqual("VIDEO", result["kind"])
        self.assertIsNone(result["direct_url"])
        self.assertEqual("mp4", result["extension"])

    def test_video_with_audio_ignores_gallery_result(self):
        for separate_audio in (False, True):
            with self.subTest(separate_audio=separate_audio):
                formats = [{
                    "format_id": "video",
                    "url": "https://example.com/video.mp4",
                    "ext": "mp4",
                    "vcodec": "h264",
                    "acodec": "none" if separate_audio else "aac",
                }]
                if separate_audio:
                    formats.append({
                        "format_id": "audio",
                        "url": "https://example.com/audio.m4a",
                        "ext": "m4a",
                        "vcodec": "none",
                        "acodec": "aac",
                    })
                payload = self.yt_payload({"formats": formats})
                with mock.patch.object(BRIDGE, "inspect", return_value=payload), mock.patch.object(
                    BRIDGE, "_gallery_info",
                ) as discover:
                    result = json.loads(BRIDGE.inspect_media(self.options))
                self.assertEqual("yt-dlp", result["engine"])

    def test_yt_dlp_and_gallery_discovery_run_concurrently(self):
        payload = self.yt_payload({
            "formats": [{
                "format_id": "video",
                "url": "https://example.com/video.mp4",
                "ext": "mp4",
                "vcodec": "h264",
                "acodec": "aac",
            }],
        })
        gallery_info = self.gallery_info([self.gallery_item("1", "https://example.com/1.png", "png")])
        yt_started = threading.Event()
        gallery_started = threading.Event()
        release = threading.Event()

        def slow_inspect(_):
            yt_started.set()
            release.wait(2)
            return payload

        def slow_gallery(*_):
            gallery_started.set()
            release.wait(2)
            return gallery_info

        result = []
        with mock.patch.object(BRIDGE, "inspect", side_effect=slow_inspect), mock.patch.object(
            BRIDGE, "_gallery_info", side_effect=slow_gallery,
        ):
            worker = threading.Thread(target=lambda: result.append(json.loads(BRIDGE.inspect_media(self.options))))
            worker.start()
            try:
                self.assertTrue(yt_started.wait(1))
                self.assertTrue(gallery_started.wait(1))
            finally:
                release.set()
                worker.join(2)
        self.assertEqual("yt-dlp", result[0]["engine"])

    def test_audio_only_ignores_gallery_result(self):
        payload = self.yt_payload({
            "formats": [{
                "format_id": "audio",
                "url": "https://example.com/audio.m4a",
                "ext": "m4a",
                "vcodec": "none",
                "acodec": "aac",
            }],
        })
        with mock.patch.object(BRIDGE, "inspect", return_value=payload), mock.patch.object(
            BRIDGE, "_gallery_info",
        ) as discover:
            result = json.loads(BRIDGE.inspect_media(self.options))
        self.assertEqual("AUDIO", result["kind"])

    def test_gallery_only_result_keeps_gallery_engine(self):
        payload = self.yt_payload({"id": "empty"})
        gallery_info = self.gallery_info([self.gallery_item("1", "https://example.com/image.png", "png")])
        with mock.patch.object(BRIDGE, "inspect", return_value=payload), mock.patch.object(
            BRIDGE, "_gallery_info", return_value=gallery_info,
        ):
            result = json.loads(BRIDGE.inspect_media(self.options))
        self.assertEqual("gallery-dl", result["engine"])
        self.assertEqual(gallery_info, result)

    def test_gallery_non_image_items_do_not_override_video(self):
        payload = self.yt_payload({
            "formats": [{
                "format_id": "video",
                "url": "https://example.com/video.mp4",
                "ext": "mp4",
                "vcodec": "h264",
                "acodec": "none",
            }],
        })
        gallery_info = self.gallery_info([self.gallery_item("1", "https://example.com/video.mp4", "mp4")])
        with mock.patch.object(BRIDGE, "inspect", return_value=payload), mock.patch.object(
            BRIDGE, "_gallery_info", return_value=gallery_info,
        ):
            result = json.loads(BRIDGE.inspect_media(self.options))
        self.assertEqual("yt-dlp", result["engine"])
        self.assertEqual("VIDEO", result["kind"])

    def test_both_engines_failing_raises_structured_error(self):
        payload = self.yt_payload({"id": "empty"})
        with mock.patch.object(BRIDGE, "inspect", return_value=payload), mock.patch.object(
            BRIDGE, "_gallery_info", side_effect=RuntimeError("no images found"),
        ):
            with self.assertRaises(RuntimeError) as raised:
                BRIDGE.inspect_media(self.options)
        error = json.loads(str(raised.exception).split("VOLUMEN_MEDIA_ERROR:", 1)[1])
        self.assertEqual("NO_MEDIA", error["code"])
        self.assertIn("yt-dlp: no downloadable media", error["details"])
        self.assertIn("gallery-dl: no images found", error["details"])

    def test_resolution_is_preserved_derived_or_null(self):
        result = BRIDGE._media_info({
            "formats": [
                {
                    "format_id": "explicit",
                    "url": "https://example.com/explicit.mp4",
                    "ext": "mp4",
                    "resolution": "1080p",
                    "width": 1920,
                    "height": 1080,
                    "vcodec": "h264",
                    "acodec": "aac",
                },
                {
                    "format_id": "derived",
                    "manifest_url": "https://example.com/derived.m3u8",
                    "ext": "mp4",
                    "width": 1280,
                    "height": 720,
                    "vcodec": "h264",
                    "acodec": "aac",
                },
                {
                    "format_id": "audio",
                    "url": "https://example.com/audio.m4a",
                    "ext": "m4a",
                    "vcodec": "none",
                    "acodec": "aac",
                },
                {
                    "format_id": "none-resolution",
                    "url": "https://example.com/unknown.mp4",
                    "ext": "mp4",
                    "resolution": "none",
                    "vcodec": "h264",
                    "acodec": "none",
                },
            ],
        })
        self.assertEqual(["1080p", "1280x720", None, None], [item["resolution"] for item in result["formats"]])
        self.assertIn("resolution", result["formats"][2])

    def test_format_availability_does_not_depend_on_extension_or_format_id(self):
        result = BRIDGE._media_info({
            "formats": [
                {
                    "url": "https://example.com/image.gif",
                    "ext": "gif",
                    "vcodec": "none",
                    "acodec": "none",
                },
                {
                    "format_id": "drm",
                    "url": "https://example.com/drm.mp4",
                    "ext": "mp4",
                    "has_drm": True,
                },
                {
                    "format_id": "embedded",
                    "url": "https://example.com/embedded.mp4",
                    "ext": "mp4",
                    "protocol": "embedded",
                },
                {
                    "format_id": "missing-url",
                    "ext": "mp4",
                },
            ],
        })
        self.assertEqual(1, len(result["formats"]))
        self.assertEqual("format-1", result["formats"][0]["format_id"])
        self.assertTrue(result["formats"][0]["available"])

    def test_top_level_direct_url_becomes_a_real_format(self):
        result = BRIDGE._media_info({
            "url": "https://example.com/download?id=123",
            "ext": "bin",
            "vcodec": "h264",
            "acodec": "aac",
        })
        self.assertEqual(1, len(result["formats"]))
        self.assertEqual("direct", result["formats"][0]["format_id"])
        self.assertEqual("bin", result["formats"][0]["extension"])
        self.assertTrue(result["formats"][0]["available"])

    def test_top_level_direct_url_without_codec_metadata_remains_selectable(self):
        result = BRIDGE._media_info({
            "url": "https://example.com/download?id=123",
            "ext": "bin",
        })
        self.assertEqual(1, len(result["formats"]))
        self.assertEqual("unknown", result["formats"][0]["video_codec"])

    def test_engine_format_without_codec_metadata_remains_selectable(self):
        result = BRIDGE._media_info({
            "formats": [{
                "format_id": "direct-mp4",
                "url": "https://example.com/video.mp4",
                "ext": "mp4",
            }],
        })
        self.assertEqual("unknown", result["formats"][0]["video_codec"])

    def test_audio_track_with_missing_codec_metadata_is_preserved(self):
        result = BRIDGE._media_info({
            "formats": [
                {
                    "format_id": "audio",
                    "url": "https://example.com/audio.m4a",
                    "ext": "m4a",
                    "vcodec": "none",
                    "acodec": None,
                },
                {
                    "format_id": "video",
                    "url": "https://example.com/video.mp4",
                    "ext": "mp4",
                    "vcodec": "h264",
                    "acodec": "none",
                },
            ],
        })
        self.assertEqual("none", result["formats"][0]["video_codec"])
        self.assertEqual("unknown", result["formats"][0]["audio_codec"])
        self.assertEqual("h264", result["formats"][1]["video_codec"])
        self.assertEqual("none", result["formats"][1]["audio_codec"])

    def test_top_level_audio_url_keeps_audio_track_identity(self):
        result = BRIDGE._media_info({
            "url": "https://example.com/audio.m4a",
            "ext": "m4a",
            "vcodec": "none",
            "acodec": None,
        })
        self.assertEqual("none", result["formats"][0]["video_codec"])
        self.assertEqual("unknown", result["formats"][0]["audio_codec"])

    def test_image_kind_triggers_gallery_supplement(self):
        payload = self.yt_payload({
            "id": "gif",
            "url": "https://example.com/yt-image.gif",
            "ext": "gif",
            "vcodec": "none",
            "acodec": "none",
        })
        gallery_info = self.gallery_info([
            self.gallery_item("gif-1", "https://example.com/gallery-1.gif", "gif"),
            self.gallery_item("gif-2", "https://example.com/gallery-2.gif", "gif"),
        ])
        with mock.patch.object(BRIDGE, "inspect", return_value=payload), mock.patch.object(
            BRIDGE, "_gallery_info", return_value=gallery_info,
        ) as discover:
            result = json.loads(BRIDGE.inspect_media(self.options))
        discover.assert_called_once_with(self.url, None)
        self.assertEqual("yt-dlp + gallery-dl", result["engine"])
        self.assertEqual("GIF", result["kind"])
        self.assertEqual(3, len(result["items"]))

    def test_direct_image_found_by_both_engines_is_not_duplicated(self):
        payload = self.yt_payload({
            "id": "photo",
            "url": "https://example.com/photo.png",
            "ext": "png",
            "vcodec": "none",
            "acodec": "none",
        })
        gallery_info = self.gallery_info([
            self.gallery_item("photo", "https://example.com/photo.png", "png"),
        ])
        with mock.patch.object(BRIDGE, "inspect", return_value=payload), mock.patch.object(
            BRIDGE, "_gallery_info", return_value=gallery_info,
        ):
            result = json.loads(BRIDGE.inspect_media(self.options))
        self.assertEqual("IMAGE", result["kind"])
        self.assertEqual(1, len(result["items"]))
        self.assertEqual("https://example.com/photo.png", result["items"][0]["url"])

    def test_silent_video_with_multiple_gallery_items_keeps_video_kind(self):
        yt_info = {
            "id": "123",
            "title": "video",
            "webpage_url": self.url,
            "ext": "mp4",
            "formats": [{
                "format_id": "silent",
                "url": "https://example.com/silent.mp4",
                "ext": "mp4",
                "vcodec": "h264",
                "acodec": "none",
            }],
        }
        gallery_info = self.gallery_info([
            self.gallery_item("1", "https://example.com/1.gif", "gif"),
            self.gallery_item("2", "https://example.com/2.gif", "gif"),
        ])
        with mock.patch.object(BRIDGE, "inspect", return_value=self.yt_payload(yt_info)), mock.patch.object(
            BRIDGE, "_gallery_info", return_value=gallery_info,
        ):
            result = json.loads(BRIDGE.inspect_media(self.options))
        self.assertEqual("VIDEO", result["kind"])
        self.assertEqual(2, len(result["items"]))

    def test_complete_yt_dlp_result_does_not_wait_for_gallery(self):
        payload = self.yt_payload({
            "formats": [{
                "format_id": "video",
                "url": "https://example.com/video.mp4",
                "ext": "mp4",
                "vcodec": "h264",
                "acodec": "aac",
            }],
        })
        gallery_info = self.gallery_info([self.gallery_item("1", "https://example.com/1.png", "png")])
        gallery_started = threading.Event()
        release = threading.Event()
        gallery_done = threading.Event()

        def slow_gallery(*_):
            gallery_started.set()
            try:
                release.wait(5)
                return gallery_info
            finally:
                gallery_done.set()

        def slow_inspect(_):
            # Let gallery-dl start first so this verifies that a running
            # gallery future is abandoned instead of awaited.
            self.assertTrue(gallery_started.wait(1))
            return payload

        results = []
        with mock.patch.object(BRIDGE, "inspect", side_effect=slow_inspect), mock.patch.object(
            BRIDGE, "_gallery_info", side_effect=slow_gallery,
        ):
            worker = threading.Thread(
                target=lambda: results.append(json.loads(BRIDGE.inspect_media(self.options))),
            )
            worker.start()
            try:
                worker.join(1)
                self.assertFalse(worker.is_alive(), "inspect_media waited for gallery-dl")
                self.assertEqual("yt-dlp", results[0]["engine"])
            finally:
                release.set()
                worker.join(2)
                self.assertTrue(gallery_done.wait(2))

    @staticmethod
    def yt_payload(info):
        return json.dumps(BRIDGE._media_info(info), ensure_ascii=False)

    @staticmethod
    def gallery_item(item_id, url, extension):
        return {
            "id": item_id,
            "url": url,
            "extension": extension,
            "title": item_id,
            "thumbnail": None,
            "width": 640,
            "height": 480,
            "size_bytes": 1234,
        }

    def gallery_info(self, items):
        first = items[0]
        return {
            "id": first["id"],
            "title": "gallery title",
            "webpage_url": self.url,
            "extractor": "gallery",
            "uploader": None,
            "thumbnail": first["thumbnail"],
            "duration": None,
            "is_live": False,
            "kind": "GALLERY" if len(items) > 1 else ("GIF" if first["extension"] == "gif" else "IMAGE"),
            "direct_url": first["url"] if len(items) == 1 else None,
            "extension": first["extension"],
            "engine": "gallery-dl",
            "items": items,
            "formats": [],
        }


if __name__ == "__main__":
    unittest.main()
