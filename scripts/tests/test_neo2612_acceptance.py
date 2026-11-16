import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest


SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
spec = importlib.util.spec_from_file_location("neo2612_acceptance", SCRIPTS / "verify_neo2612_acceptance.py")
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)


class BoundArtifactTests(unittest.TestCase):
    def test_nested_artifacts_are_rehashed_and_size_checked(self):
        with tempfile.TemporaryDirectory(prefix="modporter-native-audit-") as temporary:
            p = Path(temporary) / "trace.json"
            p.write_text('{"passed":true}', encoding="utf-8")
            record = audit.artifact(p)
            audit.verify_records({"scenarios": [{"artifacts": [record]}]})
            record["bytes"] += 1
            with self.assertRaisesRegex(ValueError, "Changed size"):
                audit.verify_records({"nested": [record]})

    def test_changed_payload_with_original_size_is_refused(self):
        with tempfile.TemporaryDirectory(prefix="modporter-native-audit-") as temporary:
            p = Path(temporary) / "framebuffer.bin"
            p.write_bytes(b"original")
            record = audit.artifact(p)
            p.write_bytes(b"replaced")
            with self.assertRaisesRegex(ValueError, "Changed evidence"):
                audit.verify_records({"screenshots": [record]})

    def test_missing_bound_artifact_is_refused(self):
        with tempfile.TemporaryDirectory(prefix="modporter-native-audit-") as temporary:
            p = Path(temporary) / "missing.png"
            with self.assertRaisesRegex(ValueError, "Missing or linked"):
                audit.verify_records({"path": str(p), "sha256": "0" * 64})


if __name__ == "__main__":
    unittest.main()
