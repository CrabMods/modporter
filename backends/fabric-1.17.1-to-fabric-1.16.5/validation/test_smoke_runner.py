"""Offline controls for the component runner. Never launch the producer or Gradle."""
import json
from pathlib import Path
import tempfile
import unittest

import smoke_runner as smoke


MARKDOWN = """**Mode**: APPLIED
**Total changes**: 5
**Total errors**: 0
**Total skipped**: 0
- Route: `fabric-1.17.1-to-fabric-1.16.5`
- Source evidence: src/main/resources/fabric.mod.json: loader=fabric
"""


def ledger():
    active = {"gradle", "properties", "java", "metadata", "pack"}
    rules = [dict(ruleId="fabric1171." + name, registered=True, changes=int(name in active),
                  hiddenChanges=0, accepted=0, refused=0, fallbacks=0)
             for name in sorted(active | {"sdk", "layout", "wrapper", "commit"})]
    row = {"pass": "Fabric 1.17.1 -> 1.16.5 (Yarn)", "status": "ran", "rules": rules,
           "errors": [], "skipped": [], "refusals": [], "fallbacks": []}
    return dict(schemaVersion=1, route="fabric-1.17.1-to-fabric-1.16.5", dryRun=False, passes=[row],
                requiredWorldGates=["modporter.dimension-visits.v1", "modporter.world-content.v1"])


def tables(data):
    summary, rules = [], []
    for row in data["passes"]:
        total = sum(item["changes"] for item in row["rules"])
        summary.append(f"| {row['pass']} | {total} | {total} | 0 | 0 | 0 | 0 |")
        for rule in row["rules"]:
            registered = "Yes" if rule["registered"] else "\u2014"
            rules.append(f"| {row['pass']} | `{rule['ruleId']}` | {registered} | {rule['changes']} | "
                         f"0 | {rule['accepted']} | 0 | 0 |")
    return "\n".join(["## Migration path", "## Summary by Pass", *summary,
                      "## Observed Rule Outcomes", *rules, "## Changes Requiring Automated Validation", ""])


MARKDOWN += tables(ledger())


class SmokeReportTest(unittest.TestCase):
    def reject(self, data):
        with self.assertRaises(ValueError):
            smoke.validate_reports(MARKDOWN, json.dumps(data))

    def test_public_report_is_safe_and_matches_every_rule_row(self):
        report = MARKDOWN
        for text in (report + "$HOMEPATH/private", report + "token=CANARY", report + "$HOME/private",
                     report + "- Source evidence: ../private/file", report + "## Applied Fallbacks",
                     report.replace("| Yes |", "| No |", 1), report + "## Selected Fallbacks"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                smoke.validate_reports(text, json.dumps(ledger()))

    def test_exact_applied_fixture(self):
        smoke.validate_reports(MARKDOWN, json.dumps(ledger()))
        with self.assertRaises(ValueError):
            smoke.validate_reports(MARKDOWN, json.dumps(ledger()).replace('"dryRun":', '"dryRun": true, "dryRun":'))

    def test_wrong_route_pass_or_preview(self):
        for key, value in (("route", "fabric-1.16.5-to-fabric-1.17.1"), ("dryRun", True),
                           ("dryRun", 0), ("schemaVersion", True), ("passes", []),
                           ("passes", ledger()["passes"] * 2), ("requiredWorldGates", []),
                           ("path", "/host-canary/sdk")):
            self.reject({**ledger(), key: value})
        for key, value in (("pass", "other"), ("status", "NOT_APPLICABLE"), ("status", "EARLIER_FAILURE"),
                           ("errors", ["error"]), ("skipped", ["skip"]), ("refusals", [{}]), ("fallbacks", [{}])):
            data = ledger()
            data["passes"][0][key] = value
            self.reject(data)

    def test_rule_inventory_and_counters_are_mandatory(self):
        for key, value in (("registered", False), ("changes", 0), ("changes", True),
                           ("hiddenChanges", 1), ("accepted", -1), ("fallbacks", 1),
                           ("refused", 1), ("ruleId", "fabric1171.wrapper")):
            data = ledger()
            rule = next(r for r in data["passes"][0]["rules"] if r["ruleId"] == "fabric1171.java")
            rule[key] = value
            self.reject(data)
        data = ledger()
        del data["passes"][0]["rules"][0]["fallbacks"]
        self.reject(data)
        data = ledger()
        data["passes"][0]["rules"].pop()
        self.reject(data)

    def test_unsafe_or_contradictory_markdown(self):
        for extra in ("**Total errors**: 1", "**Mode**: DRY RUN", "/host-canary/project",
                      "Q:/host-canary", r"Q:\host-canary", r"\\host\share", "../escape", "password=private"):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                smoke.validate_reports(MARKDOWN + extra, json.dumps(ledger()))

    def test_receipt_paths_are_relative_and_confined(self):
        with tempfile.TemporaryDirectory() as folder:
            parent = Path(folder).resolve()
            root = parent / "work"
            artifact = root / "ported/build/libs/example+1.jar"
            artifact.parent.mkdir(parents=True)
            artifact.touch()
            self.assertEqual(smoke.receipt_path(root, artifact), "ported/build/libs/example+1.jar")
            for path in (root, parent, root / "..", root / "C:/escape", root / r"bad\name"):
                with self.subTest(path=path), self.assertRaises(ValueError):
                    smoke.receipt_path(root, path)
