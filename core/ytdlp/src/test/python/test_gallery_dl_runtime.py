import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest


BRIDGE_PATH = Path(__file__).resolve().parents[2] / "main" / "python" / "volumen_bridge.py"


class GalleryDlRuntimeTest(unittest.TestCase):
    def setUp(self):
        spec = importlib.util.spec_from_file_location("volumen_bridge_test", BRIDGE_PATH)
        self.bridge = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.bridge)
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.bundled = self.package(self.root / "bundled", "1.32.22")
        self.first = self.package(self.root / "first", "1.32.23")
        self.second = self.package(self.root / "second", "1.33.0")
        sys.path.insert(0, str(self.bundled))

    def tearDown(self):
        for name in list(sys.modules):
            if name == "gallery_dl" or name.startswith("gallery_dl."):
                del sys.modules[name]
        for path in (self.bundled, self.first, self.second):
            while str(path) in sys.path:
                sys.path.remove(str(path))
        self.temporary.cleanup()

    def test_switches_versions_and_reloads_modules(self):
        first = self.probe(self.first, "1.32.23")
        second = self.probe(self.second, "1.33.0")
        self.assertEqual("1.32.23", first["version"])
        self.assertEqual("1.33.0", second["version"])
        self.assertTrue(first["module_path"].startswith(str(self.first) + os.sep))
        self.assertTrue(second["module_path"].startswith(str(self.second) + os.sep))
        self.assertNotIn(str(self.first), sys.path)
        self.assertEqual(str(self.second), sys.path[0])

    def test_falls_back_to_bundled_runtime(self):
        self.probe(self.first, "1.32.23")
        bundled = self.probe(None, "1.32.22")
        self.assertEqual("1.32.22", bundled["version"])
        self.assertTrue(bundled["module_path"].startswith(str(self.bundled) + os.sep))
        self.assertNotIn(str(self.first), sys.path)

    def test_rejects_a_missing_runtime_directory(self):
        with self.assertRaisesRegex(RuntimeError, "does not exist"):
            self.probe(self.root / "missing", "1.32.23")

    def test_repeated_activation_keeps_config_module_identity(self):
        first = self.bridge._activate_gallery_dl(str(self.bundled))
        second = self.bridge._activate_gallery_dl(str(self.bundled))
        self.assertIs(first, second)

    def probe(self, directory, version):
        return json.loads(self.bridge.probe_gallery_dl(json.dumps({
            "gallery_dl_path": str(directory) if directory else None,
            "expected_version": version,
        })))

    @staticmethod
    def package(root, version):
        package = root / "gallery_dl"
        package.mkdir(parents=True)
        (package / "__init__.py").write_text("", encoding="utf-8")
        (package / "version.py").write_text(
            '__version__ = "{}"\n'.format(version), encoding="utf-8",
        )
        return root


if __name__ == "__main__":
    unittest.main()
