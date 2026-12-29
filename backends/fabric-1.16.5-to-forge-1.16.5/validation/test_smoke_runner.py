"""Exercise ZIP provenance and structured reports without CLI or build subprocesses."""

import hashlib
import json
from pathlib import Path
import re
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import zipfile

import smoke_runner as smoke


class DistributionTest(unittest.TestCase):
    def setUp(self):
        scratch = TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name).resolve()
        self.work = self.root / "work"
        self.work.mkdir()
        self.archive = self.root / "components.zip"
        self.jar = "components/route.jar"
        self.files = {"modporter": b"shell", "modporter.cmd": b"batch", "core/modporter.jar": b"core",
                      "sdk/scripts/zip_sdk.py": b"sdk", self.jar: b"backend"}
        self.lock = dict(api=1, format=1, components={"fixture": dict(jar=self.jar, routes=[smoke.ROUTE])},
                         files={k: hashlib.sha256(v).hexdigest() for k, v in self.files.items()})

    def pack(self):
        with zipfile.ZipFile(self.archive, "w") as archive:
            archive.writestr("components.lock.json", json.dumps(self.lock))
            for name, data in self.files.items():
                archive.writestr(name, data)
        return smoke.digest(self.archive)

    def test_only_fresh_verified_payload_is_selected_despite_stale_sibling(self):
        sibling = self.root / "cli"
        for name in (*self.files, "components/extra.jar"):
            (sibling / name).parent.mkdir(parents=True, exist_ok=True)
            (sibling / name).write_bytes(b"stale")
        producer = self.pack()
        cli, proof = smoke.verified_cli(self.archive, self.work, producer)
        self.assertEqual(cli.parent, self.work / "verified-cli")
        self.assertEqual(cli.read_bytes(), self.files[cli.name])
        self.assertEqual((cli.parent / self.jar).read_bytes(), b"backend")
        self.assertFalse((cli.parent / "components/extra.jar").exists())
        with zipfile.ZipFile(self.archive) as archive:
            self.assertEqual(proof, {name: hashlib.sha256(archive.read(name)).hexdigest()
                                     for name in ("components.lock.json", cli.name, self.jar)})
        with self.assertRaisesRegex(ValueError, "fresh CLI"):
            smoke.verified_cli(self.archive, self.work, producer)

    def test_changed_archive_or_missing_route_is_rejected(self):
        producer = self.pack()
        self.lock["components"]["fixture"]["routes"] = ["other"]
        changed = self.pack()
        with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            smoke.verified_cli(self.archive, self.work, producer)
        with self.assertRaises(ValueError):
            smoke.verified_cli(self.archive, self.work, changed)

    def test_invalid_component_stops_runner_before_any_subprocess_or_receipt(self):
        self.files[self.jar] = b"unlocked replacement"
        self.pack()
        receipt = self.work / "result.json"
        argv = ["smoke_runner", "--distribution", str(self.archive), "--route", smoke.ROUTE,
                "--work", str(self.work), "--result", str(receipt)]
        with (patch.object(smoke.sys, "argv", argv), patch.dict(smoke.os.environ, GRADLE_USER_HOME=str(self.root)),
              patch.object(smoke, "jdk", return_value=self.root / "bin/java"),
              patch.object(smoke.subprocess, "run") as run):
            with self.assertRaisesRegex(ValueError, "Changed ZIP entry"):
                smoke.main()
            run.assert_not_called()
        self.assertFalse(receipt.exists())

    def test_corrupted_extraction_cannot_be_launched(self):
        producer = self.pack()
        extract = zipfile.ZipFile.extract
        for name in (*self.files, "components.lock.json"):
            def corrupt(archive, entry, directory):
                path = extract(archive, entry, directory)
                if entry.filename == name:
                    Path(path).write_bytes(b"changed")
                return path

            with self.subTest(name=name), patch.object(zipfile.ZipFile, "extract", corrupt):
                with self.assertRaisesRegex(ValueError, "Extracted"):
                    smoke.verified_cli(self.archive, self.work / name, producer)


def report():
    counts = {
        "gradle": 2, "properties": 1, "wrapper": 1, "metadata": 2, "pack": 1,
        "entrypoint": 2, "client": 1, "lifecycle": 1, "tick": 2, "registry": 1,
        "item-group": 2, "networking": 3, "tooltip": 1, "keybind": 1,
        "layout": 0, "scope": 0,
    }
    rules = [dict(ruleId="f2f.1165." + name, registered=True, changes=count, accepted=count,
                  hiddenChanges=0, refused=0, fallbacks=0) for name, count in counts.items()]
    step = {"pass": "Fabric 1.16.5 to Forge 1.16.5", "status": "ran", "rules": rules,
            "errors": [], "skipped": [], "refusals": [], "fallbacks": []}
    return dict(schemaVersion=1, route="fabric-1.16.5-to-forge-1.16.5",
                dryRun=False, requiredWorldGates=[], passes=[step])


class StructuredSmokeTest(unittest.TestCase):
    def setUp(self):
        scratch = TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.path = Path(scratch.name) / "rules.json"

    def check(self, evidence):
        self.path.write_text(json.dumps(evidence), encoding="utf-8")
        smoke.check_rules(self.path)

    def test_fixture_and_registered_rule_ids(self):
        evidence = report()
        self.check(evidence)
        provider, = (smoke.BACKEND / "src/main/kotlin").rglob("*RulePackProvider.kt")
        ids = set(re.findall(r'"(f2f\.1165\.[a-z-]+)"', provider.read_text(encoding="utf-8")))
        self.assertEqual(ids, {r["ruleId"] for r in evidence["passes"][0]["rules"]})

    def test_missing_duplicate_or_invalid_document(self):
        with self.assertRaises(FileNotFoundError):
            smoke.check_rules(self.path)
        for raw in ("{", "null", '{"passes": [], "passes": []}'):
            self.path.write_text(raw, encoding="utf-8")
            with self.assertRaises(ValueError):
                smoke.check_rules(self.path)
        for change in (dict(schemaVersion=True), dict(schemaVersion=2), dict(dryRun=True),
                       dict(route="other"), dict(passes=[]), dict(passes=report()["passes"] * 2)):
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.check(report() | change)

    def test_pass_must_run_without_any_blocker_or_fallback(self):
        for field in ("errors", "skipped", "refusals", "fallbacks", "status", "pass", "rules"):
            for value in (None, ["blocked"]):
                evidence = report()
                step = evidence["passes"][0]
                if value is None:
                    del step[field]
                else:
                    step[field] = value
                with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                    self.check(evidence)

    def test_each_rule_is_required_once_with_exact_counts(self):
        for index, rule in enumerate(report()["passes"][0]["rules"]):
            for change in ("missing", "duplicate", dict(ruleId="other"), dict(registered=False),
                           dict(changes=0, accepted=0) if rule["changes"] else dict(changes=1, accepted=1),
                           dict(accepted=-1), dict(changes=True), dict(hiddenChanges=1),
                           dict(refused=1), dict(fallbacks=1)):
                evidence = report()
                rules = evidence["passes"][0]["rules"]
                if change == "missing":
                    rules.pop(index)
                elif change == "duplicate":
                    rules.append(rule)
                else:
                    rules[index].update(change)
                with self.subTest(rule=rule["ruleId"], change=change), self.assertRaises(ValueError):
                    self.check(evidence)


if __name__ == "__main__":
    unittest.main()
