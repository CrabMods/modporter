import io
import json
import sys
import unittest
import zipfile
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import check_components as checks
import ci_scope as ci
import components
import release_scope as release


class ScopeTest(unittest.TestCase):
    def test_fabric_readers_select_both_steps_without_rebuilding_the_jar(self):
        catalog = components.load(ROOT)
        for path in ("scripts/verify_fabric_runtime_evidence.py", "scripts/audit_fabric_diagnostics.py"):
            plan = checks.plan([path], catalog)
            self.assertEqual(set(checks.native_routes(plan)),
                             {"fabric-1.20.1-to-fabric-1.21.1", "fabric-1.21.1-to-fabric-26.1.2"})
            self.assertEqual(plan["tasks"], [])
            self.assertIn("test_fabric_runtime_evidence.py", plan["python"])
            self.assertTrue(ci.unchanged_package([path]))

    def test_fabric_release_cannot_substitute_an_unrelated_hop_or_incomplete_lanes(self):
        suite = json.loads((ROOT / "docs/verification-0.5.12-fabric.json").read_bytes())

        def verify(data):
            release.verify_fabric_publication(data, suite["producerSha256"], "v0.5.12", set(release.FABRIC_PLANS))

        verify(suite)
        for change in ("producer", "plan", "previous", "namespace", "restart", "logs", "omitted", "input"):
            with self.subTest(change=change):
                data = json.loads(json.dumps(suite))
                route = data["routes"][1]
                case = route["cases"][1]
                lanes = case["lanes"]
                if change == "producer":
                    data["producerSha256"] = "a" * 64
                elif change == "plan":
                    route["sourcePlanSha256"] = "b" * 64
                elif change == "previous":
                    case["previousHop"]["portedInventorySha256"] = "c" * 64
                elif change == "namespace":
                    next(lane for lane in lanes if lane.get("worldContentNamespace"))["worldContentNamespace"] = "other"
                elif change == "restart":
                    lanes.pop(1)
                elif change == "logs":
                    lanes[1]["gameLogSha256"] = lanes[0]["gameLogSha256"]
                elif change == "omitted":
                    route["cases"].pop(0)
                else:
                    route["cases"][0]["inputRevision"] = "e" * 40
                with self.assertRaises(ValueError):
                    verify(data)

    def test_validation_and_smoke_do_not_launch_unrelated_games(self):
        catalog = components.load(ROOT)
        route = "forge-1.16.5-to-forge-1.18.2"
        for path in ["scripts/run_forge1182_world.py", "scripts/verify_forge1182_world.py",
                     "scripts/forge1182_probe/mod/Probe.java", "scripts/forge1182_case_stage.py"]:
            plan = checks.plan([path], catalog)
            self.assertEqual(checks.native_routes(plan), [route])
            self.assertEqual(plan["scans"], ["forge1182"])
            self.assertEqual(plan["tasks"], [])
            self.assertIn("test_forge1182_world.py", plan["python"])
            self.assertTrue(ci.unchanged_package([path]))
        route1201 = "forge-1.19.2-to-forge-1.20.1"
        for path in ["scripts/run_forge1201_world.py", "scripts/verify_forge1201_world.py",
                     "scripts/verify_forge1201_rule_scope.py",
                     "scripts/forge1201_probe/mod/Probe.java", "scripts/forge1201_case_stage.py"]:
            plan = checks.plan([path], catalog)
            self.assertEqual(checks.native_routes(plan), [route1201])
            self.assertEqual(plan["scans"], ["forge1201"])
            self.assertEqual(plan["tasks"], [])
            self.assertIn("test_forge1201_rule_scope.py", plan["python"])
            self.assertIn("test_forge1201_world.py", plan["python"])
            self.assertTrue(ci.unchanged_package([path]))
        route1192_backport = "forge-1.20.1-to-forge-1.19.2"
        for path in ["scripts/run_forge1192_backport_world.py", "scripts/verify_forge1192_backport_world.py",
                     "scripts/verify_forge1192_backport_rule_scope.py",
                     "scripts/verify_forge1192_backport_inputs.py",
                     "scripts/build_forge1192_backport_world_probe.py",
                     "scripts/forge1192_backport_probe/mod/Probe.java"]:
            plan = checks.plan([path], catalog)
            self.assertEqual(checks.native_routes(plan), [route1192_backport])
            self.assertEqual(plan["scans"], ["forge1192_backport"])
            self.assertEqual(plan["tasks"], [])
            self.assertIn("test_forge1192_backport_inputs.py", plan["python"])
            self.assertIn("test_forge1192_backport_rule_scope.py", plan["python"])
            self.assertIn("test_forge1192_backport_world.py", plan["python"])
            self.assertTrue(ci.unchanged_package([path]))
        for fwd_path in ["scripts/run_forge1192_world.py", "scripts/verify_forge1192_world.py"]:
            self.assertEqual(checks.validation_owners(fwd_path), {"forge-1.18.2-to-forge-1.19.2"})
        self.assertNotIn(route1192_backport, checks.native_routes(checks.plan(["scripts/run_forge1192_world.py"], catalog)))
        downstream = "neoforge-1.21.1-to-neoforge-26.1.2"
        plan = checks.plan([f"backends/{downstream}/src/main/kotlin/Change.kt"], catalog)
        self.assertEqual(len(plan["smoke"]), 2)
        self.assertEqual(checks.native_routes(plan), [downstream])
        gate = checks.plan(["scripts/standalone_release_gate.py"], catalog)
        self.assertEqual(gate["tasks"], [])
        self.assertEqual(checks.native_routes(gate), [])
        self.assertIn("test_legacy_rule_scope.py", gate["python"])

    def test_only_a_version_bump_skips_migration(self):
        old = 'version = "0.5.8"\nplugins {}\n'
        new = old.replace("0.5.8", "0.5.9")
        self.assertTrue(release.version_only(old, new))
        self.assertFalse(release.version_only(old, new + "apply(plugin)\n"))
        self.assertFalse(release.version_only(old, 'plugins {}\n'))
        self.assertFalse(release.version_only(old, old))
        self.assertFalse(ci.unchanged_package(["build.gradle.kts"]))

    def test_package_requires_explicitly_non_production_changes(self):
        self.assertTrue(ci.unchanged_package(["README.md", "docs/tested-mods.json",
                                              "backends/demo/src/test/Test.kt",
                                              "scripts/standalone_release_gate.py"]))
        for path in ["scripts/components.py", "scripts/component_distribution.py", "LICENSE",
                     "shared/compat/src/main/Template.kt", "backends/demo/component.json",
                     "backends/demo/validation/embedded.ps1", "engine/src/main/Service.kt", "unknown"]:
            self.assertFalse(ci.unchanged_package(["README.md", path]))

    def test_only_a_passed_dispatch_on_this_branch_and_ancestry_qualifies(self):
        sha = "a" * 40
        row = dict(id=3, head_sha=sha, path=".github/workflows/ci.yml", event="workflow_dispatch",
                   head_branch="feature", conclusion="success", head_repository={"full_name": "org/repo"})
        with patch.object(ci.subprocess, "run") as run:
            run.return_value.returncode = 0
            for key, value in [("head_sha", "bad"), ("head_branch", "other"), ("conclusion", "failure"),
                               ("path", "wrong.yml"), ("event", "pull_request"), ("head_repository", None)]:
                self.assertIsNone(ci.successful_ancestor([dict(row, **{key: value})], "org/repo", "feature", "HEAD"))
            run.assert_not_called()
            self.assertEqual(ci.successful_ancestor([row], "org/repo", "feature", "HEAD"), row)
            run.return_value.returncode = 1
            self.assertIsNone(ci.successful_ancestor([row], "org/repo", "feature", "HEAD"))

    def test_checks_only_run_advances_unit_base_without_hiding_earlier_zip(self):
        earlier = {"id": 1, "head_sha": "a" * 40}
        checks_only = {"id": 2, "head_sha": "b" * 40}
        with patch.object(ci, "git", return_value="c" * 40), \
                patch.object(ci, "dispatches", return_value=[checks_only, earlier]), \
                patch.object(ci, "successful_ancestor", side_effect=lambda rows, *_: next(rows, None)), \
                patch.object(ci.subprocess, "check_output", return_value=b"docs/file.md\0") as diff, \
                patch.object(ci, "restore", side_effect=[FileNotFoundError(), None]) as restore:
            self.assertEqual(ci.select("ubuntu", "", "owner/repo", "release", True), ("b" * 40, False))
            self.assertEqual([c.args[1] for c in restore.call_args_list], [2, 1])
            self.assertEqual(diff.call_args.args[0][-2:], ["a" * 40, "c" * 40])

    def test_new_dispatch_uses_last_success_and_respects_checks_only(self):
        prior = {"id": 99, "head_sha": "a" * 40}
        with patch.object(ci, "git", return_value="b" * 40), \
                patch.object(ci, "successful_ancestor", side_effect=lambda rows, *_: next(rows, None)), \
                patch.object(ci, "dispatches", return_value=[prior]), \
                patch.object(ci.subprocess, "check_output", return_value=b"docs/file.md\0") as diff, \
                patch.object(ci, "restore") as restore:
            args = ("ubuntu", "", "org/repo", "feature", True)
            self.assertEqual(ci.select(*args, checks_only=True), (prior["head_sha"], False))
            restore.assert_not_called()
            self.assertEqual(ci.select(*args), (prior["head_sha"], False))
            restore.assert_called_once_with("org/repo", 99, "ubuntu")
            restore.side_effect = FileNotFoundError()
            self.assertEqual(ci.select(*args), (prior["head_sha"], True))
            diff.return_value = b"backends/example/src/main/Service.kt\0"
            restore.reset_mock()
            self.assertEqual(ci.select(*args), (prior["head_sha"], True))
            restore.assert_not_called()

    def test_pull_request_uses_merge_base_without_reading_artifacts(self):
        with patch.object(ci, "git", side_effect=["new", "base"]) as git, patch.object(ci, "gh") as gh:
            self.assertEqual(ci.select("ubuntu", "dest", "repo", "branch", False), ("base", False))
            git.assert_called_with("merge-base", "dest", "new")
            gh.assert_not_called()

    def test_restored_zip_checks_workflow_digest_archive_checksum_and_embedded_files(self):
        def pack(files):
            stream = io.BytesIO()
            with zipfile.ZipFile(stream, "w") as target:
                for name, value in files.items():
                    target.writestr(name, value)
            return stream.getvalue()
        name = "modporter-1.2.3-components.zip"
        def attempt(root, tamper=False, corrupt=False, expired=False, bad_checksum=False):
            files = {k:b"cli" for k in ["modporter", "modporter.cmd", "core/modporter.jar", "sdk/scripts/zip_sdk.py"]}
            lock = json.dumps(dict(api=1, format=1, version="1.2.3", components={},
                                   files={k:sha256(v).hexdigest() for k,v in files.items()}))
            if tamper:
                files["modporter"] = b"changed"
            archive = pack({"components.lock.json": lock, **files})
            digest = "0"*64 if bad_checksum else sha256(archive).hexdigest()
            bundle = pack({name:archive, name+".sha256":f"{digest}  {name}"})
            artifacts = [dict(id=1, name="modporter-components-ubuntu", expired=expired,
                              digest="sha256:" + sha256(bundle).hexdigest())]
            responses = [json.dumps(dict(artifacts=artifacts)), b"wrong" if corrupt else bundle]
            with patch.object(ci, "gh", side_effect=responses):
                ci.restore("owner/repo", 1, "ubuntu", root)
            return archive
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "build.gradle.kts").write_text('version = "1.2.3"\n')
            with self.assertRaises(FileNotFoundError):
                attempt(root, expired=True)
            with self.assertRaisesRegex(ValueError, "digest"):
                attempt(root, corrupt=True)
            with self.assertRaisesRegex(ValueError, "checksum"):
                attempt(root, bad_checksum=True)
            with self.assertRaisesRegex(ValueError, "Changed ZIP entry"):
                attempt(root, tamper=True)
            self.assertFalse((root / "build").exists())
            archive = attempt(root)
            self.assertEqual((root / "build/distributions" / name).read_bytes(), archive)
            self.assertFalse((root / "build/libs").exists())

    def test_forge1192_validation_ownership_and_ci_rule_scope_steps(self):
        catalog = components.load(ROOT)
        route = "forge-1.18.2-to-forge-1.19.2"
        for path in [
            "scripts/run_forge1192_world.py",
            "scripts/verify_forge1192_world.py",
            "scripts/forge1192_diagnostic_audit.py",
            "scripts/prepare_forge1192_sdk.py",
            "scripts/forge1192_case_stage.py",
            "scripts/verify_forge1192_rule_scope.py",
        ]:
            plan = checks.plan([path], catalog)
            self.assertEqual(checks.native_routes(plan), [route], path)
            self.assertEqual(plan["scans"], ["forge1192"], path)
            self.assertEqual(plan["tasks"], [], path)
            self.assertEqual(ci.unchanged_package([path]), path != "scripts/prepare_forge1192_sdk.py", path)
        ci_text = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        self.assertIn("contains(fromJSON(steps.scope.outputs.scans), 'forge1192')", ci_text)
        self.assertIn("python -B scripts/verify_forge1192_rule_scope.py\n", ci_text)
        self.assertIn("forge1192", checks.SCANS.values())
        distribution = (ROOT / "scripts/component_distribution.py").read_text(encoding="utf-8")
        self.assertIn("for route, scan in SCANS.items()", distribution)
        self.assertIn('f"scripts/verify_{scan}_rule_scope.py", "--jar", str(path)', distribution)

    def test_neo1211_backport_rule_scope_and_ci_wiring(self):
        catalog = components.load(ROOT)
        route = "neoforge-1.21.1-to-forge-1.20.1"
        plan = checks.plan(["scripts/verify_neo1211_backport_rule_scope.py"], catalog)
        self.assertEqual(checks.native_routes(plan), [route])
        self.assertEqual(plan["scans"], ["neo1211_backport"])
        self.assertEqual(plan["tasks"], [])
        self.assertIn("test_neo1211_to_forge1201_backport.py", plan["python"])
        self.assertIn("test_neo1211_backport_rule_scope.py", plan["python"])
        self.assertIn("test_neo1211_backport_publication.py", plan["python"])
        self.assertTrue(ci.unchanged_package(["scripts/verify_neo1211_backport_rule_scope.py"]))
        ci_text = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        self.assertIn("contains(fromJSON(steps.scope.outputs.scans), 'neo1211_backport')", ci_text)
        self.assertIn("python -B scripts/verify_neo1211_backport_rule_scope.py\n", ci_text)
        self.assertIn("neo1211_backport", checks.SCANS.values())
        distribution = (ROOT / "scripts/component_distribution.py").read_text(encoding="utf-8")
        self.assertIn("for route, scan in SCANS.items()", distribution)
        self.assertIn('f"scripts/verify_{scan}_rule_scope.py", "--jar", str(path)', distribution)

    def test_forge1122_backport_distribution_scan(self):
        catalog = components.load(ROOT)
        route = "forge-1.16.5-to-forge-1.12.2"
        for path in [f"backends/{route}/src/main/kotlin/Change.kt", "scripts/verify_forge1122_backport_rule_scope.py"]:
            plan = checks.plan([path], catalog)
            self.assertEqual(checks.native_routes(plan), [route])
            self.assertEqual(plan["scans"], ["forge1122_backport"])
            self.assertIn("test_forge1122_backport_rule_scope.py", plan["python"])
        ci = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        self.assertIn("contains(fromJSON(steps.scope.outputs.scans), 'forge1122_backport')", ci)
        self.assertIn("python -B scripts/verify_forge1122_backport_rule_scope.py\n", ci)
        self.assertNotIn("verify_forge1122_backport_rule_scope.py --jar", ci)
        distribution = (ROOT / "scripts/component_distribution.py").read_text(encoding="utf-8")
        self.assertIn("for route, scan in SCANS.items()", distribution)
        self.assertIn("path = zip_consumer.backend(folder, route)", distribution)
        self.assertIn('f"scripts/verify_{scan}_rule_scope.py", "--jar", str(path)', distribution)
