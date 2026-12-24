from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_forge1192_backport_rule_scope as gate


class Forge1192BackportRuleScopeTest(unittest.TestCase):
    def test_current_backend_passes(self):
        repo = Path(__file__).resolve().parents[2]
        self.assertEqual(list(gate.findings(repo)), [])

    def test_rejects_mod_identity_replay_and_reflection(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            backend = root / "backends/forge-1.20.1-to-forge-1.19.2/src/main/kotlin"
            backend.mkdir(parents=True)
            (backend / "Bad.kt").write_text(
                'val a = "constructionwand"\n'
                'val b = "Class.forName(x)"\n',
                encoding="utf-8",
            )
            (backend / "delta.tsv").write_text("x\ty\n", encoding="utf-8")
            issues = list(gate.findings(root))
            self.assertTrue(any("benchmark mod identity" in x for x in issues))
            self.assertTrue(any("reflection API emission" in x for x in issues))
            self.assertTrue(any("replay" in x for x in issues))

    def test_rejects_net_new_reflection_in_converted_project(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            up = root / "up"
            conv = root / "conv"
            up.mkdir()
            conv.mkdir()
            (up / "A.java").write_text("class A {}\n", encoding="utf-8")
            (conv / "A.java").write_text('class A { void f() { ObfuscationReflectionHelper.getPrivateValue(); } }\n', encoding="utf-8")
            issues = gate.reflection_regression_findings(up, conv)
            self.assertEqual(len(issues), 2)


if __name__ == "__main__":
    unittest.main()
