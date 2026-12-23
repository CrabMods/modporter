"""Controls for runtime diagnostic replay across Forge and NeoForge."""

import hashlib
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from strict_runtime_diagnostics import POLICY, forge_findings, verify_native_diagnostics


LAG = ("[12:34:56] [Server thread/WARN] [minecraft/MinecraftServer]: "
       "Can't keep up! Is the server overloaded? Running 2281ms or 45 ticks behind")
MISSING = "[Render thread/WARN] [minecraft/ModelBakery]: Unable to load model: example:missing"
LOOT = "[main/ERROR] [minecraft/LootDataType]: Couldn't parse loot table example:blocks/crop"


class StrictDiagnosticTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def receipt(self, console, game, rows=()):
        files = {}
        for key, text in (("runtimeLog", console), ("gameLog", game)):
            path = self.root / key
            path.write_text(text + "\n", encoding="utf-8")
            files[key] = dict(path=str(path), sha256=hashlib.sha256(path.read_bytes()).hexdigest())
        audit = dict(runtimeWarningPolicy=POLICY, lane="server", passed=True, findings=[], findingCount=0,
                     allowedConditions=list(rows), allowedConditionCount=len(rows),
                     logSha256=files["runtimeLog"]["sha256"], gameLog=files["gameLog"])
        return audit, files

    def test_overload_requires_exact_event_even_with_an_allowed_id(self):
        for line in (LAG, LAG + " missing recipe", LAG.replace("WARN", "ERROR"),
                     LAG.replace("Server thread", "Worker"), LAG.replace("minecraft/", "sample/")):
            with self.subTest(line=line):
                record = dict(line=1, text=line, conditionId="vanilla-server-overload-warning")
                audit, files = self.receipt(line, "[main/INFO] Done", [record])
                self.assertEqual(bool(list(forge_findings(line, "server"))), line != LAG)
                if line == LAG:
                    verify_native_diagnostics(audit, "server", files)
                else:
                    with self.assertRaisesRegex(ValueError, "Unverified runtime diagnostic"):
                        verify_native_diagnostics(audit, "server", files)

    def test_inherited_functional_error_cannot_be_counted_as_platform_noise(self):
        for line in (LOOT, MISSING, "[FATAL] Missing registration", "[main/WARN] skipped recipe"):
            with self.subTest(line=line):
                record = dict(line=1, text=line, conditionId="vanilla-2612-command-ambiguity-1",
                              evidence=dict(kind="inherited-1211-resource-defect"))
                audit, files = self.receipt(line, "[main/INFO] Done", [record])
                with self.assertRaises(ValueError):
                    verify_native_diagnostics(audit, "server", files)
                self.assertEqual(len(list(forge_findings(line, "client"))), 1)

    def test_log_only_failure_and_changed_or_stale_evidence(self):
        audit, files = self.receipt("[main/INFO] Done", MISSING)
        with self.assertRaisesRegex(ValueError, "server game:1"):
            verify_native_diagnostics(audit, "server", files)
        audit, files = self.receipt("[main/INFO] Done", "[main/INFO] Ready")
        verify_native_diagnostics(audit, "server", files)
        with self.assertRaisesRegex(ValueError, "predates"):
            verify_native_diagnostics(dict(audit, runtimeWarningPolicy="verified-upstream-and-vanilla.v2"),
                                      "server", files)
        Path(files["gameLog"]["path"]).write_text("[main/INFO] Other", encoding="utf8")
        with self.assertRaisesRegex(ValueError, "Changed"):
            verify_native_diagnostics(audit, "server", files)
