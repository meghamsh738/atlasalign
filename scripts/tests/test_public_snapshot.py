import hashlib
import importlib.util
from pathlib import Path
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "prepare_public_snapshot.py"
SPEC = importlib.util.spec_from_file_location("prepare_public_snapshot", SCRIPT)
module = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(module)


class PublicSnapshotValidationTest(unittest.TestCase):
    def test_selects_connector_sources_and_known_public_binary_assets(self):
        self.assertTrue(module.selected("assistant/atlasalign_assistant.py"))
        self.assertFalse(module.selected("assistant/my-lab-sections.json"))
        self.assertFalse(module.selected("assistant/private-review-notes.md"))
        self.assertTrue(module.selected(
            "atlasalign-plugin/src/main/resources/org/atlasalign/plugin/help/regions.png"))
        self.assertTrue(module.selected(
            "docs/community/media/s40-quickstart/atlasalign-quickstart.mp4"))

    def test_rejects_unreviewed_binary_candidates(self):
        with self.assertRaisesRegex(ValueError, "Unreviewed binary"):
            module.validate_candidate("images/unknown.png", b"\x89PNG\r\n\x1a\n")

    def test_approved_binary_requires_its_frozen_hash(self):
        old = module.PUBLIC_BINARY_SHA256
        payload = b"\x89PNG\r\n\x1a\nfixture"
        module.PUBLIC_BINARY_SHA256 = {
            "images/fixture.bin": hashlib.sha256(payload).hexdigest()
        }
        try:
            module.validate_candidate("images/fixture.bin", payload)
            with self.assertRaisesRegex(ValueError, "binary changed"):
                module.validate_candidate("images/fixture.bin", payload + b" changed")
        finally:
            module.PUBLIC_BINARY_SHA256 = old

    def test_rejects_private_machine_paths_in_text(self):
        private_path = "/" + "Users/" + "example/slide.tif"
        with self.assertRaisesRegex(ValueError, "Private-location/history"):
            module.validate_candidate("docs/example.md", private_path.encode("utf-8"))


if __name__ == "__main__":
    unittest.main()
