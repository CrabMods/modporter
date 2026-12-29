"""Receipt controls only. No subprocess, SDK, or game is needed."""
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile
from unittest.mock import patch

import smoke_runner as smoke
from smoke_runner import API, BUILD, COMMIT, METADATA, PACK, PASS_PREFIX, ROUTE, receipt_path, validate_reports


SUMMARY = f"""**Mode**: APPLIED
**Total changes**: 7
**Total skipped**: 0
**Total errors**: 0
- Route: `{ROUTE}`
- Source evidence: src/main/resources/fabric.mod.json: loader=fabric
"""


def fixture():
    def rule(name, changes=0, accepted=0):
        return dict(ruleId=name, registered=True, changes=changes, accepted=accepted,
                    hiddenChanges=0, refused=0, fallbacks=0)

    def stage(name, *rules):
        return {"pass": PASS_PREFIX + name, "status": "ran", "rules": list(rules),
                "errors": [], "skipped": [], "refusals": [], "fallbacks": []}

    return dict(schemaVersion=1, route=ROUTE, dryRun=False,
                requiredWorldGates=["modporter.dimension-visits.v1", "modporter.world-content.v1"],
                passes=[stage(BUILD, rule(BUILD)), stage(API, rule(API, accepted=1)),
                        stage(METADATA, rule(METADATA), rule(PACK)),
                        stage(COMMIT, rule(COMMIT, accepted=1), rule(METADATA, 2), rule(BUILD, 4), rule(PACK, 1))])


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


SUMMARY += tables(fixture())


class ReceiptTest(unittest.TestCase):
    def test_only_original_summary_lines_are_canonical(self):
        data = fixture()
        report = SUMMARY
        raw = json.dumps(data)
        smoke.validate_reports(report, raw)
        for key in ("**Mode**", "**Total changes**", "**Total skipped**", "**Total errors**", "- Route"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                smoke.validate_reports(report.replace(key, "  " + key, 1), raw)

    def test_rejects_markup_anywhere_in_the_scanned_report(self):
        data = fixture()
        report = SUMMARY
        raw = json.dumps(data)
        for extra in ("- [R](#a(b(c)))oute: other", "- R<!--\n  -->oute: other",
                      "<!--", "-->", "<span>note</span>", "- [Route details](#summary): see above",
                      "[note][ref]", "[ref]: #summary", "[note][]"):
            for marker in ("**Mode**", "## Summary by Pass", "## Observed Rule Outcomes", None):
                forged = report.replace(marker, extra + "\n" + marker, 1) if marker else report + extra
                with self.subTest(extra=extra, marker=marker), self.assertRaises(ValueError):
                    smoke.validate_reports(forged, raw)

    def test_rejects_nested_and_inline_summary_duplicates(self):
        data = fixture()
        report = SUMMARY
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
        report = SUMMARY
        for key, value in (("Route", "other"), ("Mode", "DRY RUN"), ("Total changes", "999"),
                           ("Total skipped", "1"), ("Total errors", "1")):
            for line in (f"* {key}: {value}", f"- {key}: {value}", f"+ **{key}**: {value}",
                         f"**{key.replace(' ', '  ')}**: {value}", f"  -  ** {key} ** : {value}",
                         f"1. __{key}__: {value}", "**" + key.replace(" ", "\t") + "**: " + value):
                with self.subTest(line=line), self.assertRaises(ValueError):
                    smoke.validate_reports(report + line, json.dumps(fixture()))

    def test_indented_totals_and_forged_table_lines(self):
        for extra in ("  **Total errors**: 1", "\t**Total skipped**:1", " **Mode**: DRY RUN",
                      "  - Route: `other`", "| Pass | forged |", "|---| forged |", "Pass | forged"):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                smoke.validate_reports(SUMMARY + extra, json.dumps(fixture()))
        for line in ("| Pass | forged |", "|---| forged |", "| Pass | Changes | High | Medium | Low | Skipped | Errors |"):
            with self.subTest(line=line), self.assertRaises(ValueError):
                smoke.validate_reports(SUMMARY.replace("## Observed", line + "\n## Observed"), json.dumps(fixture()))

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

        expected = ">=0.16.10"
        self.assertEqual(check(json.dumps({"depends": {"fabricloader": expected}}))["fabricloader"], expected)
        for deps in ({}, {"fabricloader": "*"}, {"fabricloader": "0.16.14"}, {"fabricloader": ">=0.16.13"},
                     {"fabricloader": [expected]}):
            with self.subTest(deps=deps), self.assertRaisesRegex(ValueError, "Fabric Loader"):
                check(json.dumps({"depends": deps}))
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            check('{"depends":{"fabricloader":"*","fabricloader":"' + expected + '"}}')

    def test_public_report_is_safe_and_matches_every_rule_row(self):
        report = SUMMARY
        for text in (report + "$HOMEPATH/private", report + "token=CANARY", report + "$HOME/private",
                     report + "- Source evidence: ../private/file", report + "## Applied Fallbacks",
                     report.replace("| Yes |", "| No |", 1), report + "## Selected Fallbacks"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                validate_reports(text, json.dumps(fixture()))

    def test_clean_applied_fixture(self):
        validate_reports(SUMMARY, json.dumps(fixture()))

    def test_wrong_identity_order_or_mode(self):
        for key, value in (("dryRun", True), ("dryRun", 0), ("route", "other"),
                           ("requiredWorldGates", []), ("schemaVersion", True), ("private", "/host/input")):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                validate_reports(SUMMARY, json.dumps({**fixture(), key: value}))
        for change in (lambda p: p.pop(1), lambda p: p.reverse(), lambda p: p.append(p[0]),
                       lambda p: p[0].update(status="EARLIER_FAILURE"), lambda p: p[2]["rules"].pop(),
                       lambda p: p[3]["rules"].append(p[3]["rules"][0])):
            data = fixture()
            change(data["passes"])
            with self.assertRaises(ValueError):
                validate_reports(SUMMARY, json.dumps(data))
        with self.assertRaises(ValueError):
            validate_reports(SUMMARY, json.dumps(fixture()).replace('"dryRun": false', '"dryRun": true, "dryRun": false'))

    def test_no_pass_or_rule_can_hide_a_finding(self):
        for key in ("errors", "skipped", "refusals", "fallbacks"):
            data = fixture()
            data["passes"][1][key].append("unexpected")
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate_reports(SUMMARY, json.dumps(data))
        for key, value in (("registered", False), ("ruleId", BUILD), ("accepted", 0), ("changes", 1),
                           ("refused", 1), ("hiddenChanges", 1), ("fallbacks", 1), ("fallbacks", False)):
            data = fixture()
            data["passes"][1]["rules"][0][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                validate_reports(SUMMARY, json.dumps(data))
        for rule in fixture()["passes"][-1]["rules"]:
            data = fixture()
            row = next(r for r in data["passes"][-1]["rules"] if r["ruleId"] == rule["ruleId"])
            row.update(changes=0, accepted=0)
            with self.subTest(rule=rule["ruleId"]), self.assertRaises(ValueError):
                validate_reports(SUMMARY, json.dumps(data))

    def test_unsafe_or_contradictory_markdown(self):
        for text in (SUMMARY.replace("APPLIED", "DRY RUN"), SUMMARY.replace("errors**: 0", "errors**: 01"),
                     SUMMARY + "**Total changes**: 7", SUMMARY + "file:///private/input",
                     SUMMARY + "$HOME/input", SUMMARY + r"%USERPROFILE%\input",
                     SUMMARY + r"Z:\private\input", SUMMARY + r"\\server\share", SUMMARY + "token=canary"):
            with self.assertRaises(ValueError):
                validate_reports(text, json.dumps(fixture()))

    def test_paths_are_relative_to_the_receipt_directory(self):
        with tempfile.TemporaryDirectory() as directory:
            work = Path(directory).resolve()
            file = work / "ported/build/libs/fixture-1.0+smoke.jar"
            file.parent.mkdir(parents=True)
            file.touch()
            self.assertEqual(receipt_path(work, file), "ported/build/libs/fixture-1.0+smoke.jar")
            for path in (work.parent, work / "ported/../ported", work / "sensitive:location", work / "bad\nname"):
                with self.assertRaises(ValueError):
                    receipt_path(work, path)


if __name__ == "__main__":
    unittest.main()
