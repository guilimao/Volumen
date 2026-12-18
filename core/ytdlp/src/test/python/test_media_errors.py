import importlib.util
import json
from pathlib import Path
import sys
import types
import unittest


BRIDGE_PATH = Path(__file__).parents[2] / "main" / "python" / "volumen_bridge.py"
SPEC = importlib.util.spec_from_file_location("volumen_bridge", BRIDGE_PATH)
BRIDGE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BRIDGE)


class MediaErrorTests(unittest.TestCase):
    def test_events_and_cancellation_use_the_kotlin_package(self):
        package = types.ModuleType("dev.volumen.ytdlp")
        events = []

        class EventBridge:
            @staticmethod
            def emit(payload):
                events.append(payload)

        class Cancellation:
            @staticmethod
            def isCancelled(token):
                return token == "cancelled"

        package.YtDlpEventBridge = EventBridge
        package.YtDlpCancellation = Cancellation
        previous = sys.modules.get("dev.volumen.ytdlp")
        sys.modules["dev.volumen.ytdlp"] = package
        try:
            BRIDGE._emit({"type": "progress"})
            self.assertEqual(1, len(events))
            self.assertTrue(BRIDGE._cancelled("cancelled"))
            self.assertFalse(BRIDGE._cancelled("active"))
        finally:
            if previous is None:
                sys.modules.pop("dev.volumen.ytdlp", None)
            else:
                sys.modules["dev.volumen.ytdlp"] = previous

    def test_classifies_common_failures(self):
        self.assertEqual(BRIDGE._classify_error("no downloadable media")[0], "NO_MEDIA")
        self.assertEqual(BRIDGE._classify_error("This video is private; sign in")[0], "LOGIN_REQUIRED")
        self.assertEqual(BRIDGE._classify_error("HTTP Error 429: Too Many Requests")[0], "RATE_LIMITED")
        self.assertEqual(BRIDGE._classify_error("Failed to establish a new connection")[0], "NETWORK")

    def test_structured_error_contains_user_message(self):
        with self.assertRaises(RuntimeError) as raised:
            BRIDGE._raise_media_error("NO_MEDIA", "链接中没有可下载的媒体", "technical")
        payload = str(raised.exception).split("VOLUMEN_MEDIA_ERROR:", 1)[1]
        decoded = json.loads(payload)
        self.assertEqual("NO_MEDIA", decoded["code"])
        self.assertIn("没有可下载", decoded["message"])
        self.assertEqual("technical", decoded["details"])


if __name__ == "__main__":
    unittest.main()
