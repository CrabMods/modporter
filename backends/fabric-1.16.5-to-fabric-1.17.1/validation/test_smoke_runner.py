"""Pure Python smoke protocol tests. No subprocess is launched."""
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import smoke_runner as runner


MARKDOWN = """# Fabric migration report
**Mode**: APPLIED
**Total changes**: 5
**Total skipped**: 0
**Total errors**: 0
- Route: `fabric-1.16.5-to-fabric-1.17.1`
- Validation profile: `fabric-1.17.1` (separate acceptance gate)
- Source evidence: src/main/resources/fabric.mod.json: loader=fabric
"""


def ledger():
    def rule(name, registered, changes):
        return dict(ruleId="fabric.1165." + name, registered=registered, changes=changes, hiddenChanges=0,
                    accepted=0, refused=0, fallbacks=0)

    def row(phase, rules):
        return {"pass": "Fabric 1.16.5 to 1.17.1 / " + phase, "status": "ran", "rules": rules,
                "errors": [], "skipped": [], "refusals": [], "fallbacks": []}

    return dict(schemaVersion=1, route="fabric-1.16.5-to-fabric-1.17.1", dryRun=False,
                requiredWorldGates=["modporter.dimension-visits.v1", "modporter.world-content.v1"],
                passes=[row("build", [rule("build", True, 0)]),
                        row("resources", [rule("resources", True, 0)]),
                        row("java", [rule("build", False, 2), rule("java", True, 1), rule("resources", False, 2)])])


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


class ReportTests(unittest.TestCase):
    def test_public_report_is_safe_and_matches_every_rule_row(self):
        report = MARKDOWN
        for text in (report + "$HOMEPATH/private", report + "token=CANARY", report + "$HOME/private",
                     report + "- Source evidence: ../private/file", report + "## Applied Fallbacks",
                     report.replace("| Yes |", "| No |", 1), report + "## Selected Fallbacks"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                runner.validate_reports(text, json.dumps(ledger()))

    def test_only_exact_applied_ledger_is_accepted(self):
        runner.validate_reports(MARKDOWN, json.dumps(ledger()))
        for field, value in (("route", "other"), ("dryRun", True), ("dryRun", 0), ("schemaVersion", True),
                             ("passes", ledger()["passes"][1:]), ("passes", ledger()["passes"][::-1]),
                             ("passes", ledger()["passes"] * 2), ("path", "/private/input")):
            with self.subTest(field=field), self.assertRaises(ValueError):
                runner.validate_reports(MARKDOWN, json.dumps({**ledger(), field: value}))
        with self.assertRaises(ValueError):
            runner.validate_reports(MARKDOWN, '{"dryRun":true,' + json.dumps(ledger())[1:])

    def test_pass_and_rule_failures(self):
        for field in ("errors", "skipped", "refusals", "fallbacks", "status", "rules"):
            data = ledger()
            data["passes"][1][field] = "EARLIER_FAILURE" if field == "status" else ["unexpected"]
            with self.subTest(field=field), self.assertRaises(ValueError):
                runner.validate_reports(MARKDOWN, json.dumps(data))
            del data["passes"][1][field]
            with self.assertRaises(ValueError):
                runner.validate_reports(MARKDOWN, json.dumps(data))
        for field, value in (("changes", 0), ("changes", True), ("accepted", 1), ("registered", False),
                             ("hiddenChanges", 1), ("refused", 1), ("fallbacks", 1), ("ruleId", "other")):
            data = ledger()
            data["passes"][2]["rules"][1][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                runner.validate_reports(MARKDOWN, json.dumps(data))

    def test_unsafe_or_contradictory_markdown(self):
        for extra in ("/home/user/src", r"C:\hidden\input", r"\\host\share", "../private/path",
                      "~other/private", "%APPDATA%/sdk", "token=PRIVATE", "**Total errors**: 1",
                      "## Applied Fallbacks", "## Cleanup warnings"):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                runner.validate_reports(MARKDOWN + extra, json.dumps(ledger()))
        with self.assertRaises(ValueError):
            runner.validate_reports(MARKDOWN.replace("APPLIED", "DRY RUN"), json.dumps(ledger()))


class BindingTests(unittest.TestCase):
    def exercise(self, work, tamper=None):
        jar, sdk, result = work / "producer.zip", work / "sdk.json", work / "result.json"
        jar.write_bytes(b"candidate")
        sdk.write_text(json.dumps(dict(schema="modporter.sdk-pair.v1", route=runner.ROUTE,
                                       sourceClasspath=[{"path": "yarn-1.16.5+build.10-v2.jar"}],
                                       targetClasspath=[{"path": "yarn-1.17.1+build.65-v2.jar"}])), encoding="utf8")
        args = ["smoke_runner.py", "--route", runner.ROUTE, "--distribution", str(jar),
                "--result", str(result), "--work", str(work)]
        out = work / "ported"
        artifact = out / "build/libs/probe.jar"

        def simulate(command, **kwargs):
            if command[-1] == "example.Probe":
                return runner.subprocess.CompletedProcess(command, 0, "public void onInitialize(); Code:")
            if command[-1] == "compileJava":
                pass
            elif command[-1] == "remapJar":
                artifact.parent.mkdir(parents=True)
                with zipfile.ZipFile(artifact, "w") as z:
                    z.writestr("fabric.mod.json", '{"depends":{"minecraft":">=1.17.1 <1.18","java":">=16"}}')
                    z.writestr("pack.mcmeta", '{"pack":{"pack_format":7}}')
                    z.writestr("example/Probe.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3c" + b"mock class body")
                (artifact.parent / "probe-sources.jar").write_bytes(b"excluded")
            else:
                self.assertEqual(command[:2], [work / "cli", "port"])
                self.assertNotIn("--sdk-lock", command)
                self.assertIn("--rule-report", command)
                command[command.index("--report") + 1].write_text(MARKDOWN, encoding="utf8")
                command[command.index("--rule-report") + 1].write_text(json.dumps(ledger()), encoding="utf8")
                source = out / "src/main/java/example/Probe.java"
                source.parent.mkdir(parents=True)
                source.write_text("new NbtCompound(); getConfigDir().toFile();", encoding="utf8")
                (out / "gradle.properties").write_text("yarn_mappings=1.17.1+build.65", encoding="utf8")
            if tamper and tamper[0] in command:
                (work / tamper[1]).write_bytes(b"swapped")

        inspect = runner.inspect_artifact

        def check_artifact(data):
            inspect(data)
            if tamper and tamper[0] == "inspect":
                artifact.write_bytes(b"swapped")

        homes = {"MODPORTER_GATE_JAVA_17_HOME": "unused", "MODPORTER_GATE_JAVA_21_HOME": "unused"}
        with patch.object(sys, "argv", args), patch.dict(os.environ, homes), \
                patch.object(runner, "candidate", return_value=(work / "cli", sdk, runner.digest(jar))), \
                patch.object(runner, "fixture"), patch.object(runner.subprocess, "run", side_effect=simulate), \
                patch.object(runner, "inspect_artifact", side_effect=check_artifact):
            runner.main()
        return json.loads(result.read_bytes())

    def test_only_inspected_bytes_and_relative_paths_are_attested(self):
        with tempfile.TemporaryDirectory() as directory:
            work = Path(directory).resolve()
            proof = self.exercise(work)
            self.assertNotIn(work.name, json.dumps(proof))
            self.assertEqual(proof["built"], ["ported/build/libs/probe.jar"])
            self.assertEqual(proof["route"], runner.ROUTE)
            for field, path in (("builtSha256", proof["built"][0]), ("producer", "producer.zip"),
                                ("sdkLock", "sdk.json"), ("ruleReportSha256", proof["ruleReport"]),
                                ("reportSha256", proof["report"])):
                self.assertEqual(proof[field], hashlib.sha256((work / path).read_bytes()).hexdigest())

    def test_swaps_and_extra_production_artifacts_block_receipt(self):
        cases = [(phase, name) for phase in ("compileJava", "port", "remapJar")
                 for name in ("producer.zip", "sdk.json")]
        cases += [("remapJar", "rules.json"), ("remapJar", "report.md"),
                  ("remapJar", "ported/build/libs/extra.jar"), ("inspect", "production")]
        for tamper in cases:
            with self.subTest(tamper=tamper), tempfile.TemporaryDirectory() as directory:
                work = Path(directory).resolve()
                with self.assertRaises(ValueError):
                    self.exercise(work, tamper)
                self.assertFalse((work / "result.json").exists())


if __name__ == "__main__":
    unittest.main()
