"""Offline controls for the fixed smoke fixture. No JVM or SDK required."""

import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("neo262_smoke", Path(__file__).with_name("smoke_runner.py"))
smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(smoke)


def ledger(negative=False):
    rules = []
    for suffix, count in smoke.COUNTS.items():
        amount = 0 if negative else count
        rules.append(dict(ruleId=smoke.PREFIX + suffix, registered=True, changes=amount,
                          accepted=amount, hiddenChanges=0, fallbacks=0,
                          refused=int(negative and suffix == "registry.items")))
    refusals = [dict(ruleId=smoke.PREFIX + "registry.items", file=smoke.PROBE,
                     line=20, reason="Unproven registration timing")] if negative else []
    row = {"pass": "NeoForge 26.2 to Fabric 26.2", "status": "ran", "rules": rules,
           "errors": [], "skipped": [], "fallbacks": [], "refusals": refusals}
    return {"route": smoke.ROUTE, "dryRun": False, "passes": [row]}


class SmokeChecks(unittest.TestCase):
    def test_exact_counts_and_registration(self):
        smoke.verify_ledger(ledger())
        self.assertEqual(14, len(smoke.COUNTS))
        self.assertEqual(41, sum(smoke.COUNTS.values()))
        for suffix in ("event.commands", "event.client", "event.lifecycle", "registry.items", "entrypoint"):
            for key, value in (("accepted", 0), ("changes", 0), ("registered", False),
                               ("hiddenChanges", 1), ("fallbacks", 1)):
                with self.subTest(rule=suffix, key=key), self.assertRaises(ValueError):
                    data = ledger()
                    rules = data["passes"][0]["rules"]
                    next(r for r in rules if r["ruleId"] == smoke.PREFIX + suffix)[key] = value
                    smoke.verify_ledger(data)
        for duplicate in (True, False):
            data = ledger()
            rules = data["passes"][0]["rules"]
            if duplicate:
                rules.append(rules[0])
            else:
                rules.pop()
            with self.assertRaises(ValueError):
                smoke.verify_ledger(data)

    def test_early_read_requires_specific_atomic_refusal(self):
        smoke.verify_ledger(ledger(True), early_read=True)
        for change in ("accepted", "file", "ruleId", "missing", "positive"):
            data = ledger(change != "positive")
            row = data["passes"][0]
            if change == "accepted":
                row["rules"][0]["accepted"] = 1
            elif change == "missing":
                row["refusals"].clear()
            elif change != "positive":
                row["refusals"][0][change] = "other"
            with self.subTest(change=change), self.assertRaises(ValueError):
                smoke.verify_ledger(data, early_read=True)

    def test_pre_event_fixture_calls_accessor_before_listener(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(smoke.shutil, "copy2"):
            root = Path(folder)
            smoke.project(root, smoke.SOURCE, early_read=True)
            code = (root / smoke.PROBE).read_text(encoding="utf-8")
            self.assertIn("ITEMS.register(bus);\n        observed = item();\n        NeoForge.", code)
            self.assertIn("private Item item() { return GEM.get(); }", code)

    def test_intact_class_names_do_not_prove_calls_or_bodies(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            package = root / "src/main/java/probe"
            for name, code in smoke.EXPECTED_SOURCES.items():
                smoke.write(package / (name + ".java"), code)
            smoke.verify_sources(root)
            for name, old, new in (
                ("ProbeFabricModInitializer", "new Probe();", ""),
                ("Probe", "GEM = net.minecraft.core.Registry.register", "// GEM = net.minecraft.core.Registry.register"),
                ("Probe", "SERVER_STARTED", "SERVER_STOPPED"),
                ("Probe", "this::onStarted", "this::other"),
                ("Probe", "return GEM;", "return null;"),
                ("Probe", "public Probe() {", "public Probe() { observed = item();"),
                ("Probe", "observed = item();", ""),
                ("CommandsHook", 'event.register(Commands.literal("portcheck"));', ""),
                ("CommandsHookFabricSubscriber", "CommandsHook::registerCommands", "CommandsHook::other"),
                ("ClientFabricSubscriber", "END_CLIENT_TICK", "START_CLIENT_TICK"),
                ("Client", "ticks++;", ""),
            ):
                original = smoke.EXPECTED_SOURCES[name]
                self.assertIn(old, original)
                path = package / (name + ".java")
                path.write_text(original.replace(old, new), encoding="utf-8")
                with self.subTest(name=name, mutation=old), self.assertRaises(ValueError):
                    smoke.verify_sources(root)
                path.write_text(original, encoding="utf-8")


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
                        components={"route": dict(jar="components/route.jar", routes=[smoke.ROUTE])},
                        files={k: hashlib.sha256(v).hexdigest() for k, v in files.items()})

            def write_zip():
                with zipfile.ZipFile(archive, "w") as out:
                    for name, content in files.items():
                        out.writestr(name, content)
                    out.writestr("components.lock.json", json.dumps(lock))

            write_zip()
            argv = ["runner", "--distribution", str(archive), "--route", smoke.ROUTE,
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
                    sdk = root / "cache" / (smoke.ROUTE + "-" + key) / "sdk.json"
                    sdk.parent.mkdir(parents=True)
                    sdk.write_text("{}")
                    Path(cmd[cmd.index("--report") + 1]).write_text("REPORT")
                    Path(cmd[cmd.index("--rule-report") + 1]).write_text("{}")
                    project = Path(cmd[cmd.index("--out") + 1])
                    jars = project / "build/libs"
                    jars.mkdir(parents=True)
                    with zipfile.ZipFile(jars / "target.jar", "w") as jar:
                        jar.writestr("fabric.mod.json", json.dumps({"entrypoints": {
                            "main": ["probe.ProbeFabricModInitializer", "probe.CommandsHookFabricSubscriber"],
                            "client": ["probe.ClientFabricSubscriber"]}}))
                        for name in smoke.EXPECTED_SOURCES:
                            jar.writestr("probe/" + name + ".class", b"x")
                elif cmd[1] == "port":
                    self.assertIn("--offline", cmd)
                    Path(cmd[cmd.index("--rule-report") + 1]).write_text("{}")
                    return smoke.subprocess.CompletedProcess(cmd, 1)
                return smoke.subprocess.CompletedProcess(cmd, 0)

            stack.enter_context(patch.object(smoke.subprocess, "run", side_effect=run))
            for name in ("verify_ledger", "verify_sources", "build"):
                stack.enter_context(patch.object(smoke, name))
            smoke.main()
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
                smoke.distribution_args()
            self.assertFalse((warm / "proof.json").exists())
            files["core/modporter.jar"] = b"tampered"
            write_zip()
            argv[-3] = str(root)
            argv[-1] = str(root / "proof.json")
            with self.assertRaisesRegex(ValueError, "Changed ZIP entry"):
                smoke.distribution_args()


if __name__ == "__main__":
    unittest.main()
