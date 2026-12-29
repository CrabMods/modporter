"""Offline controls for the component runner. Never launch the producer or Gradle."""
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile
from unittest.mock import patch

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
    summary = ["| Pass | Changes | High | Medium | Low | Skipped | Errors |",
               "|------|---------|------|--------|-----|---------|--------|"]
    rules = ["| Pass | Rule | Registered | Reported changes | Hidden by confidence | Accepted matches | Fallbacks | Unresolved |",
             "|------|------|------------|------------------|----------------------|------------------|-----------|------------|"]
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

    def test_only_original_summary_lines_are_canonical(self):
        data = ledger()
        report = MARKDOWN
        raw = json.dumps(data)
        smoke.validate_reports(report, raw)
        for key in ("**Mode**", "**Total changes**", "**Total skipped**", "**Total errors**", "- Route"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                smoke.validate_reports(report.replace(key, "  " + key, 1), raw)

    def test_rejects_markup_anywhere_in_the_scanned_report(self):
        data = ledger()
        report = MARKDOWN
        raw = json.dumps(data)
        for extra in ("- [R](#a(b(c)))oute: other", "- R<!--\n  -->oute: other",
                      "<!--", "-->", "<span>note</span>", "- [Route details](#summary): see above",
                      "[note][ref]", "[ref]: #summary", "[note][]"):
            for marker in ("**Mode**", "## Summary by Pass", "## Observed Rule Outcomes", None):
                forged = report.replace(marker, extra + "\n" + marker, 1) if marker else report + extra
                with self.subTest(extra=extra, marker=marker), self.assertRaises(ValueError):
                    smoke.validate_reports(forged, raw)

    def test_rejects_nested_and_inline_summary_duplicates(self):
        data = ledger()
        report = MARKDOWN
        total = sum(rule["changes"] for row in data["passes"] for rule in row["rules"])
        for key, same, other in (("Route", data["route"], "other"), ("Mode", "APPLIED", "DRY RUN"),
                                 ("Total changes", str(total), "999"), ("Total skipped", "0", "1"),
                                 ("Total errors", "0", "1")):
            spaced = key.replace(" ", " \t ")
            for value in (same, other):
                for line in (f"- *{key}*: {value}", f"* _{key}_: {value}", f"- - {key}: {value}",
                             f"1. + 2) * - `**_{spaced}_**`: `{value}`", f"`{key}`: {value}",
                             f"+ {key[0]}*{key[1:]}*: {value}", f"Note — _{spaced}_: {value}",
                             f"- [{key}](#summary): {value}", f"- [{key}][summary]: {value}",
                             f"- [ ] [{key}](#summary): {value}", f"- [x] [{key}][id]: {value}",
                             f"- {key[0]}<!-- hidden -->{key[1:]}: {value}", f"- <{key}>: {value}",
                             f"1. [**{key}**](#summary): {value}", f"* [`{key}`][]: {value}",
                             f"> [{key}](#part(2)): {value}", f"Note — [{key}][id]: {value}",
                             f"- <b>{key}</b>: {value}", f"- <span id='s'>{key}: {value}",
                             f"> «{key.replace(' ', '—')}»： {value}",
                             f"- [{key[0]}](#a)[{key[1:]}][b]: {value}"):
                    with self.subTest(line=line), self.assertRaises(ValueError):
                        smoke.validate_reports(report + line, json.dumps(data))

    def test_rejects_alternate_summary_keys_and_bullets(self):
        report = MARKDOWN
        for key, value in (("Route", "other"), ("Mode", "DRY RUN"), ("Total changes", "999"),
                           ("Total skipped", "1"), ("Total errors", "1")):
            for line in (f"* {key}: {value}", f"- {key}: {value}", f"+ **{key}**: {value}",
                         f"**{key.replace(' ', '  ')}**: {value}", f"  -  ** {key} ** : {value}",
                         f"1. __{key}__: {value}", "**" + key.replace(" ", "\t") + "**: " + value):
                with self.subTest(line=line), self.assertRaises(ValueError):
                    smoke.validate_reports(report + line, json.dumps(ledger()))

    def test_indented_totals_and_forged_table_lines(self):
        for extra in ("  **Total errors**: 1", "\t**Total skipped**:1", " **Mode**: DRY RUN",
                      "  - Route: `other`", "| Pass | forged |", "|---| forged |", "Pass | forged"):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                smoke.validate_reports(MARKDOWN + extra, json.dumps(ledger()))
        for line in ("| Pass | forged |", "|---| forged |", "| Pass | Changes | High | Medium | Low | Skipped | Errors |"):
            with self.subTest(line=line), self.assertRaises(ValueError):
                smoke.validate_reports(MARKDOWN.replace("## Observed", line + "\n## Observed"), json.dumps(ledger()))

    def test_receipt_rejects_indirect_resolution(self):
        # Check the policy without requiring symbolic-link privileges on Windows.
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder).resolve()
            artifact = work / "real" / "mod.jar"
            artifact.parent.mkdir()
            artifact.write_bytes(b"fixture")
            self.assertEqual(smoke.receipt_path(work, artifact), "real/mod.jar")
            for alias in (work / "mod.jar", work / "alias" / "mod.jar"):
                with self.subTest(alias=alias), patch.object(Path, "resolve", return_value=artifact) as resolve:
                    with self.assertRaises(ValueError):
                        smoke.receipt_path(work, alias)
                    resolve.assert_called_once_with(strict=True)

    def test_packaged_loader_must_preserve_the_fixture_minimum(self):
        def check(raw):
            data = io.BytesIO()
            with zipfile.ZipFile(data, "w") as jar:
                jar.writestr("fabric.mod.json", raw)
            with zipfile.ZipFile(data) as jar:
                return smoke.packaged_dependencies(jar)

        expected = ">=0.16.14"
        self.assertEqual(check(json.dumps({"depends": {"fabricloader": expected}}))["fabricloader"], expected)
        for deps in ({}, {"fabricloader": "*"}, {"fabricloader": "0.16.14"}, {"fabricloader": ">=0.16.13"},
                     {"fabricloader": [expected]}):
            with self.subTest(deps=deps), self.assertRaisesRegex(ValueError, "Fabric Loader"):
                check(json.dumps({"depends": deps}))
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            check('{"depends":{"fabricloader":"*","fabricloader":"' + expected + '"}}')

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
