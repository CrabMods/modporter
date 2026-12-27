"""Pure report controls. These tests never invoke the migration or build subprocesses."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from smoke_runner import EXPECTED, ROUTE, check_rules


class SmokeEvidenceTest(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.rules = Path(work.name) / "rules.json"
        self.markdown = Path(work.name) / "report.md"
        rows, lines = [], []
        for key, spec in EXPECTED.items():
            edits = [f"- **{file}:{line}** - Convert [{key}]"
                     for file, locations in spec["edits"].items() for line in locations]
            lines.extend(edits)
            rows.append(dict(ruleId=key, registered=True, changes=len(edits), accepted=spec["accepted"],
                             hiddenChanges=0, refused=0, fallbacks=0))
        self.step = dict(status="ran", errors=[], refusals=[], skipped=[], fallbacks=[], rules=rows)
        self.text = "\n".join(["**Mode**: APPLIED", f"**Total changes**: {len(lines)}", *lines])

    def check(self):
        self.rules.write_text(json.dumps(dict(route=ROUTE, schemaVersion=1, dryRun=False, passes=[self.step])),
                              encoding="utf-8")
        self.markdown.write_text(self.text, encoding="utf-8")
        check_rules(self.rules, self.markdown)

    def test_exact_fixture(self):
        self.check()

    def test_duplicate_tick_counts_in_either_order(self):
        self.check()
        report = self.rules.read_text(encoding="utf-8")
        tick = next(row for row in self.step["rules"] if row["ruleId"].endswith(".tick"))
        row = json.dumps(tick)
        self.assertEqual(report.count(row), 1)
        for key, wrong in (("changes", 0), ("hiddenChanges", 9)):
            valid = f'"{key}": {tick[key]}'
            invalid = f'"{key}": {wrong}'
            for pair in ((invalid, valid), (valid, invalid)):
                with self.subTest(pair=pair):
                    duplicate = row.replace(valid, ", ".join(pair), 1)
                    self.rules.write_text(report.replace(row, duplicate), encoding="utf-8")
                    with self.assertRaisesRegex(ValueError, f"Duplicate JSON field: {key}"):
                        check_rules(self.rules, self.markdown)

    def test_duplicate_report_and_decoded_pass_fields(self):
        self.check()
        report = self.rules.read_text(encoding="utf-8")
        for key, field in (("dryRun", '"dryRun": true'), ("status", r'"\u0073tatus": "skipped"')):
            with self.subTest(key=key):
                duplicate = report.replace(f'"{key}":', f'{field}, "{key}":', 1)
                self.rules.write_text(duplicate, encoding="utf-8")
                with self.assertRaisesRegex(ValueError, f"Duplicate JSON field: {key}"):
                    check_rules(self.rules, self.markdown)

    def test_positive_matches_without_edits(self):
        tick = next(row for row in self.step["rules"] if row["ruleId"].endswith(".tick"))
        self.assertEqual(tick["accepted"], 2)
        tick["changes"] = 0
        with self.assertRaisesRegex(ValueError, "outcome"):
            self.check()

    def test_same_counts_wrong_file_or_rule(self):
        original = self.text
        for old, new in (("Hooks.java:22", "Display.java:22"), ("Hooks.java:22", "Hooks.java:21"),
                         (".tick]", ".command]")):
            self.text = original.replace(old, new, 1)
            with self.assertRaisesRegex(ValueError, "fixture edits"):
                self.check()

    def test_duplicate_or_foreign_registration(self):
        row = self.step["rules"][0]
        for key in (row["ruleId"], "another.route.layout"):
            self.step["rules"][-1]["ruleId"] = key
            with self.assertRaisesRegex(ValueError, "Duplicate, foreign"):
                self.check()

    def test_hidden_changes_and_collapsed_matches(self):
        tick = next(row for row in self.step["rules"] if row["ruleId"].endswith(".tick"))
        for field in ("hiddenChanges", "accepted", "fallbacks", "refused"):
            saved = tick[field]
            tick[field] = 1
            with self.assertRaisesRegex(ValueError, "outcome"):
                self.check()
            tick[field] = saved
