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

    def test_verify_and_unpack_components_zip(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            good_zip = root / "good.zip"
            files = {
                "modporter": b"#!/bin/sh\necho ok\n",
                "modporter.cmd": b"@echo off\r\necho ok\r\n",
                "core/modporter.jar": b"jar-bytes",
            }
            lock = {
                "format": 1,
                "api": 1,
                "producerSha256": "a" * 64,
                "files": {k: hashlib.sha256(v).hexdigest() for k, v in files.items()},
            }
            with zipfile.ZipFile(good_zip, "w") as z:
                for k, v in files.items():
                    z.writestr(k, v)
                z.writestr("components.lock.json", json.dumps(lock))
            launcher, prod_sha, zip_sha = runner.verify_and_unpack_components(good_zip, root / "dist")
            self.assertTrue(launcher.is_file())
            self.assertEqual("a" * 64, prod_sha)
            self.assertEqual(runner.digest(good_zip), zip_sha)

            tampered = root / "tampered.zip"
            with zipfile.ZipFile(tampered, "w") as z:
                for k, v in files.items():
                    z.writestr(k, v if k != "core/modporter.jar" else b"evil")
                z.writestr("components.lock.json", json.dumps(lock))
            with self.assertRaises(ValueError):
                runner.verify_and_unpack_components(tampered, root / "dist2")

            extra = root / "extra.zip"
            with zipfile.ZipFile(extra, "w") as z:
                for k, v in files.items():
                    z.writestr(k, v)
                z.writestr("untracked.txt", b"x")
                z.writestr("components.lock.json", json.dumps(lock))
            with self.assertRaises(ValueError):
                runner.verify_and_unpack_components(extra, root / "dist3")


if __name__ == "__main__":
    unittest.main()
