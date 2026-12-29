"""Counterexamples for the packaged fixture report contract. No JVM required."""

import json
from pathlib import Path
import tempfile
import unittest

import smoke_runner as smoke


def sample(refusal=False):
    rules = []
    for name, count in smoke.RULES.items():
        edits = 0 if refusal else count
        rules.append(dict(ruleId=name, registered=True, changes=edits, hiddenChanges=0,
                          accepted=edits, refused=int(refusal and name == smoke.SCOPE), fallbacks=0))
    entry = {"pass": "Fabric 1.20.1 to Forge 1.20.1", "status": "ran", "rules": rules,
             "errors": [], "skipped": [], "fallbacks": [], "refusals": []}
    if refusal:
        entry["refusals"].append(dict(ruleId=smoke.SCOPE, file=smoke.LATE, line=1, reason="Invalid Java"))
    return dict(schemaVersion=1, route=smoke.ROUTE, dryRun=False, requiredWorldGates=["modporter.dimension-visits.v1", "modporter.world-content.v1"], passes=[entry])


class ReportTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.path = Path(work.name) / "rules.json"

    def verify(self, value, **options):
        self.path.write_text(value if isinstance(value, str) else json.dumps(value), encoding="utf-8")
        smoke.verify_report(self.path, **options)

    def test_positive_and_refusal(self):
        self.verify(sample())
        self.verify(sample(True), refusal=True)
        self.verify(dict(sample(True), dryRun=True), refusal=True, dry=True)

    def test_wrong_route_mode_or_pass(self):
        for key, value in (("schemaVersion", True), ("route", "other"), ("dryRun", 0), ("passes", [])):
            with self.assertRaises(ValueError):
                self.verify(dict(sample(), **{key: value}))
        for key, value in (("status", "skipped"), ("pass", "other"), ("skipped", ["x"]),
                           ("errors", ["x"]), ("fallbacks", ["x"]), ("refusals", ["x"])):
            result = sample()
            result["passes"][0][key] = value
            with self.assertRaises(ValueError):
                self.verify(result)

    def test_duplicates_and_missing_rules(self):
        for key in ("route", "rules", "accepted"):
            text = json.dumps(sample()).replace(f'"{key}":', f'"{key}": 0, "{key}":', 1)
            with self.assertRaisesRegex(ValueError, "Duplicate JSON key"):
                self.verify(text)
        for duplicate in (True, False):
            result = sample()
            rules = result["passes"][0]["rules"]
            if duplicate:
                rules.append(rules[0])
            else:
                rules.pop()
            with self.assertRaises(ValueError):
                self.verify(result)

    def test_exact_counters_and_active_ids(self):
        for key, value in (("registered", False), ("ruleId", "other"), ("accepted", 0), ("changes", 0),
                           ("refused", 1), ("hiddenChanges", 1), ("fallbacks", 1), ("fallbacks", False)):
            result = sample()
            active = next(row for row in result["passes"][0]["rules"] if row["changes"])
            active[key] = value
            with self.assertRaises(ValueError):
                self.verify(result)

    def test_refusal_must_be_atomic_and_relative(self):
        for key, value in (("file", "/tmp/project/Last.java"), ("file", "Last.java"),
                           ("reason", "error C:\\Users\\someone\\project"), ("ruleId", "other")):
            result = sample(True)
            result["passes"][0]["refusals"][0][key] = value
            with self.assertRaises(ValueError):
                self.verify(result, refusal=True)
        result = sample(True)
        result["passes"][0]["rules"][0]["changes"] = 1
        with self.assertRaises(ValueError):
            self.verify(result, refusal=True)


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
                    Path(cmd[cmd.index("--report") + 1]).write_text(f"**Total changes**: {sum(smoke.RULES.values())}\n**Total errors**: 0\n**Total skipped**: 0")
                    Path(cmd[cmd.index("--rule-report") + 1]).write_text("{}")
                    project = Path(cmd[cmd.index("--out") + 1])
                    jars = project / "build/libs"
                    jars.mkdir(parents=True)
                    with zipfile.ZipFile(jars / "target.jar", "w") as jar:
                        for name in ("Bootstrap", "BootstrapForgeEntry", "ClientHooks"):
                            jar.writestr("org/example/" + name + ".class", b"x")
                        jar.writestr("META-INF/mods.toml", b"x")
                        jar.writestr("pack.mcmeta", '{"pack":{"pack_format":15}}')
                elif cmd[1] == "port":
                    self.assertIn("--offline", cmd)
                    Path(cmd[cmd.index("--rule-report") + 1]).write_text("{}")
                    return smoke.subprocess.CompletedProcess(cmd, 1)
                return smoke.subprocess.CompletedProcess(cmd, 0)

            stack.enter_context(patch.object(smoke.subprocess, "run", side_effect=run))
            stack.enter_context(patch.object(smoke, "jdk", return_value=root / "bin/java"))
            stack.enter_context(patch.object(smoke, "verify_report"))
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
