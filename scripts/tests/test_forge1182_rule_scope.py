import tempfile
import unittest
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_forge1182_rule_scope as gate


class VerifyForge1182RuleScopeTest(unittest.TestCase):
    def test_clean_backend_passes(self):
        repo = Path(__file__).resolve().parents[2]
        self.assertEqual([], list(gate.findings(repo)))

    def test_rejects_mod_identity_and_reflection(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            backend = root / "backends/forge-1.16.5-to-forge-1.18.2/src/main/kotlin"
            backend.mkdir(parents=True)
            (backend / "Bad.kt").write_text(
                'val x = "randompatches"\nval y = "ObfuscationReflectionHelper.getPrivateValue("',
                encoding="utf-8",
            )
            issues = list(gate.findings(root))
            self.assertEqual(2, len(issues))

    def test_rejects_net_new_reflection(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            up = root / "up/src/main/java"
            conv = root / "conv/src/main/java"
            up.mkdir(parents=True)
            conv.mkdir(parents=True)
            (up / "A.java").write_text("class A {}\n", encoding="utf-8")
            (conv / "A.java").write_text("class A { void f() { Class.forName(\"x\"); } }\n", encoding="utf-8")
            issues = gate.reflection_regression_findings(root / "up", root / "conv")
            self.assertEqual(2, len(issues))


if __name__ == "__main__":
    unittest.main()
