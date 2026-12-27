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


if __name__ == "__main__":
    unittest.main()
