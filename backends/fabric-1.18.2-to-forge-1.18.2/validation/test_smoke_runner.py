"""Exercise the report gate without launching the CLI or a target build."""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import smoke_runner


def fixture():
    counts = {"layout": 0, "scope": 0, "gradle": 2, "properties": 1, "wrapper": 1, "metadata": 2,
              "pack": 1, "entrypoint": 2, "client": 1, "lifecycle": 1, "tick": 2, "registry": 1,
              "item-group": 1, "networking": 3, "keybind": 1, "tooltip": 1}
    rules = [dict(ruleId="f2f.1182." + name, registered=True, changes=count, accepted=count,
                  hiddenChanges=0, refused=0, fallbacks=0) for name, count in counts.items()]
    step = {"pass": "Fabric 1.18.2 to Forge 1.18.2", "status": "ran", "rules": rules,
            "errors": [], "skipped": [], "refusals": [], "fallbacks": []}
    return dict(schemaVersion=1, route="fabric-1.18.2-to-forge-1.18.2", dryRun=False, passes=[step])


class RuleReportTest(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.path = Path(work.name) / "rules.json"

    def check(self, report):
        self.path.write_text(json.dumps(report), encoding="utf-8")
        smoke_runner.check_rules(self.path)

    def test_complete_applied_fixture(self):
        self.check(fixture())

    def test_requires_the_right_schema_route_and_executed_pass(self):
        for key, value in (("dryRun", True), ("dryRun", 0), ("schemaVersion", True), ("schemaVersion", 2),
                           ("route", "other"), ("passes", []), ("passes", fixture()["passes"] * 2)):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                self.check({**fixture(), key: value})
        for key in ("errors", "skipped", "refusals", "fallbacks", "status", "pass", "rules"):
            report = fixture()
            step = report["passes"][0]
            step[key] = ["blocked"] if isinstance(step[key], list) else "NOT_APPLICABLE"
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.check(report)
            del step[key]
            with self.subTest(missing=key), self.assertRaises(ValueError):
                self.check(report)

    def test_counts_must_be_complete_visible_and_registered(self):
        for key, value in (("ruleId", "f2f.1192.tick"), ("registered", False), ("registered", 1),
                           ("changes", 0), ("accepted", 0), ("refused", 1), ("hiddenChanges", 1),
                           ("fallbacks", 1), ("hiddenChanges", False)):
            report = fixture()
            tick = next(rule for rule in report["passes"][0]["rules"] if rule["ruleId"] == "f2f.1182.tick")
            tick[key] = value
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                self.check(report)
            del tick[key]
            with self.subTest(missing=key), self.assertRaises(ValueError):
                self.check(report)

    def test_missing_duplicate_or_reassigned_edits_fail(self):
        report = fixture()
        rules = report["passes"][0]["rules"]
        missing = rules.pop()
        self.assertRaises(ValueError, self.check, report)
        rules.extend([missing, missing])
        self.assertRaises(ValueError, self.check, report)
        rules.pop()
        for rule in rules:
            if rule["ruleId"] == "f2f.1182.entrypoint":
                rule.update(changes=1, accepted=1)
            if rule["ruleId"] == "f2f.1182.scope":
                rule.update(changes=1, accepted=1)
        self.assertRaises(ValueError, self.check, report)

    def test_duplicate_json_fields_cannot_mask_a_preview(self):
        self.path.write_text('{"dryRun": true, ' + json.dumps(fixture())[1:], encoding="utf-8")
        self.assertRaises(ValueError, smoke_runner.check_rules, self.path)


if __name__ == "__main__":
    unittest.main()
