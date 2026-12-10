from pathlib import Path
import json
import sys
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from standalone_release_gate import ROUTES, verify_release_route_coverage
from verify_legacy_rule_scope import BACKEND, findings


class LegacyRuleScopeTest(unittest.TestCase):
    def test_detects_project_identity_and_replay_without_rejecting_api_contract(self):
        with tempfile.TemporaryDirectory() as scratch:
            repo = Path(scratch)
            source = repo / BACKEND / "kotlin"
            source.mkdir(parents=True)
            (source / "Generic.kt").write_text(
                'val api = "cofh.api.energy.IEnergyReceiver"\n'
                'val dependency = "BuildCraft|Core"\n',
                encoding="utf-8",
            )
            self.assertEqual([], list(findings(repo)))
            (source / "Generic.kt").write_text(
                'val owner = "src/main/java/com/piepenguin/rfwindmill/RFWindmill.java"\n',
                encoding="utf-8",
            )
            (source / "target.tsv").write_text("a synthetic inventory", encoding="utf-8")
            (source / "Direction.kt").write_text(
                'val option = "--legacy-replay-rules"\n', encoding="utf-8",
            )
            self.assertCountEqual(
                ["Direction.kt:1: exact project replay", "Generic.kt:1: benchmark mod identity",
                 "target.tsv: project replay inventory"],
                [hit.rsplit("/", 1)[-1] for hit in findings(repo)],
            )

    def test_research_fixtures_are_outside_production(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            production = root / BACKEND / "kotlin"
            production.mkdir(parents=True)
            fixture = production.parent.parent / "test"
            fixture.mkdir()
            (fixture / "Windmill.kt").write_text('"rfwindmill"', encoding="utf-8")
            self.assertEqual([], list(findings(root)))


class StandaloneRouteCoverageTest(unittest.TestCase):
    def test_gate_rejects_enabled_route_without_cold_verification(self):
        with tempfile.TemporaryDirectory() as scratch:
            plan = [{"from": source, "to": target, "status": "AVAILABLE"} for source, target, _, _ in ROUTES]
            extra = {"from": "forge@1.7.10", "to": "forge@1.8.9", "status": "PLANNED"}
            jar = Path(scratch) / "candidate.jar"
            with ZipFile(jar, "w") as candidate:
                candidate.writestr("routes/migrations.json", json.dumps([*plan, extra]))
            verify_release_route_coverage(jar)

            extra["status"] = "EXPERIMENTAL"
            with ZipFile(jar, "w") as candidate:
                candidate.writestr("routes/migrations.json", json.dumps([*plan, extra]))
            with self.assertRaisesRegex(RuntimeError, "No standalone coverage for forge@1.7.10"):
                verify_release_route_coverage(jar)


if __name__ == "__main__":
    unittest.main()
