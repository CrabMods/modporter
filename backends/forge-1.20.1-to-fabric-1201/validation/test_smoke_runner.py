"""Offline controls for the exact smoke fixture and structured producer evidence."""
import copy
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("forge1201_smoke", Path(__file__).with_name("smoke_runner.py"))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


class RuleReportTest(unittest.TestCase):
    def test_icon_requires_exact_filename_and_png_bytes(self):
        with zipfile.ZipFile(io.BytesIO(), "w") as archive:
            descriptor = {"icon": runner.ICON}
            with self.assertRaises(RuntimeError):
                runner.verify_icon(archive, descriptor)
            archive.writestr(runner.ICON, runner.PNG)
            self.assertEqual(hashlib.sha256(runner.PNG).hexdigest(), runner.verify_icon(archive, descriptor))
            for wrong in ({}, {"icon": runner.ICON.lower()}, {"icon": {"1": runner.ICON}}):
                with self.assertRaises(RuntimeError):
                    runner.verify_icon(archive, wrong)
        with zipfile.ZipFile(io.BytesIO(), "w") as archive:
            archive.writestr(runner.ICON, runner.PNG[:-1])
            with self.assertRaises(RuntimeError):
                runner.verify_icon(archive, descriptor)

    def setUp(self):
        rules = [dict(ruleId=name, registered=True, changes=changes, accepted=accepted, hiddenChanges=0,
                      fallbacks=0, refused=0) for name, (changes, accepted) in runner.EXPECTED.items()]
        self.step = {"pass": runner.PASS, "status": "ran", "errors": [], "skipped": [], "refusals": [],
                     "fallbacks": [], "rules": rules}
        self.report = dict(schemaVersion=1, route=runner.ROUTE, dryRun=False, passes=[self.step])

    def check(self, **kwargs):
        runner.verify_report(json.dumps(self.report), **kwargs)

    def test_exact_route_pass_and_apply_mode(self):
        self.check()
        self.assertEqual(14, len(self.step["rules"]))
        for obj, key, value in [(self.report, "schemaVersion", True), (self.report, "route", "wrong"),
                                (self.report, "dryRun", True), (self.report, "passes", [self.step] * 2),
                                (self.step, "status", "NOT_APPLICABLE"), (self.step, "pass", "other")]:
            with self.subTest(key=key):
                old, obj[key] = obj[key], value
                with self.assertRaises(ValueError):
                    self.check()
                obj[key] = old

    def test_blocking_or_unaccounted_outcomes(self):
        for key in ("errors", "skipped", "refusals", "fallbacks"):
            self.step[key] = ["blocked"]
            with self.assertRaises(ValueError):
                self.check()
            self.step[key] = []
        rules = self.step["rules"]
        for row in rules:
            for key in ("hiddenChanges", "refused", "fallbacks", "changes", "accepted", "registered"):
                old = row[key]
                row[key] = False if key == "registered" else (0 if old else 1)
                with self.assertRaises(ValueError):
                    self.check()
                row[key] = old
        rules[-1] = copy.copy(rules[0])
        with self.assertRaises(ValueError):
            self.check()

    def test_duplicate_keys_at_any_depth_and_non_numbers(self):
        for raw in ('{"x":1,"x":1}', '{"passes":[{"rules":[{"a":1,"\\u0061":2}]}]}', '{"bad":NaN}'):
            with self.assertRaises(ValueError):
                runner.read_json(raw)
        self.step["rules"][0]["changes"] = False
        with self.assertRaises(ValueError):
            self.check()

    def test_refusal_requires_relative_probe_and_zero_mutations(self):
        file = "src/main/java/example/Unmapped.java"
        self.step["refusals"] = [dict(ruleId="forge2fabric.scope", file=file, line=1,
                                      reason="Fabric target rejected: unmapped")]
        for rule in self.step["rules"]:
            rule.update(changes=0, accepted=0, refused=int(rule["ruleId"] == "forge2fabric.scope"))
        self.check(refusal_file=file)
        with self.assertRaises(ValueError):
            self.check(refusal_file="/scratch/" + file)
        self.step["rules"][0]["accepted"] = 1
        with self.assertRaises(ValueError):
            self.check(refusal_file=file)


class DistributionContractTest(unittest.TestCase):
    def test_public_zip_cold_port_offline_reuse_and_receipt(self):
        import hashlib
        import json
        import os
        import sys
        import zipfile
        from contextlib import ExitStack
        from unittest.mock import patch

        with tempfile.TemporaryDirectory() as tmp, ExitStack() as stack:
            root = Path(tmp).resolve()
            archive, work = root / "components.zip", root / "work"
            work.mkdir()
            result = work / "result.json"
            files = {key: key.encode() for key in ("modporter", "modporter.cmd", "core/modporter.jar",
                                                  "sdk/scripts/zip_sdk.py", "components/route.jar")}
            lock = dict(format=1, api=1, version="test",
                        components={"route": dict(jar="components/route.jar", routes=[runner.ROUTE])},
                        files={k: hashlib.sha256(v).hexdigest() for k, v in files.items()})

            def write_zip():
                with zipfile.ZipFile(archive, "w") as out:
                    for name, content in files.items():
                        out.writestr(name, content)
                    out.writestr("components.lock.json", json.dumps(lock))

            write_zip()
            argv = ["runner", "--distribution", str(archive), "--route", runner.ROUTE,
                    "--work", str(work), "--result", str(result)]
            stack.enter_context(patch.object(sys, "argv", argv))
            stack.enter_context(patch.dict(os.environ, dict(MODPORTER_SDK_CACHE=str(root / "cache"),
                                MODPORTER_GATE_JAVA_17_HOME=str(root), GRADLE_USER_HOME=str(root))))
            calls = []

            def run(cmd, **kwargs):
                calls.append(cmd)
                if cmd[1] == "port" and "--offline" not in cmd:
                    self.assertEqual(cmd[0].parent, work / "dist")
                    self.assertNotIn("--sdk-lock", cmd)
                    key = hashlib.sha256(json.dumps(lock).encode()).hexdigest()[:16]
                    sdk = root / "cache" / (runner.ROUTE + "-" + key) / "sdk.json"
                    sdk.parent.mkdir(parents=True)
                    sdk.write_text("{}")
                    Path(cmd[cmd.index("--report") + 1]).write_text("REPORT")
                    Path(cmd[cmd.index("--rule-report") + 1]).write_text("{}")
                    project = Path(cmd[cmd.index("--out") + 1])
                    jars = project / "build/libs"
                    jars.mkdir(parents=True)
                    with zipfile.ZipFile(jars / "target.jar", "w") as jar:
                        jar.writestr("fabric.mod.json", json.dumps({"icon": runner.ICON,
                                     "entrypoints": {"main": ["A"], "client": ["B"]}}))
                        jar.writestr(runner.ICON, runner.PNG)
                        for name in ("A", "B"):
                            jar.writestr(name + ".class", b"x")
                elif cmd[1] == "port":
                    self.assertIn("--offline", cmd)
                    Path(cmd[cmd.index("--rule-report") + 1]).write_text("{}")
                    return runner.subprocess.CompletedProcess(cmd, 1)
                return runner.subprocess.CompletedProcess(cmd, 0)

            stack.enter_context(patch.object(runner.subprocess, "run", side_effect=run))
            stack.enter_context(patch.object(runner, "verify_report", return_value={"rules": []}))
            runner.main()
            self.assertEqual(["port", "sdk"], [cmd[1] for cmd in calls[:2]])
            self.assertEqual("--offline", calls[1][-1])
            proof = json.loads(result.read_bytes())
            self.assertTrue(proof["passed"])
            self.assertEqual(hashlib.sha256(archive.read_bytes()).hexdigest(), proof["producer"])
            self.assertTrue((work / proof["project"]).is_dir())
            self.assertTrue((work / proof["report"]).is_file())
            self.assertTrue(zipfile.is_zipfile(work / proof["built"][0]))
            warm = root / "warm"
            warm.mkdir()
            argv[-3] = str(warm)
            argv[-1] = str(warm / "proof.json")
            with self.assertRaisesRegex(ValueError, "cold route"):
                runner.distribution_args()
            self.assertFalse((warm / "proof.json").exists())
            files["core/modporter.jar"] = b"tampered"
            write_zip()
            argv[-3] = str(root)
            argv[-1] = str(root / "proof.json")
            with self.assertRaisesRegex(ValueError, "Changed ZIP entry"):
                runner.distribution_args()


class ProjectionContractTest(unittest.TestCase):
    def test_projection_excludes_synthetic_package_and_module_info_classes(self):
        import sys
        from unittest.mock import patch

        scripts_dir = str(Path(__file__).resolve().parents[3] / "scripts")
        if scripts_dir not in sys.path:
            sys.path.insert(0, scripts_dir)
        import prepare_crossloader1201 as prep

        inter_cls = {"a": "net/minecraft/class_1", "b": "net/minecraft/class_2", "c": "net/minecraft/class_3"}
        inter_mem = {("a", "m", "m1", "()V"): "method_1"}
        yarn_cls = {
            "net/minecraft/class_1": "net/minecraft/item/Item",
            "net/minecraft/class_2": "net/minecraft/unused/packageinfo/PackageInfo1",
            "net/minecraft/class_3": "net/minecraft/unused/module-info",
        }
        yarn_mem = {("net/minecraft/class_1", "m", "method_1", "()V"): "use"}
        official_rows = [
            "net.minecraft.world.item.Item -> a:",
            "    1:1:void use() -> m1",
            "net.minecraft.advancements.package-info -> b:",
            "net.minecraft.module-info -> c:",
        ]
        with patch.object(prep, "tiny", side_effect=[(inter_cls, inter_mem), (yarn_cls, yarn_mem)]), \
                patch.object(prep, "official", return_value=official_rows):
            table = prep.projection()
        self.assertIn("c\tnet/minecraft/item/Item\tnet/minecraft/world/item/Item", table)
        self.assertIn("\tm\t()V\tuse\tuse", table)
        self.assertNotIn("package-info", table)
        self.assertNotIn("PackageInfo1", table)
        self.assertNotIn("module-info", table)


if __name__ == "__main__":
    unittest.main()
