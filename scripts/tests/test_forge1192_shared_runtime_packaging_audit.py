"""Canonical JVM class owner and archive receipt tests; native Forge is verified separately."""
from argparse import Namespace
from contextlib import redirect_stdout
from importlib.util import module_from_spec, spec_from_file_location
import io
import json
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import zipfile

HERE = Path(__file__).resolve().parents[1]
SPEC = spec_from_file_location("modporter_forge1192_test_audit", HERE / "forge1192-legacy-predicate-runtime.py")
TOOL = module_from_spec(SPEC)
sys.modules[SPEC.name] = TOOL
SPEC.loader.exec_module(TOOL)


@unittest.skipUnless(shutil.which("javac"), "The audit test fixture needs javac")
class SharedRuntimePackagingAuditTest(unittest.TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()

    def classes(self, sources):
        root = self.root / ("sources-"+str(len(list(self.root.iterdir()))))
        out = root / "compiled"
        root.mkdir()
        out.mkdir()
        code = []
        for name, source in sources.items():
            f = root / name
            f.write_text(source, encoding="utf-8")
            code.append(str(f))
        subprocess.run(["javac","--release","17","-proc:none","-d",str(out),*code],check=True,capture_output=True)
        return {p.relative_to(out).as_posix():p.read_bytes() for p in out.rglob("*.class")}

    def jar(self, mod, entries, *, config_add="", jar_name=None):
        path = self.root / ((jar_name or mod)+".jar")
        with zipfile.ZipFile(path,"x") as out:
            out.writestr("META-INF/mods.toml", (
                'modLoader="javafml"\nloaderVersion="[43,44)"\nlicense="MIT"\n[[mods]]\n'
                f'modId="{mod}"\nversion="1"\ndisplayName="Fixture"\n' + config_add
            ).encode())
            for k,v in entries.items():
                out.writestr(k,v)
        return path

    def audit(self,*paths):
        capture=io.StringIO()
        code=0
        with redirect_stdout(capture):
            try:
                TOOL.audit(Namespace(consumer=paths))
            except SystemExit as e:
                code=e.code
        return code,json.loads(capture.getvalue())

    def test_reserved_package_collision_even_with_distinct_classes(self):
        a=self.classes({"Before.java":"package com.modporter.compat.forge1192; public class Before {}"})
        b=self.classes({"After.java":"package com.modporter.compat.forge1192; public class After {}"})
        code, items=self.audit(self.jar("testalpha",a),self.jar("testbeta",b))
        self.assertEqual(code,1)
        self.assertIn("SPLIT_COMPATIBILITY_PACKAGE com/modporter/compat/forge1192 testalpha,testbeta",items["findings"])

    def test_string_that_looks_like_a_runtime_owner_is_not_a_reference(self):
        a=self.classes({"Foo.java":'''package fixture;
          public final class Foo {
            public static String value(){return "com/modporter/compat/forge1192/predicate/LegacyBlockPredicates";}
          }'''})
        code, items=self.audit(self.jar("testalpha",a))
        self.assertEqual(code,0)
        self.assertEqual(items["verifiedFamilies"],{})

    def test_identical_metadata_cannot_admit_altered_nested_payload(self):
        runtime=self.root/"runtime.jar"
        with zipfile.ZipFile(runtime,"x") as f:
            f.writestr("sample","checked only by a pin fixture")
        payload=runtime.read_bytes()
        fake=TOOL.FAMILIES["predicate"]._replace(runtime=TOOL.sha256(payload).hexdigest())
        mod_id,_,api,identifier,nested=TOOL.runtime_parts(fake)
        code=self.classes({
            "LegacyBlockPredicates.java":"package "+api.replace("/",".")+"; public final class LegacyBlockPredicates {}",
            "Subject.java":"package fixture; public class Subject { Object use(){return new "+api.replace("/",".")+".LegacyBlockPredicates();} }"
        })
        outer={"fixture/Subject.class":code["fixture/Subject.class"],
          "META-INF/jarjar/metadata.json":json.dumps({"jars":[{"identifier":identifier,"version":
            {"range":"[0.1.0]","artifactVersion":"0.1.0"},"path":nested,"isObfuscated":True}]}).encode()}
        with patch.dict(TOOL.FAMILIES,{"predicate":fake}):
            def inj(mod, variant):
                cfg=f'\n[[dependencies.{mod}]]\nmodId="{mod_id}"\nmandatory=true\nversionRange="[0.1.0]"\nordering="AFTER"\nside="BOTH"\n'
                return self.jar(mod,{**outer,nested:variant},config_add=cfg)
            a=inj("testalpha",payload)
            bad=inj("testbeta",payload+b"not the reviewed bytes")
            rc, data=self.audit(a,bad)
            self.assertEqual(rc,1)
            self.assertEqual(data["findings"],["RUNTIME_DIGEST_MISMATCH testbeta predicate","UNSATISFIED_RUNTIME testbeta predicate"])
            rc, data=self.audit(a)
            self.assertEqual(rc,0)
            self.assertIn("testalpha",data["verifiedFamilies"]["predicate"])


if __name__ == "__main__":
    unittest.main()
