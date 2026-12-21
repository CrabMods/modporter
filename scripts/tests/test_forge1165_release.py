import json
from pathlib import Path
from copy import deepcopy
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from release_scope import verify_forge1165_publication, verify_forge1165_suite


class Forge1165ReleaseChecks(unittest.TestCase):
    def setUp(self):
        root = Path(__file__).resolve().parents[2]
        self.data = json.loads((root / "docs/verification-0.5.9-forge1165.json").read_bytes())
        self.digest = self.data["producerSha256"]

    def test_inventory_and_limits(self):
        verify_forge1165_publication(self.data, self.digest, "v0.5.9")
        self.assertNotIn("mystcraft", {r["id"] for r in self.data["cases"]})
        self.assertIn("mystcraft", {r["id"] for r in self.data["priorFailures"]})
        self.assertTrue(all("logLines" in r for r in self.data["cases"]))

    def test_prepared_inputs_and_fixtures_do_not_inflate_coverage(self):
        rows = {row["id"]: row for row in self.data["cases"]}
        original = next(row for row in self.data["priorFailures"] if row["id"] == "mystcraft" and row["producerSha256"] == self.digest)
        prepared = next(row for row in self.data["preparedInputs"] if row["id"] == "mystcraft-prepared")
        self.assertNotIn(prepared["id"], rows)
        self.assertNotIn(self.data["dimensionIsolation"]["id"], rows)
        self.assertEqual(original["source"], prepared["source"])
        self.assertNotEqual(original["inventorySha256"], prepared["inventorySha256"])
        self.assertNotEqual(original["conversionKey"], prepared["conversionKey"])
        self.assertRegex(prepared["patchSha256"], r"^[a-f0-9]{64}$")
        self.assertEqual([rows["lookingglass"]["testedPayload"]], prepared["dependencyPayloads"])
        self.assertEqual(len(rows), self.data["totals"]["fresh"] + self.data["totals"]["reused"])
        self.assertEqual([rows["openmodslib"]["testedPayload"]], rows["openblocks"]["dependencyPayloads"])

    def test_no_publication_for_incomplete_world_or_repaired_input(self):
        for path, bad in (
            (("excluded",), [{"id": "blocked"}]),
            (("unresolved",), ["unknown world"]),
            (("priorFailures",), []),
            (("preparedInputs", 0, "serverInitial"), "failed"),
            (("preparedInputs", 0, "serverReopen"), "not-run"),
            (("preparedInputs", 0, "client"), "not-run"),
            (("preparedInputs", 0, "patchSha256"), ""),
            (("preparedInputs", 0, "populatedChunks", "serverInitial"), 0),
            (("dimensionIsolation", "regionSha256"), ["a" * 64] * 2),
            (("dimensionIsolation", "overworldUnchanged"), False),
            (("dimensionIsolation", "reopened"), False),
            (("cases", 0, "diagnostics", "loot"), 1),
            (("cases", 0, "diagnostics", "lifecycle"), 1),
        ):
            data = deepcopy(self.data)
            obj = data
            for key in path[:-1]:
                obj = obj[key]
            obj[path[-1]] = bad
            with self.subTest(field=path), self.assertRaises(ValueError):
                verify_forge1165_publication(data, self.digest, "v0.5.9")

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
