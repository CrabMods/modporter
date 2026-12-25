from pathlib import Path
import sys
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_neo1211_backport_rule_scope as gate


class Neo1211BackportRuleScopeTest(unittest.TestCase):
    def test_current_backend_passes(self):
        repo = Path(__file__).resolve().parents[2]
        self.assertEqual(list(gate.findings(repo)), [])

    def test_rejects_mod_identity_replay_and_reflection(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            backend = root / "backends/neoforge-1.21.1-to-forge-1.20.1/src/main/kotlin"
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

    def test_packaged_jar_checks(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            good_jar = root / "good.jar"
            with ZipFile(good_jar, "w") as zf:
                zf.writestr("com/modporter/rules/neoforge1211toforge1201/Provider.class", b"\xca\xfe\xba\xbe")
                zf.writestr("rules/neoforge1211toforge1201/api-types.json", '{"types":[]}')
            self.assertEqual(list(gate.packaged_findings(good_jar)), [])

            bad_jar = root / "bad.jar"
            with ZipFile(bad_jar, "w") as zf:
                zf.writestr("com/modporter/rules/neoforge1211toforge1201/Provider.class", b"\xca\xfe\xba\xbe")
                zf.writestr("rules/neoforge1211toforge1201/reverse-deps.json", '{"notes":"Construction Wand"}')
            issues = list(gate.packaged_findings(bad_jar))
            self.assertTrue(any("benchmark mod identity" in x for x in issues))

            empty_jar = root / "empty.jar"
            with ZipFile(empty_jar, "w") as zf:
                zf.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
            self.assertTrue(any("Missing neoforge1211toforge1201" in x for x in gate.packaged_findings(empty_jar)))

    def test_rejects_net_new_reflection_in_converted_project(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            up = root / "up"
            conv = root / "conv"
            up.mkdir()
            conv.mkdir()
            (up / "A.java").write_text("class A {}\n", encoding="utf-8")
            (conv / "A.java").write_text(
                "class A { void f() { ObfuscationReflectionHelper.getPrivateValue(); } }\n",
                encoding="utf-8",
            )
            issues = gate.reflection_regression_findings(up, conv)
            self.assertEqual(len(issues), 2)


if __name__ == "__main__":
    unittest.main()
