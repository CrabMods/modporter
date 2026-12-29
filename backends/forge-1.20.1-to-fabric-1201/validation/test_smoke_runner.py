"""Offline controls for the exact smoke fixture and structured producer evidence."""
import copy
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

spec = importlib.util.spec_from_file_location("forge1201_smoke", Path(__file__).with_name("smoke_runner.py"))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)

spec = importlib.util.spec_from_file_location(
    "prepare_crossloader1201", Path(__file__).resolve().parents[3] / "scripts/prepare_crossloader1201.py")
prep = importlib.util.module_from_spec(spec)
spec.loader.exec_module(prep)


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
    ALIAS = "net/minecraft/unused/packageinfo/PackageInfo"
    ITEM_TABLE = ("tiny\t2\t0\tyarn\tmojang\n"
                  "c\tnet/minecraft/item/Item\tnet/minecraft/world/item/Item\n"
                  "\tm\t()V\tuse\tactivate\n")

    @staticmethod
    def archive(namespaces, rows):
        data = io.BytesIO()
        with zipfile.ZipFile(data, "w") as jar:
            jar.writestr("mappings/mappings.tiny", "\n".join(["tiny\t2\t0\t" + namespaces, *rows]))
        return data.getvalue()

    def project(self, official, intermediary, yarn):
        # Keep a real method after the containers to check owner reset and nonempty output.
        inter = self.archive("official\tintermediary", [
            *intermediary, "c\ta\tnet/minecraft/class_1", "\tm\t()V\tm1\tmethod_1"])
        named = self.archive("intermediary\tnamed", [
            *yarn, "c\tnet/minecraft/class_1\tnet/minecraft/item/Item", "\tm\t()V\tmethod_1\tuse"])
        rows = [*official, "net.minecraft.world.item.Item -> a:", "    1:1:void activate() -> m1"]
        with patch.object(prep, "download", side_effect=[inter, named]), \
                patch.object(prep, "official", return_value=rows):
            return prep.projection()

    def test_projection_excludes_synthetic_package_and_module_info_classes(self):
        table = self.project(
            ["net.minecraft.first.package-info -> b:", "# comment", "",
             "net.minecraft.second.package-info -> c:", "net.minecraft.module-info -> d:",
             "net.minecraft.third.package-info -> e:"],
            ["c\tb\tnet/minecraft/class_2", "c\tc\tnet/minecraft/class_3",
             "c\td\tnet/minecraft/class_4", "c\te\tnet/minecraft/class_5"],
            [f"c\tnet/minecraft/class_2\t{self.ALIAS}2", f"c\tnet/minecraft/class_3\t{self.ALIAS}3",
             "c\tnet/minecraft/class_4\tnet/minecraft/module-info",
             "c\tnet/minecraft/class_5\tnet/minecraft/third/package-info"])
        self.assertEqual(self.ITEM_TABLE, table)

    def test_package_alias_requires_matching_intermediary_id(self):
        with self.assertRaisesRegex(ValueError, "Mismatched Yarn package-info ID"):
            self.project(["net.minecraft.first.package-info -> b:"], ["c\tb\tnet/minecraft/class_2"],
                         [f"c\tnet/minecraft/class_2\t{self.ALIAS}1"])

    def test_alias_normalization_is_limited_to_the_pinned_yarn_build(self):
        owner, target = "net/minecraft/class_2", self.ALIAS + "2"
        namespaces = "intermediary\tnamed"
        jar = self.archive(namespaces, [f"c\t{owner}\t{target}"])
        version, pin = "1.20.1+build.10", "5444b470f35b892862908bb27314c0b5b325369fd60896d8d809e635d5371bea"
        for artifact, build, digest, expected in (
                ("yarn", version, pin, target + "/package-info"),
                ("intermediary", version, pin, target),
                ("yarn", "1.20.1+build.11", pin, target),
                ("yarn", version, "0" * 64, target)):
            with self.subTest(artifact=artifact, build=build, digest=digest), \
                    patch.object(prep, "download", return_value=jar):
                self.assertEqual(({owner: expected}, {}), prep.tiny(artifact, build, digest, namespaces))

    def test_package_alias_lookalikes_remain_ordinary_classes(self):
        for target in (self.ALIAS + "2Extra", self.ALIAS + "2$Inner", "net/minecraft/item/PackageInfo2"):
            with self.subTest(target=target):
                table = self.project(["net.minecraft.Real -> b:"], ["c\tb\tnet/minecraft/class_2"],
                                     [f"c\tnet/minecraft/class_2\t{target}"])
                self.assertIn(f"c\t{target}\tnet/minecraft/Real", table.splitlines())

    def test_missing_container_mapping_at_either_hop_is_rejected(self):
        for inter in ([], ["c\tb\tnet/minecraft/class_2"]):
            with self.subTest(inter=inter), self.assertRaisesRegex(ValueError, "Missing container mapping"):
                self.project(["net.minecraft.first.package-info -> b:"], inter, [])

    def test_container_kind_and_both_sides_must_agree(self):
        for real, target in (("package-info", "net/minecraft/Real"), ("Real", "net/minecraft/package-info"),
                             ("Real", self.ALIAS + "2"), ("package-info", "net/minecraft/module-info"),
                             ("module-info", "net/minecraft/package-info")):
            with self.subTest(real=real, target=target), \
                    self.assertRaisesRegex(ValueError, "Mismatched container mapping"):
                self.project([f"net.minecraft.{real} -> b:"], ["c\tb\tnet/minecraft/class_2"],
                             [f"c\tnet/minecraft/class_2\t{target}"])

    def test_duplicate_yarn_container_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "Duplicate Yarn container"):
            self.project(["net.minecraft.first.package-info -> b:", "net.minecraft.second.package-info -> c:"],
                         ["c\tb\tnet/minecraft/class_2", "c\tc\tnet/minecraft/class_3"],
                         ["c\tnet/minecraft/class_2\tnet/minecraft/package-info",
                          "c\tnet/minecraft/class_3\tnet/minecraft/package-info"])

    def test_duplicate_mojang_container_is_rejected(self):
        for duplicate in ("net.minecraft.first.package-info -> c:", "net.minecraft.second.package-info -> b:"):
            with self.subTest(duplicate=duplicate), self.assertRaisesRegex(ValueError, "Ambiguous Mojang class"):
                self.project(["net.minecraft.first.package-info -> b:", duplicate],
                             ["c\tb\tnet/minecraft/class_2"], [f"c\tnet/minecraft/class_2\t{self.ALIAS}2"])

    def test_two_containers_cannot_share_an_intermediary_id(self):
        with self.assertRaisesRegex(ValueError, "Duplicate Yarn container"):
            self.project(["net.minecraft.first.package-info -> b:", "net.minecraft.second.package-info -> c:"],
                         ["c\tb\tnet/minecraft/class_2", "c\tc\tnet/minecraft/class_2"],
                         [f"c\tnet/minecraft/class_2\t{self.ALIAS}2"])

    def test_malformed_member_under_package_alias_is_rejected_before_parsing(self):
        with self.assertRaisesRegex(ValueError, "Unexpected member under excluded container"):
            self.project(["net.minecraft.first.package-info -> b:", "    malformed member"],
                         ["c\tb\tnet/minecraft/class_2"], [f"c\tnet/minecraft/class_2\t{self.ALIAS}2"])

    def test_unindented_members_cannot_reset_container_ownership(self):
        for line in ("int count -> probeR2f", "void run() -> probeR2m",
                     "int count -> probeR2f:", "run() -> probeR2m:", "Item[] -> a2:",
                     "Item -> a2", "Item -> a2 -> a3:", "Item -> a 2:", "Item -> a():",
                     "Item -> a[]:", "-> a2:", "Item -> :"):
            with self.subTest(line=line), self.assertRaisesRegex(ValueError, "Invalid Mojang class header"):
                self.project(["net.minecraft.first.package-info -> b:", line],
                             ["c\tb\tnet/minecraft/class_2"], [f"c\tnet/minecraft/class_2\t{self.ALIAS}2"])

    def test_excluded_containers_reject_members_in_each_tiny_hop(self):
        for kind, target in (("package-info", self.ALIAS + "2"), ("package-info", "net/minecraft/package-info"),
                             ("module-info", "net/minecraft/module-info")):
            for hop in ("Intermediary", "Yarn"):
                for member in ("\tf\tI\tf\tcount", "\tm\t()V\tm\trun"):
                    with self.subTest(target=target, hop=hop, member=member), \
                            self.assertRaisesRegex(ValueError, f"Unexpected {hop} member under excluded container"):
                        inter = ["c\tb\tnet/minecraft/class_2"]
                        yarn = [f"c\tnet/minecraft/class_2\t{target}"]
                        (inter if hop == "Intermediary" else yarn).append(member)
                        self.project([f"net.minecraft.{kind} -> b:"], inter, yarn)

    def test_excluded_containers_cannot_hide_members(self):
        for kind in ("package-info", "module-info"):
            for member in ("    int field -> f", "\t1:1:void run() -> m"):
                with self.subTest(kind=kind, member=member), \
                        self.assertRaisesRegex(ValueError, "Unexpected member under excluded container"):
                    self.project([f"net.minecraft.{kind} -> b:", "", "# comment", member],
                                 ["c\tb\tnet/minecraft/class_2"], [f"c\tnet/minecraft/class_2\tnet/minecraft/{kind}"])


if __name__ == "__main__":
    unittest.main()
