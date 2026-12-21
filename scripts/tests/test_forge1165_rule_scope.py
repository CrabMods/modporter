from pathlib import Path
import sys
import tempfile
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from verify_forge1165_rule_scope import (
    BACKEND_MAIN,
    SHARED_RUNTIME,
    findings,
    packaged_findings,
    reflection_regression_findings,
)


class Forge1165RuleScopeTest(unittest.TestCase):
    def test_rejects_benchmark_mod_identities_and_reflection_emitters(self):
        with tempfile.TemporaryDirectory() as scratch:
            repo = Path(scratch)
            src = repo / BACKEND_MAIN / "kotlin/com/modporter/rules/forge1122to1165"
            src.mkdir(parents=True)
            (src / "GenericPass.kt").write_text(
                'val owner = "net.minecraft.block.Block"\n',
                encoding="utf-8",
            )
            self.assertEqual([], list(findings(repo)))

            (src / "BadMod.kt").write_text(
                'val id = "openblocks"\n',
                encoding="utf-8",
            )
            (src / "ReflectEmit.kt").write_text(
                'val tmpl = "ObfuscationReflectionHelper.getPrivateValue(A.class, x, \\"field_1\\")"\n',
                encoding="utf-8",
            )
            rt = repo / SHARED_RUNTIME / "example-1.0.0"
            rt.mkdir(parents=True)
            (rt / "Helper.java").write_text(
                'Class.forName("com.example.Foo");\n',
                encoding="utf-8",
            )
            hits = [hit.rsplit("/", 1)[-1] for hit in findings(repo)]
            self.assertCountEqual(
                [
                    "BadMod.kt:1: benchmark mod identity",
                    "ReflectEmit.kt:1: reflection API emission",
                    "Helper.java:1: reflection API emission",
                ],
                hits,
            )

    def test_checks_packaged_jar_and_reflection_diff_audit(self):
        with tempfile.TemporaryDirectory() as scratch:
            root = Path(scratch)
            jar = root / "modporter.jar"
            with ZipFile(jar, "w") as archive:
                archive.writestr("com/modporter/rules/forge1122to1165/Rule.class", b"\xca\xfe\0familiarfauna\0")
            self.assertEqual(1, len(list(packaged_findings(jar))))

            upstream = root / "up"
            converted = root / "out"
            (upstream / "src/main/java/com/example").mkdir(parents=True)
            (converted / "src/main/java/com/example").mkdir(parents=True)
            (upstream / "src/main/java/com/example/Mod.java").write_text("class Mod {}", encoding="utf-8")
            (converted / "src/main/java/com/example/Mod.java").write_text("class Mod {}", encoding="utf-8")
            self.assertEqual([], reflection_regression_findings(upstream, converted))

            (converted / "src/main/java/com/example/Mod.java").write_text(
                "class Mod { void x() throws Exception { Class.forName(\"a\"); } }",
                encoding="utf-8",
            )
            self.assertEqual(2, len(reflection_regression_findings(upstream, converted)))


if __name__ == "__main__":
    unittest.main()
