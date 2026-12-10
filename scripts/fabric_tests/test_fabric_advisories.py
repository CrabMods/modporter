"""Soft, nonbinding Fabric metadata is preserved; no Solver build or game claim."""
import json
from zipfile import ZipFile

import test_fabric_handoff as handoff
import test_fabric_port as fixture
from fabric.route import MOD_FILE, RECEIPT, digest, render_json


class FabricAdvisoryTests(fixture.unittest.TestCase):
    setUp = fixture.FabricPortTests.setUp
    put = staticmethod(fixture.FabricPortTests.put)
    cli = fixture.FabricPortTests.cli
    h1 = handoff.FabricHandoffTests.h1
    make_inputs = handoff.FabricHandoffTests.make_inputs
    admission = handoff.FabricHandoffTests.admission
    recommend = {"recommended-view":"*"}
    conflicts = {"side-panel":"*","other-visuals":"*"}

    def manifest(self, **extra):
        self.put(self.src, MOD_FILE, render_json(self.metadata | extra))

    def test_soft_no_presence_or_install_gate_and_unchanged_two_hops(self):
        for i,fields in enumerate(({"recommends":self.recommend},
                                   {"conflicts":self.conflicts},
                                   {"recommends":self.recommend,"conflicts":self.conflicts})):
            self.manifest(**fields)
            out=self.root / f"advisory-{i}"
            result=self.cli("chain",out=out)
            self.assertEqual(0,result.returncode,result.stderr)
            for to in ("1.21.1","26.1.2"):
                stage=out/("fabric-"+to)
                doc=json.loads((stage/MOD_FILE).read_bytes())
                self.assertEqual(fields,{k:doc[k] for k in ("recommends","conflicts") if k in doc})
                self.assertEqual({"fabricloader","minecraft","java"},set(doc["depends"]))
                self.assertNotIn("breaks",doc)
                receipt=json.loads((stage/RECEIPT).read_bytes())
                self.assertEqual("NOT_VERIFIED",receipt["strict"])

    def test_malformed_unknown_or_non_optionals_refuse_without_mutation(self):
        for fields, explanation in (
            ({"recommends":None},"bounded advisory map"), ({"conflicts":{}},"bounded advisory map"),
            ({"recommends":{"some-mod":">=1.0"}},"literal wildcard"),
            ({"conflicts":{"some-mod":["*"]}},"literal wildcard"),
            ({"recommends":{"some-mod":" * "}},"literal wildcard"),
            ({"conflicts":{"fabricloader":"*"}},"distinct optional third-party mod"),
            ({"recommends":{"fabric-api-base":"*"}},"distinct optional third-party mod"),
            ({"recommends":{"fixturemod":"*"}},"distinct optional third-party mod"),
            ({"conflicts":{"some-mod":"*"},"recommends":{"some-mod":"*"}},"distinct optional third-party mod"),
            ({"conflicts":{"some-mod":"*"},"breaks":{"some-mod":"<1.0.0"}},"distinct optional third-party mod"),
            ({"conflicts":self.conflicts,"breaks":{"hard-mod":"<=1.0"}},"strict semantic version upper bound"),
        ):
            with self.subTest(fields=fields):
                self.manifest(**fields)
                target=self.root/"refused"
                planned=self.cli("port",target="1.21.1",out=target)
                self.assertEqual(2,planned.returncode,planned.stderr)
                self.assertIn(explanation,planned.stderr)
                self.assertFalse(target.exists())

    def test_h1_archive_requires_exact_soft_kind_and_author_predicates(self):
        self.manifest(recommends=self.recommend,conflicts=self.conflicts,breaks={"hard-visual":"<1.2.0"})
        mid,binding=self.h1()
        orig=json.loads((mid/MOD_FILE).read_bytes())
        for label,patch in (
            ("preserved",lambda d: None),
            ("dropped",lambda d: d.pop("conflicts")),
            ("stronger",lambda d: d["depends"].update(d.pop("recommends"))),
            ("converted-to-hard",lambda d: d["breaks"].update(d.pop("conflicts"))),
            ("changed",lambda d: d["conflicts"].update({"side-panel":">=1.0"})),
        ):
            with self.subTest(label=label):
                expected=dict(orig)
                expected["depends"]=dict(orig["depends"])
                expected["breaks"]=dict(orig["breaks"])
                expected["conflicts"]=dict(orig["conflicts"])
                patch(expected)
                jar,receipt,_=self.make_inputs(mid,binding,name=label+".jar")
                with ZipFile(jar) as old: cls=old.read("demo/Example.class")
                with ZipFile(jar,"w") as new:
                    new.writestr("fabric.mod.json",render_json(expected))
                    new.writestr("demo/Example.class",cls)
                claim=json.loads(receipt.read_bytes())
                claim["archive"] |= {"sha256":digest(jar.read_bytes()),"bytes":jar.stat().st_size}
                receipt.write_bytes(render_json(claim))
                out=self.root/label
                result=self.cli("port",mid,out,"26.1.2",self.src,
                                handoff=self.admission(jar,receipt,digest(receipt.read_bytes())))
                self.assertEqual(0 if label=="preserved" else 2,result.returncode,result.stderr)
                self.assertEqual(label=="preserved",out.exists())
                if label!="preserved":
                    self.assertIn("metadata does not match replayed source",result.stderr)
