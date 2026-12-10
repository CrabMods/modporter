"""Fabric Person metadata is unrelated to source bindings or native strict."""
import json
from zipfile import ZipFile

import test_fabric_handoff as handoff
import test_fabric_port as fixture
from fabric.route import MOD_FILE, RECEIPT, digest, render_json


class FabricContributorsTests(fixture.unittest.TestCase):
    setUp = fixture.FabricPortTests.setUp
    put = staticmethod(fixture.FabricPortTests.put)
    cli = fixture.FabricPortTests.cli
    h1 = handoff.FabricHandoffTests.h1
    make_inputs = handoff.FabricHandoffTests.make_inputs
    admission = handoff.FabricHandoffTests.admission

    author_list = ["Original author"]
    people = ["元 \"作者\" 🙂", {"name": "  Deliberate  spaces  ", "contact": {
              "email": "example@example.invalid", "homepage": "https://example.invalid/é?a=1&b=2"}},
              {"name": "No contact"}, {"name": "Empty contact", "contact": {}},
              "Original author", "元 \"作者\" 🙂"]

    def manifest(self, **opts):
        self.put(self.src, MOD_FILE, render_json(self.metadata | opts))

    def test_two_hops_preserve_original_order_repeat_strings_objects_and_authors(self):
        for contributors in (self.people, []):
            self.manifest(contributors=contributors, authors=self.author_list)
            out = self.root / ("empty" if not contributors else "attribution")
            result = self.cli("chain", out=out)
            self.assertEqual(0, result.returncode, result.stderr)
            for version in ("1.21.1", "26.1.2"):
                stage = out / ("fabric-" + version)
                output = json.loads((stage / MOD_FILE).read_bytes())
                self.assertEqual(contributors, output["contributors"])
                self.assertEqual(self.author_list, output["authors"])
                self.assertEqual("NOT_VERIFIED", json.loads((stage / RECEIPT).read_bytes())["strict"])
        self.manifest(authors=self.author_list)
        out = self.root / "absent"
        result = self.cli("chain", out=out)
        self.assertEqual(0,result.returncode,result.stderr)
        self.assertNotIn("contributors", json.loads((out / "fabric-26.1.2" / MOD_FILE).read_bytes()))

    def test_malformed_and_out_of_scope_read_fail_without_output(self):
        for contributors in (None, {}, "single", [""] , [42], [{}], [{"name": 1}],
                             [{"name":"Alice", "contact":[]}],
                             [{"name":"Alice", "contact":{"homepage":{"url":"no"}}}],
                             [{"name":"Alice", "role":"dev"}], ["Alias"]*257):
            with self.subTest(contributors=contributors):
                self.manifest(contributors=contributors)
                out = self.root / "refused"
                result = self.cli("port", target="1.21.1", out=out)
                self.assertEqual(2,result.returncode,result.stderr)
                self.assertIn("contributors",result.stderr)
                self.assertFalse(out.exists())
        self.manifest(contributors=self.people, custom={"test":True})
        result = self.cli("port", target="1.21.1", out=self.root/"unrelated")
        self.assertEqual(2,result.returncode,result.stderr)
        self.assertIn("unreviewed Fabric metadata fields",result.stderr)

    def test_archive_rejects_missing_reordered_or_changed_without_claiming_native(self):
        self.manifest(contributors=self.people,authors=self.author_list)
        mid, binding = self.h1()
        expected = json.loads((mid/MOD_FILE).read_bytes())
        for label,new_people in (("valid",self.people),("missing",None),("reordered",list(reversed(self.people))),
                                 ("removed-person",self.people[:-1]),
                                 ("changed-contact",self.people[:1]+[{"name":"  Deliberate  spaces  ","contact":{}}]+self.people[2:])):
            with self.subTest(label=label):
                jar, receipt,_ = self.make_inputs(mid,binding,name=label+".jar")
                with ZipFile(jar) as old: cls = old.read("demo/Example.class")
                actual=dict(expected)
                if new_people is None: actual.pop("contributors")
                else: actual["contributors"]=new_people
                with ZipFile(jar,"w") as new:
                    new.writestr("fabric.mod.json",render_json(actual))
                    new.writestr("demo/Example.class",cls)
                claim=json.loads(receipt.read_bytes())
                claim["archive"] |= {"sha256":digest(jar.read_bytes()),"bytes":jar.stat().st_size}
                receipt.write_bytes(render_json(claim))
                out=self.root/label
                result=self.cli("port",mid,out,"26.1.2",self.src,
                                handoff=self.admission(jar,receipt,digest(receipt.read_bytes())))
                self.assertEqual(0 if label=="valid" else 2,result.returncode,result.stderr)
                self.assertEqual(label=="valid",out.exists())
                if label!="valid":
                    self.assertIn("metadata does not match replayed source",result.stderr)
