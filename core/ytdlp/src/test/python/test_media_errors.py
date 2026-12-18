import importlib.util
import json
from pathlib import Path
import unittest


BRIDGE_PATH = Path(__file__).parents[2] / "main" / "python" / "volumen_bridge.py"
SPEC = importlib.util.spec_from_file_location("volumen_bridge", BRIDGE_PATH)
BRIDGE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BRIDGE)


class MediaErrorTests(unittest.TestCase):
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
