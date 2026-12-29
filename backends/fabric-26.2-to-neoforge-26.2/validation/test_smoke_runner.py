"""Offline receipt controls. No Java process, Gradle, SDK or network required."""
import hashlib
import json
from pathlib import Path
import re
import tempfile
import unittest
import zipfile

import smoke_runner as smoke


class SmokeEvidenceTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)

    def ledger(self):
        activity = dict(smoke.FIXTURE_MINIMUM)
        activity.update({"entrypoint.generate-mod-bootstrap": 1, "build.moddev-gradle": 3,
                         "metadata.neoforge-mods-toml": 1, "validate.no-residual-fabric-apis": 0})
        passes = []
        for i, (name, ids) in enumerate(zip(smoke.PASSES, smoke.OWNERS)):
            rules = []
            for key in sorted(ids | (set(activity) if i == 3 else set())):
                changes = activity.get(key, 0) if i == 3 else 0
                rules.append(dict(ruleId=smoke.PREFIX + key, changes=changes, registered=True,
                                  accepted=changes + int(key == "validate.no-residual-fabric-apis"),
                                  hiddenChanges=0, refused=0, fallbacks=0))
            passes.append(dict(pass_name=name, status="ran", errors=[], skipped=[], refusals=[], fallbacks=[], rules=rules))
            passes[-1]["pass"] = "Fabric 26.2 -> NeoForge 26.2 " + passes[-1].pop("pass_name")
        md = "**Mode**: APPLIED\n**Total skipped**: 0\n**Total errors**: 0\n**Total changes**: " + str(sum(activity.values()))
        return md, dict(schemaVersion=1, route=smoke.ROUTE_ID, dryRun=False, passes=passes)

    def test_fixture_command_is_executable(self):
        project = self.root / "fixture"
        smoke._write_smoke_fixture(project, Path(__file__).resolve().parents[3])
        source = next(project.rglob("SmokeFabric262Mod.java")).read_text(encoding="utf-8")
        self.assertIn('dispatcher.register(Commands.literal("smokefabric262").executes(ctx -> 1));', source)

    def test_registration_matches_component(self):
        component = Path(__file__).resolve().parents[1]
        files = component / "src/main/kotlin/com/modporter/rules/fabric262toneoforge262"
        constants = dict(re.findall(r'const val (\w+) = "fabric262-neo262\.([^"]+)"',
                                    (files / "FabricToNeo262Contracts.kt").read_text(encoding="utf8")))
        self.assertEqual(34, len(constants))
        for i, name in enumerate(("Api", "EntrypointAndBridge", "BuildAndMetadata", "Validation")):
            source = (files / f"FabricToNeo262{name}Pass.kt").read_text(encoding="utf8")
            self.assertIn('override val name = "Fabric 26.2 -> NeoForge 26.2 ' + smoke.PASSES[i] + '"', source)
            block = source.split("override val registeredRuleIds = setOf(", 1)[1].split(")", 1)[0]
            self.assertEqual(smoke.OWNERS[i], {constants[k] for k in re.findall(r"FabricToNeo262RuleIds\.(\w+)", block)})

    def test_ledger_is_mandatory_and_fail_closed(self):
        md, good = self.ledger()
        smoke._check_reports(md, json.dumps(good).encode(), True)
        for change in (
            lambda r: r.update(route="other"),
            lambda r: r.update(dryRun=True),
            lambda r: r["passes"].pop(),
            lambda r: r["passes"].reverse(),
            lambda r: r["passes"][1].update(status="NOT_APPLICABLE"),
            lambda r: r["passes"][1].update(refusals=[{}]),
            lambda r: r["passes"][0].update(fallbacks=[{}]),
            lambda r: r["passes"][0]["rules"][0].update(fallbacks=1),
            lambda r: r["passes"][0]["rules"][0].update(refused=1),
            lambda r: r["passes"][0]["rules"][0].update(hiddenChanges=1),
            lambda r: r["passes"][2]["rules"].pop(),
            lambda r: r["passes"][3]["rules"][0].update(accepted=0),
            lambda r: r.update(extra=r"Z:\private\canary"),
        ):
            _, report = self.ledger()
            change(report)
            with self.assertRaises(ValueError):
                smoke._check_reports(md, json.dumps(report).encode(), True)
        for suffix in ("\n/tmp/canary", "\nsecret=canary", "\n**Total errors**: 1"):
            with self.assertRaises(ValueError):
                smoke._check_reports(md + suffix, json.dumps(good).encode(), True)

    def test_no_registry_activity_cannot_be_hidden_by_clean_totals(self):
        md, report = self.ledger()
        rule = next(row for row in report["passes"][-1]["rules"]
                    if row["ruleId"] == smoke.PREFIX + "api.registry-register")
        report["passes"][-1]["rules"].remove(rule)
        header, total = md.rsplit(" ", 1)
        with self.assertRaisesRegex(ValueError, "api.registry-register"):
            smoke._check_reports(header + " " + str(int(total) - 1), json.dumps(report).encode(), True)

    def test_duplicate_json_and_machine_locations_are_not_receipts(self):
        md, report = self.ledger()
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            smoke._check_reports(md, b'{"dryRun":true,' + json.dumps(report).encode()[1:], True)
        for value in ("~/private", "%USERPROFILE%/private", "$HOME/private", "file:///tmp/private",
                      r"\\host\share", r"D:\private\input"):
            with self.assertRaises(ValueError):
                smoke._safe({"built": [value]})

    def test_replaced_producer_or_lock_is_rejected(self):
        jar, lock = self.root / "tool.jar", self.root / "sdk.lock"
        for file in (jar, lock):
            jar.write_bytes(b"producer")
            lock.write_bytes(b"lock")
            expected = smoke._sha256(jar), smoke._sha256(lock)
            smoke._verify_inputs(jar, lock, expected)
            file.write_bytes(b"changed")
            with self.assertRaises(ValueError):
                smoke._verify_inputs(jar, lock, expected)

    def test_single_inspected_production_jar(self):
        libs = self.root.resolve() / "build/libs"
        libs.mkdir(parents=True)
        jar = libs / "mod.jar"
        with zipfile.ZipFile(jar, "w") as archive:
            archive.writestr("META-INF/neoforge.mods.toml", "metadata")
            archive.writestr("example/modporter_neoforge/ModporterNeoForgeBootstrap.class", "bootstrap")
        (libs / "mod-sources.jar").write_bytes(b"ignored")
        self.assertEqual((jar, hashlib.sha256(jar.read_bytes()).hexdigest()), smoke._inspect_artifact(self.root.resolve(), False))
        with self.assertRaises(ValueError):
            smoke._inspect_artifact(self.root.resolve(), True)
        (libs / "second.jar").write_bytes(jar.read_bytes())
        with self.assertRaises(ValueError):
            smoke._inspect_artifact(self.root.resolve(), False)


if __name__ == "__main__":
    unittest.main()
