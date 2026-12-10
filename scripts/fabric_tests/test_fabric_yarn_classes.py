"""Bounded Yarn class bridge tests; no Java API, build or game claim."""
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

CLI = Path(__file__).resolve().parents[1] / "fabric_yarn_classes.py"
YARN_OLD = "net/minecraft/input/A"
YARN_NEW = "net/minecraft/output/B"
PIVOT = "net/minecraft/class_41"


class FabricYarnClassTests(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.w = Path(work.name)
        self.src = self.make("source.jar", "1.20.1", [(PIVOT, YARN_OLD)])
        self.dst = self.make("target.jar", "1.21.1", [(PIVOT, YARN_NEW)])

    def make(self, path, version, rows, header="tiny\t2\t0\tintermediary\tnamed"):
        p = self.w / path
        with ZipFile(p,"w") as z:
            z.writestr("META-INF/MANIFEST.MF",f"Manifest-Version: 1.0\nMinecraft-Version-Id: {version}\n")
            z.writestr("mappings/mappings.tiny",header+"\n"+''.join(f"c\t{i}\t{n}\n" for i,n in rows))
        return p

    def assert_cli(self,*request,code=0,extra=(),src_hash=None):
        args=[sys.executable,"-B",str(CLI),"--from","1.20.1","--to","1.21.1",
              "--source-yarn",str(self.src),"--target-yarn",str(self.dst),
              "--source-sha256",src_hash or sha256(self.src.read_bytes()).hexdigest(),
              "--target-sha256",sha256(self.dst.read_bytes()).hexdigest(),*request,*extra]
        result=subprocess.run(args,capture_output=True,text=True,timeout=6)
        self.assertEqual(result.returncode,code,result.stderr)
        if code==0:return json.loads(result.stdout)
        self.assertFalse(result.stdout)
        return result.stderr

    def test_real_cli_class_and_descriptors_translated_via_intermediary(self):
        proof=self.assert_cli("--class",YARN_OLD)
        self.assertEqual((proof["intermediary"],proof["target_named"]),(PIVOT,YARN_NEW))
        self.assertEqual(proof["member_exists"],"NOT_CHECKED")
        self.assertEqual(proof["build"],"NOT_RUN")
        d=self.assert_cli("--descriptor",f"([L{YARN_OLD};ILjava/lang/String;)[[L{YARN_OLD};")
        self.assertEqual(d["target_named"],f"([L{YARN_NEW};ILjava/lang/String;)[[L{YARN_NEW};")
        self.assertEqual(d["intermediary"],f"([L{PIVOT};ILjava/lang/String;)[[L{PIVOT};")

    def test_target_same_name_without_same_id_does_not_pass(self):
        self.dst=self.make("target.jar","1.21.1",[("net/minecraft/class_99",YARN_OLD)])
        self.assertIn("no one-to-one",self.assert_cli("--class",YARN_OLD,code=2))

    def test_untrusted_or_wrong_format_archives_fail_without_output(self):
        self.assertIn("SHA-256 differs",self.assert_cli("--class",YARN_OLD,code=2,src_hash="0"*64))
        self.dst=self.make("target.jar","1.20.1",[(PIVOT,YARN_NEW)])
        self.assertIn("wrong or ambiguous Minecraft",self.assert_cli("--class",YARN_OLD,code=2))
        self.dst=self.make("target.jar","1.21.1",[(PIVOT,YARN_NEW),(PIVOT,YARN_OLD)])
        self.assertIn("ambiguous Tiny class",self.assert_cli("--class",YARN_OLD,code=2))
        self.dst=self.make("target.jar","1.21.1",[(PIVOT,YARN_NEW)],"tiny\t2\t0\tofficial\tnamed")
        self.assertIn("expected Tiny v2",self.assert_cli("--class",YARN_OLD,code=2))

    def test_malformed_or_non_class_descriptors_refuse(self):
        for d in (f"(L{YARN_OLD})V",f"(L{YARN_OLD};)Vjunk", "(V)V", "([V)V", "L;"):
            with self.subTest(d=d):self.assertIn("refused:",self.assert_cli("--descriptor",d,code=2))
