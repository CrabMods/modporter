"""Exercise the component's report gate without launching a port or a build."""
import json
import unittest
from unittest.mock import Mock

from smoke_runner import EXPECTED, ROUTE, verify_report


class SmokeReportTest(unittest.TestCase):
    @staticmethod
    def report():
        rules = [dict(ruleId="forge1182.fabric1182." + name, registered=True,
                      changes=changes, accepted=accepted, hiddenChanges=0, refused=0, fallbacks=0)
                 for name, (changes, accepted) in EXPECTED.items()]
        result = {"pass": "Forge 1.18.2 to Fabric 1.18.2 (PROTOCOL_V1)", "status": "ran",
                  "rules": rules, "errors": [], "skipped": [], "refusals": [], "fallbacks": []}
        return dict(schemaVersion=1, dryRun=False, route=ROUTE, passes=[result])

    @staticmethod
    def check(data):
        path = Mock()
        path.read_text.return_value = json.dumps(data)
        verify_report(path)

    def test_requires_exact_applied_route(self):
        self.check(self.report())
        for change in [dict(schemaVersion=True), dict(dryRun=True), dict(route="reverse"), dict(passes=[])]:
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.check(self.report() | change)

    def test_blocks_skips_and_decisions(self):
        for change in [dict(status="not_applicable"), dict(errors=["error"]), dict(skipped=["skip"]),
                       dict(refusals=[{}]), dict(fallbacks=[{}])]:
            report = self.report()
            report["passes"][0].update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.check(report)

    def test_requires_each_rule_once(self):
        for duplicate in (True, False):
            report = self.report()
            rules = report["passes"][0]["rules"]
            if duplicate:
                rules.append(rules[0])
            else:
                rules.pop()
            with self.assertRaises(ValueError):
                self.check(report)

    def test_rejects_hidden_misattributed_or_collapsed_ticks(self):
        for change in [dict(changes=0), dict(accepted=1), dict(registered=False), dict(hiddenChanges=1),
                       dict(refused=1), dict(fallbacks=1), dict(changes=2.0)]:
            report = self.report()
            tick, = (r for r in report["passes"][0]["rules"] if r["ruleId"].endswith(".tick"))
            tick.update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.check(report)
