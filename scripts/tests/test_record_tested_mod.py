import hashlib
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from record_tested_mod import collect, incorporate
from dimension_fixtures import attach


class RecordedAcceptanceTests(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.catalog = {"schemaVersion": 1, "updatedOn": "2026-12-08", "mods": [
            {"slug": "example", "upstreamUrl": "https://github.com/CrabMods/Example/tree/ba23456e",
             "preparedInputEvidence": {"from": "1.21.1", "to": "26.1.2"}, "routes": [{"from": "1.20.1", "to": "1.21.1"}]}
        ]}

    def evidence(self, name, value):
        path = self.root / name
        raw = json.dumps(value).encode()
        path.write_bytes(raw)
        return {"path": str(path), "sha256": hashlib.sha256(raw).hexdigest()}

    def case(self, *, prepared=False, scope="strict", world_gates=True):
        root = self.root
        original = root / "original"
        original.mkdir(exist_ok=True)
        project = root / "ported"
        project.mkdir(exist_ok=True)
        input_root = root / "prepared" if prepared else original
        input_root.mkdir(exist_ok=True)
        (project / "MODPORTER-PROVENANCE.json").write_text(json.dumps({
            "candidate": {"modId": "example"},
            "generator": {"version": "0.5.3", "jarSha256": "a" * 64},
            "inputPort": {"kind": "generated"} if prepared else None,
            "migration": {"from": "neoforge@1.21.1", "to": "neoforge@26.1.2", "sourceSdkInventorySha256": "e" * 64},
        }), encoding="utf-8")
        lanes = ["server", "gametest"] if scope == "headless" else ["server", "gametest", "client"]
        checks = {name: {"passed": True, "unknownLogFindingCount": 0} for name in lanes}
        if world_gates and "client" in checks:
            checks["client"]["dimensionVisits"] = attach(root, root / "candidate.jar", {}, {})
        acceptance = self.evidence("acceptance.json", {
            "schema": "modporter.neo2612-candidate-strict-checkpoint.v1", "passed": True,
            "modId": "example", "target": "neoforge@26.1.2", "producer": {"sha256": "a" * 64},
            "candidate": {"sha256": "b" * 64}, "directData": {"native": {"loaded": 1}},
            "lanes": checks,
        })
        manifest = self.evidence("manifest.json", {"targetModId": "example", "source": {
            "commit": "c" * 40, "repository": "https://github.com/CrabMods/Example.git"
        }})
        return Path(self.evidence("route-candidate.json", {
            "schema": "modporter.neo2612-route-candidate.v1", "modId": "example", "passed": True,
            "libraryGate": False, "scope": scope,
            "finishedAtUtc": "2026-12-10T01:00:00Z", "producer": {"sha256": "a" * 64},
            "inputRoot": str(input_root), "originalSourceRoot": str(original), "moduleRoot": str(project),
            "steps": {"acceptance": {"passed": True, "result": {"receipt": acceptance}},
                      "expected-content-manifest": {"passed": True, "result": {"manifest": manifest}}},
        })["path"])

    def test_two_source_kinds_are_recorded_without_replacing_historical_proof(self):
        direct = collect(self.case())
        prepared = collect(self.case(prepared=True))
        self.assertEqual(direct["input"]["kind"], "upstream")
        self.assertEqual(prepared["input"]["kind"], "prepared-benchmark")
        self.assertNotIn(str(self.root), json.dumps(direct))
        self.assertEqual(incorporate(self.catalog, direct), "updated")
        self.assertEqual(incorporate(self.catalog, prepared), "updated")
        self.assertEqual(incorporate(self.catalog, direct), "unchanged")
        mod = self.catalog["mods"][0]
        self.assertEqual(len(mod["verifiedRuns"]), 2)
        self.assertEqual(mod["routes"], [{"from": "1.20.1", "to": "1.21.1"}])
        self.assertIn("preparedInputEvidence", mod)

    def test_headless_and_modified_receipts_do_not_generate_a_record(self):
        with self.assertRaisesRegex(ValueError, "full mod acceptance"):
            collect(self.case(scope="headless"))
        ledger = self.case()
        (ledger.parent / "acceptance.json").write_text('{"passed": true}', encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Evidence changed"):
            collect(ledger)

    def test_old_client_smoke_cannot_be_presented_as_current_strict(self):
        with self.assertRaisesRegex(ValueError, "item and creature evidence"):
            collect(self.case(world_gates=False))

    def test_historical_full_scope_is_still_readable(self):
        self.assertEqual(collect(self.case(scope="full"))["status"], "strict")

    def test_new_site_row_requires_a_readable_public_revision(self):
        record = collect(self.case())
        empty = {"schemaVersion": 1, "updatedOn": "2026-12-08", "mods": []}
        self.assertEqual(incorporate(empty, record), "unlisted")
        with patch("record_tested_mod.public_revision", return_value=False):
            with self.assertRaisesRegex(ValueError, "unavailable without authentication"):
                incorporate(empty, record, add_public_entry=True)
        with patch("record_tested_mod.public_revision", return_value=True):
            self.assertEqual(incorporate(empty, record, add_public_entry=True), "updated")
        self.assertEqual(empty["mods"][0]["verifiedRuns"], [record])


if __name__ == "__main__":
    unittest.main()
