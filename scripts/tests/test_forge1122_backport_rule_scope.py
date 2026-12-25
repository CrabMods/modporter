import sys
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import verify_forge1122_backport_rule_scope as scope


class Forge1122BackportRuleScopeTest(unittest.TestCase):
    def test_production_backend_is_clean(self):
        self.assertEqual(list(scope.findings(ROOT)), [])

    def test_rejects_mod_identity_replay_and_reflection_emission(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            src = root / "backends/forge-1.16.5-to-forge-1.12.2/src/main/kotlin/Bad.kt"
            src.parent.mkdir(parents=True)
            src.write_text('val x = "hotbath"\nval c = Class.forName("a.B")\n', encoding="utf-8")
            (src.parent / "author.tsv").write_text("a\tb\n", encoding="utf-8")
            hits = list(scope.findings(root))
            self.assertTrue(any("benchmark mod identity" in h for h in hits), hits)
            self.assertTrue(any("reflection API emission" in h for h in hits), hits)
            self.assertTrue(any("replay" in h for h in hits), hits)

    def test_packaged_jar_check_and_reflection_regression(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            ok_jar = tmp_path / "ok.jar"
            with ZipFile(ok_jar, "w") as zf:
                zf.writestr("com/modporter/rules/forge1165to1122/Provider.class", b"\xca\xfe\xba\xbe")
                zf.writestr("routes/forge1165to1122/class-renames.tsv", "a.B\tc.D\n")
            self.assertEqual(list(scope.packaged_findings(ok_jar)), [])

            bad_jar = tmp_path / "bad.jar"
            with ZipFile(bad_jar, "w") as zf:
                zf.writestr("routes/forge1165to1122/target.tsv", "x\n")
            bad_hits = list(scope.packaged_findings(bad_jar))
            self.assertTrue(any("Missing forge1165to1122 backend classes" in h for h in bad_hits), bad_hits)
            self.assertTrue(any("replay" in h for h in bad_hits), bad_hits)

            up = tmp_path / "up"
            conv = tmp_path / "conv"
            up.mkdir()
            conv.mkdir()
            (up / "A.java").write_text("class A {}\n", encoding="utf-8")
            (conv / "A.java").write_text("class A { void f() throws Exception { Class.forName(\"x\"); } }\n", encoding="utf-8")
            self.assertTrue(scope.reflection_regression_findings(up, conv))


if __name__ == "__main__":
    unittest.main()
