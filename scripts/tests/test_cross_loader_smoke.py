"""Exercise the real gate/runner boundary without launching a JVM or preparing an SDK."""
import hashlib
import json
import os
import zipfile
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import cross_loader_smoke as smoke
import standalone_release_gate as gate
import release_scope
import zip_sdk


class SmokeBoundaryTests(unittest.TestCase):
    def test_helper_changes_select_installed_cross_loader_smokes(self):
        catalog = gate.components.load(ROOT)
        expected = {pair for pair, (route, _) in gate.component_runners().items()
                    if route in zip_sdk.CROSS_LOADER}
        for name in ("cross_loader_smoke.py", "cross_loader_sdk.py"):
            actual = release_scope.smoke_routes(catalog, [], ["scripts/" + name])
            self.assertEqual({tuple(pair) for pair in actual}, expected)

    def test_wrong_cache_entry_fails_before_receipt(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            wrong = root / "another" / "sdk.json"
            wrong.parent.mkdir()
            wrong.write_text("{}")
            (root / "components.lock.json").write_text("{}")
            with patch.dict(os.environ, MODPORTER_SDK_CACHE=str(root)), patch.object(subprocess, "run") as run:
                run.return_value.stdout = str(wrong)
                with self.assertRaisesRegex(ValueError, "Wrong offline SDK"):
                    smoke.offline_lock(root / "modporter", [], "route", root, "yarn")

    def test_gate_arguments_and_public_cache_round_trip(self):
        checked = set()
        for pair, (route, runner) in gate.component_runners().items():
            if route not in zip_sdk.CROSS_LOADER:
                continue
            checked.add(route)
            with self.subTest(route=route), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp).resolve()
                archive = root / "candidate archive.zip"
                payload = {name: name.encode() for name in ("modporter", "modporter.cmd", "core/modporter.jar",
                                                            "sdk/scripts/zip_sdk.py", "components/test.jar")}
                manifest = json.dumps(dict(format=1, api=1, version="test",
                                           files={k: hashlib.sha256(v).hexdigest() for k, v in payload.items()},
                                           components={"test": dict(jar="components/test.jar", routes=[route])})).encode()
                with zipfile.ZipFile(archive, "w") as dist:
                    dist.writestr("components.lock.json", manifest)
                    for name, data in payload.items():
                        dist.writestr(name, data)
                (root / "release").write_text('JAVA_VERSION="17.0.1"')
                cache = root / "cache"
                key = hashlib.sha256(manifest).hexdigest()[:16]
                fabric = route in zip_sdk.CROSS_LOADER_FABRIC_ROUTES
                expected = "official" if fabric else "yarn"
                lock = cache / f"{route}-{key}-{expected}" / "sdk.json"
                cli = smoke.zip_consumer.launcher(root / "distribution")
                receipt = root / "result.json"
                command = gate.runner_command(runner, archive, route, root, receipt)
                self.assertEqual(command[3:], ["--distribution", archive, "--route", route,
                                               "--work", root, "--result", receipt])
                env = {"MODPORTER_GATE_JAVA_17_HOME": str(root), "GRADLE_USER_HOME": str(root),
                       "MODPORTER_SDK_CACHE": str(cache)}
                calls = []

                def launch(args, **kwargs):
                    if args[1] == "-cp":
                        self.assertIn("org.gradle.wrapper.GradleWrapperMain", args)
                        libs = kwargs["cwd"] / "build/libs"
                        libs.mkdir(parents=True)
                        self.fixture_artifact(libs / "built.jar", pair)
                        return subprocess.CompletedProcess(args, 0)
                    calls.append(args)
                    self.assertEqual(args[0], cli)
                    self.assertNotIn("--sdk-lock", args)
                    self.assertEqual(tuple(args[args.index(flag) + 1] for flag in ("--from", "--to")), pair)
                    if args[1] == "port":
                        self.assertNotIn("--offline", args)
                        self.assertTrue(kwargs["check"])
                        count = sum(getattr(module, "FIXTURE_COUNTS", {}).values())
                        Path(args[args.index("--report") + 1]).write_text(
                            f"**Mode**: APPLIED\n**Total errors**: 0\n**Total skipped**: 0\n"
                            f"- Route: `{route}`\n**Total changes**: {count}\n")
                        Path(args[args.index("--rule-report") + 1]).write_text("{}")
                        lock.parent.mkdir(parents=True)
                        lock.write_text("verified")
                        return subprocess.CompletedProcess(args, 0)
                    self.assertEqual(args[1], "sdk")
                    self.assertIn("--offline", args)
                    if lock.exists():
                        return subprocess.CompletedProcess(args, 0, stdout=str(lock) + "\n")
                    return subprocess.CompletedProcess(args, 1, stderr="No prepared SDK")

                module = zip_sdk.module(Path(runner))
                report_check = "verify_report" if hasattr(module, "verify_report") else "check_rules"
                with patch.dict(os.environ, env), patch.object(sys, "argv", list(map(str, command[2:]))), \
                        patch.object(smoke.zip_consumer, "extract", wraps=smoke.zip_consumer.extract) as extract, \
                        patch.object(subprocess, "run", side_effect=launch), \
                        patch.object(zip_sdk, "validate") as validate, \
                        patch.object(module, report_check) as check_report, \
                        patch.object(module, "check_entrypoints", create=True):
                    module.main()
                    check_report.assert_called_once()
                extract.assert_called_once_with(archive, root / "distribution", zip_sdk.digest(archive))
                validate.assert_called_once_with(lock, route, expected)
                self.assertEqual([x[1] for x in calls], ["sdk"] * (2 if fabric else 1) + ["port", "sdk"])
                if fabric:
                    self.assertEqual([x[-1] for x in calls[:2]], ["official", "yarn"])
                self.assertEqual(calls[-1][-2:], ["--mappings", expected])
                proof = json.loads(receipt.read_bytes())
                self.assertIs(proof["passed"], True)
                self.assertEqual(proof["producer"], zip_sdk.digest(archive))
                self.assertEqual(proof["sdkLock"], zip_sdk.digest(lock))
                self.assertEqual(proof["mappings"], expected)
                self.assertTrue((root / proof["project"]).is_dir())
                self.assertTrue((root / proof["report"]).is_file())
                self.assertTrue(zipfile.is_zipfile(root / proof["built"][0]))
        self.assertTrue(checked)
        self.assertEqual(checked, zip_sdk.CROSS_LOADER & zip_sdk.JDKS.keys())

    @staticmethod
    def fixture_artifact(path, pair):
        # The route suites check report semantics and bytecode separately.
        version = pair[0].split("@")[1]
        with zipfile.ZipFile(path, "w") as jar:
            if pair[1].startswith("fabric@"):
                jar.writestr("fabric.mod.json", json.dumps(dict(
                    id="signal_lamp", version="1.2.3", depends={"minecraft": version},
                    entrypoints={"main": ["Example"], "client": ["Client"]})))
                jar.writestr("Example.class", b"fixture")
                jar.writestr("Client.class", b"fixture")
            else:
                for name in ("Bootstrap", "BootstrapForgeEntry", "ClientHooks"):
                    jar.writestr("org/example/" + name + ".class", b"fixture")
                jar.writestr("pack.mcmeta", json.dumps({"pack": {
                    "pack_format": 8 if version == "1.18.2" else 9,
                    "forge:resource_pack_format": 8, "forge:data_pack_format": 9}}))
                jar.writestr("META-INF/mods.toml",
                             'modLoader="javafml"\nloaderVersion="[43,)"\n[[mods]]\nmodId="route_fixture"\n'
                             '[[dependencies.route_fixture]]\nmodId="minecraft"\nversionRange="[1.19.2]"\n'
                             '[[dependencies.route_fixture]]\nmodId="forge"\nversionRange="[43.5.0,44)"\n')
