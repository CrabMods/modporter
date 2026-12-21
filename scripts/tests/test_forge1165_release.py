import json
from pathlib import Path
from copy import deepcopy
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from release_scope import verify_forge1165_suite


class Forge1165ReleaseChecks(unittest.TestCase):
    def setUp(self):
        root = Path(__file__).resolve().parents[2]
        self.data = json.loads((root / "docs/verification-0.5.9-forge1165.json").read_bytes())
        self.digest = self.data["producerSha256"]

    def test_inventory_and_limits(self):
        verify_forge1165_suite(self.data, self.digest, "v0.5.9")
        self.assertNotIn("mystcraft", {r["id"] for r in self.data["cases"]})
        self.assertIn("mystcraft", {r["id"] for r in self.data["excluded"]})
        self.assertTrue(any(r["logLines"]["ERROR"] for r in self.data["cases"]))

    def test_bad_binding_and_partial_results(self):
        with self.assertRaises(ValueError):
            verify_forge1165_suite(self.data, "0" * 64, "v0.5.9")
        for field, bad in (("testedPayload", "0" * 64), ("reopenedBlocks", -1), ("clientInputs", []),
                           ("nativeEvidenceSha256", ""), ("runtimeKey", "wrong")):
            altered = deepcopy(self.data)
            altered["cases"][0][field] = bad
            with self.subTest(field=field), self.assertRaises(ValueError):
                verify_forge1165_suite(altered, self.digest, "v0.5.9")
        self.data["cases"].pop()
        with self.assertRaises(ValueError):
            verify_forge1165_suite(self.data, self.digest, "v0.5.9")
