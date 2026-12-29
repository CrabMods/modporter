"""Exercise only the structured report reader. No CLI or build subprocesses."""

import json
from pathlib import Path
import re
from tempfile import TemporaryDirectory
import unittest

import smoke_runner as smoke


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
