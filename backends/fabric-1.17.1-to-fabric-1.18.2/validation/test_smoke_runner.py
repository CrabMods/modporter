"""Offline checks. No SDK, build, subprocess or migration is launched."""
import io
import json
from pathlib import Path
import sys
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import smoke_runner as smoke

sys.path.insert(0, str(smoke.ROOT / "scripts"))
import rules


def tables(data):
    summary, rules = [], []
    for row in data["passes"]:
        total = sum(item["changes"] for item in row["rules"])
        summary.append(f"| {row['pass']} | {total} | {total} | 0 | 0 | 0 | 0 |")
        for rule in row["rules"]:
            registered = "Yes" if rule["registered"] else "\u2014"
            rules.append(f"| {row['pass']} | `{rule['ruleId']}` | {registered} | {rule['changes']} | "
                         f"0 | {rule['accepted']} | 0 | 0 |")
    return "\n".join(["## Summary by Pass",
                      "| Pass | Changes | High | Medium | Low | Skipped | Errors |",
                      "|------|---------|------|--------|-----|---------|--------|", *summary,
                      "## Observed Rule Outcomes",
                      "| Pass | Rule | Registered | Reported changes | Hidden by confidence | Accepted matches | Fallbacks | Unresolved |",
                      "|------|------|------------|------------------|----------------------|------------------|-----------|------------|",
                      *rules, "## Changes Requiring Automated Validation", ""])


class ReceiptTest(unittest.TestCase):
    def setUp(self):
        self.summary = ("**Mode**: APPLIED\n**Total changes**: 4\n**Total skipped**: 0\n"
                        "**Total errors**: 0\n## Migration path\n- Route: `fabric-1.17.1-to-fabric-1.18.2`\n")
        self.ledger = {
            "route": "fabric-1.17.1-to-fabric-1.18.2", "schemaVersion": 1, "dryRun": False,
            "requiredWorldGates": ["modporter.dimension-visits.v1", "modporter.world-content.v1"],
            "passes": [],
        }
        for name in ("fabric1171.loom", "fabric1171.resources", "fabric1171.yarn"):
            self.ledger["passes"].append({
                "pass": name, "status": "ran", "errors": [], "skipped": [], "fallbacks": [], "refusals": [],
                "rules": [{"ruleId": name, "changes": 0, "hiddenChanges": 0, "registered": True,
                           "refused": 0, "fallbacks": 0, "accepted": 0}],
            })
        self.last = self.ledger["passes"][-1]
        self.last["rules"] = [dict(p["rules"][0], changes=n, accepted=a)
                              for p, n, a in zip(self.ledger["passes"], (2, 2, 0), (0, 0, 1))]

    def check(self, changed=False):
        smoke.validate_reports(self.summary + tables(self.ledger), json.dumps(self.ledger), yarn_changed=changed)

    def test_public_report_is_safe_and_matches_every_rule_row(self):
        report = self.summary + tables(self.ledger)
        for text in (report + "$HOMEPATH/private", report + "token=CANARY", report + "$HOME/private",
                     report + "- Source evidence: ../private/file", report + "## Applied Fallbacks",
                     report.replace("| Yes |", "| No |", 1), report + "## Selected Fallbacks"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                smoke.validate_reports(text, json.dumps(self.ledger), yarn_changed=False)

    def test_only_original_summary_lines_are_canonical(self):
        data = self.ledger
        report = self.summary + tables(data)
        raw = json.dumps(data)
        smoke.validate_reports(report, raw, yarn_changed=False)
        for key in ("**Mode**", "**Total changes**", "**Total skipped**", "**Total errors**", "- Route"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                smoke.validate_reports(report.replace(key, "  " + key, 1), raw, yarn_changed=False)

    def test_rejects_markup_anywhere_in_the_scanned_report(self):
        data = self.ledger
        report = self.summary + tables(data)
        raw = json.dumps(data)
        for extra in ("- [R](#a(b(c)))oute: other", "- R<!--\n  -->oute: other",
                      "<!--", "-->", "<span>note</span>", "- [Route details](#summary): see above",
                      "[note][ref]", "[ref]: #summary", "[note][]"):
            for marker in ("**Mode**", "## Summary by Pass", "## Observed Rule Outcomes", None):
                forged = report.replace(marker, extra + "\n" + marker, 1) if marker else report + extra
                with self.subTest(extra=extra, marker=marker), self.assertRaises(ValueError):
                    smoke.validate_reports(forged, raw, yarn_changed=False)

    def test_rejects_nested_and_inline_summary_duplicates(self):
        data = self.ledger
        report = self.summary + tables(data)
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
                        smoke.validate_reports(report + line, json.dumps(data), yarn_changed=False)

    def test_rejects_alternate_summary_keys_and_bullets(self):
        report = self.summary + tables(self.ledger)
        for key, value in (("Route", "other"), ("Mode", "DRY RUN"), ("Total changes", "999"),
                           ("Total skipped", "1"), ("Total errors", "1")):
            for line in (f"* {key}: {value}", f"- {key}: {value}", f"+ **{key}**: {value}",
                         f"**{key.replace(' ', '  ')}**: {value}", f"  -  ** {key} ** : {value}",
                         f"1. __{key}__: {value}", "**" + key.replace(" ", "\t") + "**: " + value):
                with self.subTest(line=line), self.assertRaises(ValueError):
                    smoke.validate_reports(report + line, json.dumps(self.ledger), yarn_changed=False)

    def test_no_indented_contradictions_or_disguised_rows(self):
        report = self.summary + tables(self.ledger)
        for extra in ("  **Total errors**: 1", "\t**Mode**: DRY RUN", " **Total changes**: 999",
                      "**Total skipped**:1", "   - Route: `other`", "| Pass | forged | 1 |",
                      "|---forged|", "| Pass | Changes | High | Medium | Low | Skipped | Errors |",
                      "Pass | forged | 1"):
            forged = report.replace("## Observed Rule Outcomes", extra + "\n## Observed Rule Outcomes")
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                smoke.validate_reports(forged, json.dumps(self.ledger), yarn_changed=False)

    def test_packaged_loader_must_match_exact_target(self):
        def jar(loader):
            blob = io.BytesIO()
            deps = {"minecraft": "1.18.2", "java": ">=17"}
            if loader is not None:
                deps["fabricloader"] = loader
            with zipfile.ZipFile(blob, "w") as archive:
                archive.writestr("fabric.mod.json", json.dumps({"depends": deps}))
                archive.writestr("pack.mcmeta", '{"pack":{"pack_format":8}}')
                archive.writestr("example/Probe.class", bytes.fromhex("cafebabe0000003d"))
            return blob

        smoke.validate_artifact(jar("0.16.10"))
        for loader in (None, "0.16.14", ">=0.16.10", "*", ["0.16.10"]):
            with self.subTest(loader=loader), self.assertRaisesRegex(RuntimeError, "Fabric Loader"):
                smoke.validate_artifact(jar(loader))

    def test_deferred_changes_require_paired_proof_even_without_java_edits(self):
        self.check()
        self.last["rules"][-1]["changes"] = 1
        self.summary = self.summary.replace("changes**: 4", "changes**: 5")
        self.check(True)
        with self.assertRaises(ValueError):
            self.check()

    def test_exact_route_order_mode_and_rule_outcomes(self):
        passes = self.ledger["passes"]
        for obj, key, wrong in [
            (self.ledger, "route", "reverse"), (self.ledger, "dryRun", True),
            (self.ledger, "dryRun", 0), (self.ledger, "schemaVersion", True),
            (self.ledger, "passes", passes[1:]), (self.ledger, "passes", passes[::-1]),
            (self.last, "status", "NOT_APPLICABLE"), (self.last, "rules", self.last["rules"][:-1]),
            (self.last["rules"][0], "changes", 0), (self.last["rules"][1], "registered", False),
            (self.last["rules"][2], "accepted", 0), (self.last["rules"][2], "accepted", True),
            (self.last["rules"][2], "hiddenChanges", 1), (self.last["rules"][2], "fallbacks", 1),
            (self.last["rules"][2], "refused", 1), (self.last["rules"][2], "ruleId", "unexpected"),
            *((passes[0], key, ["unexpected"]) for key in ("skipped", "errors", "refusals", "fallbacks")),
        ]:
            with self.subTest(key=key, wrong=wrong):
                old, obj[key] = obj[key], wrong
                with self.assertRaises(ValueError):
                    self.check()
                obj[key] = old

    def test_rejects_duplicate_fields_and_nonportable_evidence(self):
        self.summary += tables(self.ledger)
        raw = json.dumps(self.ledger)
        with self.assertRaises(ValueError):
            smoke.validate_reports(self.summary, '{"dryRun":true,' + raw[1:], yarn_changed=False)
        with self.assertRaises(ValueError):
            smoke.validate_reports(self.summary, '{"path":"/private/canary",' + raw[1:], yarn_changed=False)
        for extra in ("**Mode**: DRY RUN", "**Total errors**: 1", "- Route: `other`", "/private/fixture",
                      r"C:\fixture\test", "D:/test", "../private", "file:///work", r"\\server\share"):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                smoke.validate_reports(self.summary + extra, raw, yarn_changed=False)
        here = Path(__file__).resolve()
        self.assertEqual(smoke.receipt_path(here.parent, here), here.name)
        with self.assertRaises(ValueError):
            smoke.receipt_path(here.parent, smoke.ROOT / "AGENTS.md")
        with self.assertRaises(ValueError):
            smoke.receipt_path(here.parent, here.parent / ".." / "validation" / here.name)


class AdjacencyTest(unittest.TestCase):
    def test_fabric_insert_preserves_both_forge_directions(self):
        for loader in ("fabric", "forge"):
            for a, b in (("1.16.5", "1.17.1"), ("1.17.1", "1.18.2"), ("1.16.5", "1.18.2")):
                for first, second in ((a, b), (b, a)):
                    edge = {"id": "adjacency", "from": f"{loader}@{first}", "to": f"{loader}@{second}"}
                    with self.subTest(edge=edge):
                        if (loader == "fabric") == ("1.17.1" in (a, b)):
                            rules.check_adjacent_versions(edge)
                        else:
                            with self.assertRaisesRegex(ValueError, "adjacent"):
                                rules.check_adjacent_versions(edge)


if __name__ == "__main__":
    unittest.main()
