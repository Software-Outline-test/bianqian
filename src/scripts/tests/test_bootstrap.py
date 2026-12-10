import importlib.util
from pathlib import Path
import tempfile
import unittest

SCRIPTS = Path(__file__).resolve().parents[1]


def module(name):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / (name + ".py"))
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


env = module("initialize_env")
gradle = module("bootstrap_gradle")


class BootstrapTest(unittest.TestCase):
    def root(self, directory):
        root = Path(directory)
        (root / "server").mkdir()
        (root / "server" / ".env.example").write_text("AI_MODEL_API_KEY=\nAI_GATEWAY_TOKEN=\n", encoding="utf-8")
        return root

    def test_independent_checkouts_receive_different_credentials(self):
        with tempfile.TemporaryDirectory() as first, tempfile.TemporaryDirectory() as second:
            a, b = self.root(first), self.root(second)
            self.assertTrue(env.initialize(a))
            self.assertTrue(env.initialize(b))
            self.assertNotEqual((a / "server/.env").read_bytes(), (b / "server/.env").read_bytes())
            self.assertIn("AI_MODEL_API_KEY=\n", (a / "server/.env").read_text())

    def test_existing_private_configuration_is_preserved(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.root(directory)
            text = "AI_MODEL_API_KEY=synthetic-test-only\nAI_GATEWAY_TOKEN=synthetic-test-only\n"
            path = root / "server/.env"
            path.write_text(text, encoding="utf-8")
            self.assertFalse(env.initialize(root))
            self.assertEqual(text, path.read_text())

    def test_blank_quoted_token_is_initialized_without_changing_model_key(self):
        with tempfile.TemporaryDirectory() as directory:
            root = self.root(directory)
            path = root / "server/.env"
            path.write_text('AI_MODEL_API_KEY=synthetic-test-only\nAI_GATEWAY_TOKEN=""\n')
            self.assertTrue(env.initialize(root))
            self.assertIn("AI_MODEL_API_KEY=synthetic-test-only", path.read_text())
            self.assertFalse(env.initialize(root))

    def test_wrong_gradle_archive_is_rejected_before_extraction(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "src"
            root.mkdir()
            archive = root / "invalid.zip"
            archive.write_bytes(b"synthetic wrong archive")
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                gradle.bootstrap(root, archive)
            self.assertFalse((root.parent / "work/tools/gradle-9.3.1").exists())

    def test_wrapper_checksum_matches_bootstrap(self):
        properties = (SCRIPTS.parent / "gradle/wrapper/gradle-wrapper.properties").read_text()
        self.assertIn("distributionSha256Sum=" + gradle.SHA256, properties)


if __name__ == "__main__":
    unittest.main()
