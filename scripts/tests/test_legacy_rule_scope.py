from pathlib import Path
import json
import os
import sys
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import standalone_release_gate as gate
from standalone_release_gate import ROUTES, component_runners, verify_release_route_coverage
from verify_legacy_rule_scope import BACKEND, findings, packaged_findings


class LegacyRuleScopeTest(unittest.TestCase):
    def test_java_8_source_exposed_to_isolated_gradle_for_java_17_target(self):
        selected = {("forge@1.16.5", "forge@1.18.2")}
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            homes = {"17": root / "jdk17", "21": root / "jdk21", "25": root / "jdk25"}
            with self.assertRaisesRegex(RuntimeError, "--java-8"):
                gate.selected_toolchains(selected, homes, None)
            jdk = root / "jdk8"
            (jdk / "bin").mkdir(parents=True)
            exe = jdk / "bin" / ("java.exe" if os.name == "nt" else "java")
            exe.touch()
            (jdk / "release").write_text('JAVA_VERSION="1.8.0_472"\n', encoding="utf8")
            configured = gate.selected_toolchains(selected, homes, jdk)
            self.assertEqual(gate.java(configured["8"], "8"), exe.resolve())
            env = gate.cold_environment(root, configured)
            gate.configure_java_toolchains(root, env, configured)
            props = (root / "gradle.properties").read_text(encoding="ascii")
            self.assertIn("MODPORTER_GATE_JAVA_8_HOME", props.splitlines()[0])
            self.assertEqual(env["MODPORTER_GATE_JAVA_8_HOME"], str(jdk.resolve()))
            self.assertIn("org.gradle.java.installations.auto-detect=false", props)
            self.assertNotIn("8", gate.selected_toolchains(
                {("forge@1.20.1", "neoforge@1.21.1")}, homes, None))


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

    def test_checks_packaged_rules_and_compatibility_templates(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            resources = root / BACKEND / "resources/routes/legacy"
            resources.mkdir(parents=True)
            for filename in ("api.rules", "Bridge.jtxt", "index.txt"):
                (resources / filename).write_text("net.minecraft.block.Block\nvswe.production\n", encoding="utf-8")
            self.assertCountEqual(
                ["api.rules:2: benchmark mod identity", "Bridge.jtxt:2: benchmark mod identity",
                 "index.txt:2: benchmark mod identity"],
                [hit.rsplit("/", 1)[-1] for hit in findings(root)],
            )

    def test_checks_shipped_aliases_including_scala_and_runtime_class_literals(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            source = root / BACKEND / "scala"
            source.mkdir(parents=True)
            (source / "Rule.scala").write_text('val id = "Tubes"\n', encoding="utf8")
            self.assertEqual(1, len(list(findings(root))))
            jar = root / "candidate.jar"
            with ZipFile(jar, "w") as packaged:
                packaged.writestr("com/modporter/rules/legacy/Rule.class", b"\xca\xfe\0bcadditions\0")
                packaged.writestr("routes/legacy/compat/Renderer.jtxt", "cuchaz-ships")
                packaged.writestr("com/modporter/rules/other/Tests.class", "Tubes")
            self.assertEqual(2, len(list(packaged_findings(jar))))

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
            plan = [
                {"from": source, "to": target, "status": "AVAILABLE"}
                for source, target, _, _ in ROUTES
            ] + [
                {"from": source, "to": target, "status": "EXPERIMENTAL"}
                for source, target in component_runners()
            ]
            extra = {"from": "forge@1.7.10", "to": "forge@1.8.9", "status": "PLANNED"}
            jar = Path(scratch) / "candidate.jar"
            with ZipFile(jar, "w") as candidate:
                candidate.writestr("routes/migrations.json", json.dumps([*plan, extra]))
            self.assertEqual((False, False), verify_release_route_coverage(jar))
            extra["status"] = "EXPERIMENTAL"
            with ZipFile(jar, "w") as candidate:
                candidate.writestr("routes/migrations.json", json.dumps([*plan, extra]))
            self.assertEqual((True, False), verify_release_route_coverage(jar))
            extra_1122 = {"from": "forge@1.8.9", "to": "forge@1.12.2", "status": "EXPERIMENTAL"}
            with ZipFile(jar, "w") as candidate:
                candidate.writestr("routes/migrations.json", json.dumps([*plan, extra, extra_1122]))
            self.assertEqual((True, True), verify_release_route_coverage(jar))
            extra["to"] = "forge@1.9.4"
            with ZipFile(jar, "w") as candidate:
                candidate.writestr("routes/migrations.json", json.dumps([*plan, extra]))
            with self.assertRaisesRegex(RuntimeError, "No standalone coverage for forge@1.7.10"):
                verify_release_route_coverage(jar)


if __name__ == "__main__":
    unittest.main()
