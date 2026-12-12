"""Contracts for the developer-only client export check; no mod launch in this suite."""
import argparse
from io import BytesIO
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fabric_knot_weave as w
from fabric.route import Refused, digest, render_json


ARCHIVE = digest(b"archive")
TARGET = "net/minecraft/class_42$class_5"
MIXIN = "example/client/Bridge"
OPTIONS = "profile.properties"
FINAL = b"# generated\nother = true\nuseOption = false\n"


def profile():
    return {"kind":w.KIND, "archive_sha256":ARCHIVE, "configuration":{OPTIONS:{"useOption":False}},
            "observed_config_sha256":{OPTIONS:digest(FINAL)}}


def controls():
    refs = {MIXIN:{"field":"field_123:Z"}}
    return {
        "fabric.mod.json":{"id":"example", "version":"2.5.0", "depends":{"minecraft":"1.21.1"},
                           "mixins":["client.mixin.json"]},
        "client.mixin.json":{"package":"example.client", "required":True, "client":["Bridge"],
                             "injectors":{"defaultRequire":1}, "refmap":"references.json", "plugin":"example.Plugin"},
        "references.json":{"mappings":refs, "data":{"named:intermediary":refs}},
        MIXIN+".class":b"not loaded",
        "example/Plugin.class":b"not loaded",
    }


def archive(entries):
    buf = BytesIO()
    with ZipFile(buf,"w") as jar:
        for key,value in entries.items():
            jar.writestr(key, value if isinstance(value,bytes) else render_json(value))
    return buf.getvalue(), {"archive_entries":len(entries), "mixin_owners":1,
                           "ap":{"refmap_sha256":digest(render_json(entries["references.json"])), "refmap_owners":1}}


class LaunchContracts(unittest.TestCase):
    def test_refuse_implicit_launch_or_unpinned_build_before_any_tool(self):
        with patch.object(w.build,"run") as invoke:
            for allowed,pin in ((False,ARCHIVE), (True,""), (True,"missing")):
                with self.assertRaises(Refused):
                    w.inspect_input(argparse.Namespace(allow_reviewed_knot_code=allowed, trusted_build_sha256=pin))
            invoke.assert_not_called()

    def test_input_and_output_paths_are_disjoint(self):
        with tempfile.TemporaryDirectory() as raw, patch.object(w,"inspect_input") as load:
            root = Path(raw).resolve()
            fields = ("src","projected","lock","build","profile","toolchain","intent","projection","client_profile","out")
            for key in fields[:-1]:
                args = argparse.Namespace(**{k:root/k for k in fields})
                args.out = getattr(args,key)
                with self.assertRaises(Refused):
                    w.run(args)
            args = argparse.Namespace(**{k:root/k for k in fields}, reuse_weave_sha256="")
            with self.assertRaises(Refused):
                w.run(args)
            load.assert_not_called()

    def test_literal_config_and_changed_effective_value(self):
        p = profile()
        self.assertEqual(w.config_bytes(p),{OPTIONS:b"useOption=false\n"})
        with tempfile.TemporaryDirectory() as raw:
            root = Path(raw).resolve()
            (root/OPTIONS).write_bytes(FINAL)
            w.verify_config(root,p["observed_config_sha256"],w.config_bytes(p))
            for change in (b"useOption=true\n",b"other=true\n",FINAL+FINAL,b"useOption=fal\\\nse\n"):
                (root/OPTIONS).write_bytes(change)
                with self.assertRaises(Refused):
                    w.verify_config(root,{OPTIONS:digest(change)},w.config_bytes(p))
            (root/OPTIONS).write_bytes(FINAL)
            (root/"extra").touch()
            with self.assertRaises(Refused):
                w.verify_config(root,p["observed_config_sha256"],w.config_bytes(p))

    def test_reject_hidden_config_or_relaxed_profiles(self):
        for delta in ({"archive_sha256":"bad"},{"observed_config_sha256":{}},
                      {"configuration":{OPTIONS:{"a":"false"}}},
                      {"configuration":{OPTIONS:{"a\nb":True}}},
                      {"configuration":{OPTIONS:{"a":1}}},
                      {"configuration":{}, "observed_config_sha256":{"../x.properties":ARCHIVE}},
                      {"configuration":{}, "observed_config_sha256":{"a.properties":ARCHIVE,"A.properties":ARCHIVE}},
                      {"extra_jvm_args":[]},{"assume_pass":True}):
            with self.subTest(delta=delta),self.assertRaises(Refused):
                w.config_bytes({**profile(),**delta})

    def test_mixin_list_and_ap_namespace_are_archive_bound(self):
        entries = controls()
        mod,version,plan = w.mixin_plan(*archive(entries))
        self.assertEqual((mod,version),("example","2.5.0"))
        self.assertEqual(plan,{"mixins":[MIXIN], "mappings":entries["references.json"]["mappings"]})
        archive_bytes,measurement = archive(entries)
        for key in ("archive_entries","mixin_owners"):
            with self.assertRaises(Refused):
                w.mixin_plan(archive_bytes,{**measurement,key:measurement[key]+1})
        for change in ({"refmap_sha256":ARCHIVE},{"refmap_owners":0}):
            with self.assertRaises(Refused):
                w.mixin_plan(archive_bytes,{**measurement,"ap":{**measurement["ap"],**change}})

    def test_refuse_other_launch_paths_and_ambiguous_owners(self):
        for delta in ({"entrypoints":{"main":["example.Main"]}},{"initializer":"X"},{"jars":[]},
                      {"languageAdapters":{}},{"accessWidener":"x"},{"environment":"server"},
                      {"depends":{"minecraft":"*"}},{"id":"minecraft"},{"mixins":[]},
                      {"mixins":["client.mixin.json","client.mixin.json"]}):
            entries = controls()
            entries["fabric.mod.json"].update(delta)
            with self.subTest(delta=delta),self.assertRaises(Refused):
                w.mixin_plan(*archive(entries))
        for key in ("nested.jar","META-INF/services/other","META-INF/versions/21/A.class"):
            with self.subTest(key=key),self.assertRaises(Refused):
                w.mixin_plan(*archive({**controls(),key:b"reject"}))

    def test_refuse_missing_mixin_disabling_and_unowned_ap_values(self):
        for delta in ({"plugin":"example.Gone"},{"required":False},{"client":["Absent"]},
                      {"client":["Bridge","Bridge"]},{"injectors":{"defaultRequire":True}},
                      {"server":["Bridge"]},{"client":[]},{"mixins":["Bridge"]}):
            entries = controls()
            entries["client.mixin.json"].update(delta)
            with self.subTest(delta=delta),self.assertRaises(Refused):
                w.mixin_plan(*archive(entries))
        for change in ({"data":{}},{"data":{"named:intermediary":{}}},
                       {"mappings":{"other":{}}, "data":{"named:intermediary":{"other":{}}}}):
            entries = controls()
            entries["references.json"].update(change)
            with self.subTest(change=change),self.assertRaises(Refused):
                w.mixin_plan(*archive(entries))

class Observations(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.folder = self.root/"observation"
        self.folder.mkdir()
        self.log = f"MODPORTER_KNOT_LOAD {TARGET}\nMODPORTER_KNOT_END 1\n".encode()
        self.row = {"mixin":MIXIN, "owner":TARGET, "fields":[],
                    "methods":[{"member":"replaced()V", "role":"injection/Inject",
                                "placement":{"hits":["method_4()V"],"absentAliases":["alias"]}}]}
        self.identity = {"source":ARCHIVE}
        self.pin = digest(render_json(self.identity))
        self.config = profile()["observed_config_sha256"]
        self.info = ("example","2.5.0",{"mixins":[MIXIN]})
        self.data = {"kind":w.KIND, "status":w.LABEL, **w.FLAGS, "loaded_mod":"example","version":"2.5.0",
                     "inputs":self.identity,"inputs_sha256":self.pin,"observed":[self.row],
                     "totals":w.summarize([self.row],[MIXIN],[TARGET]),"config_sha256":self.config,
                     "inspector_sha256":{"ReadWeave.class":ARCHIVE},
                     "exported_sha256":{TARGET+".class":ARCHIVE},"log_sha256":digest(self.log)}
        (self.folder/"knot.log").write_bytes(self.log)

    def save(self, **delta):
        raw = render_json({**self.data,**delta})
        (self.folder/w.RECORD).write_bytes(raw)
        return digest(raw)

    def cached(self, pin, fingerprint=None):
        return w.reuse(self.folder,pin,fingerprint or self.pin,self.root/"build",self.info,self.config)

    def test_no_cross_tier_success_or_new_launch_on_reuse(self):
        pin = self.save()
        self.assertEqual(self.cached(pin)["actual_calls"],1)
        args = argparse.Namespace(**{k:self.root/k for k in
            ("src","projected","lock","build","profile","toolchain","intent","projection","client_profile")},
            out=self.folder, reuse_weave_sha256=pin)
        info = {**self.identity,"archive_sha256":ARCHIVE}
        self.identity = info
        args.reuse_weave_sha256 = self.save(inputs=info,inputs_sha256=digest(render_json(info)))
        with patch.object(w,"inspect_input",return_value=(info,{},self.config,b"unused","name.jar",self.info)), \
             patch.object(w,"perform") as execute:
            report = w.run(args)
            self.assertEqual(report["mode"],"REUSED_EXACT_WEAVE")
            for name in ("loom_primary","linux_candidate","linux_headless","provider_launch","dedicated_server"):
                self.assertEqual(report[name],"NOT_RUN")
            self.assertEqual(report["handoff"],"NOT_ADMITTED")
            info["source"] = digest(b"changed")
            with self.assertRaises(Refused):
                w.run(args)
            execute.assert_not_called()

    def test_reject_altered_receipt_inputs_and_promotions(self):
        for delta in ({"kind":"anything"},{"linux_candidate":"PASS"},{"handoff":"ADMITTED"},{"inputs":{}},
                      {"observed":[]},{"exported_sha256":{}},{"inspector_sha256":{}},{"version":"new"},
                      {"totals":{**self.data["totals"],"actual_calls":0}},{"config_sha256":{}}):
            with self.subTest(delta=delta), self.assertRaises(Refused):
                self.cached(self.save(**delta))
        good = self.save()
        with self.assertRaises(Refused):
            self.cached(good,ARCHIVE)
        with self.assertRaises(Refused):
            self.cached(ARCHIVE)
        (self.folder/"knot.log").write_bytes(self.log+b"changed\n")
        with self.assertRaises(Refused):
            self.cached(good)
        (self.folder/"knot.log").write_bytes(self.log)
        (self.folder/"extra.jar").touch()
        with self.assertRaises(Refused):
            self.cached(good)

    def test_reject_missing_or_duplicate_handlers_and_unseen_targets(self):
        for rows in ([], [self.row,self.row], [{**self.row,"methods":[]}],
                     [{**self.row,"methods":self.row["methods"]*2}],
                     [{**self.row,"mixin":"Other"}], [{**self.row,"owner":"Other"}]):
            with self.assertRaises(Refused):
                w.summarize(rows,[MIXIN],[TARGET])
        hits = self.row["methods"][0]["placement"]["hits"]
        hits.extend(hits)
        with self.assertRaises(Refused):
            w.summarize([self.row],[MIXIN],[TARGET])
        hits.clear()
        with self.assertRaises(Refused):
            w.summarize([self.row],[MIXIN],[TARGET])

    def test_requires_exact_load_markers_and_no_failures(self):
        log = self.log.decode()
        w.verify_log(log,[TARGET])
        for text in ("",log*2,log.replace("END 1","END 0"),log+"FATAL",log+"[ERROR] F"):
            with self.assertRaises(Refused):
                w.verify_log(text,[TARGET])

    def test_no_missing_additional_or_linked_exports(self):
        folder = self.root/"class"
        member = folder/(TARGET+".class")
        member.parent.mkdir(parents=True)
        with self.assertRaises(Refused):
            w.observed_tree(folder,[TARGET],[MIXIN])
        member.write_bytes(b"x")
        self.assertEqual(w.observed_tree(folder,[TARGET],[MIXIN]),{TARGET+".class":digest(b"x")})
        other = folder/"Other.class"
        other.write_bytes(b"extra")
        with self.assertRaises(Refused):
            w.observed_tree(folder,[TARGET],[MIXIN])
        other.unlink()
        member.unlink()
        member.symlink_to(self.folder/"knot.log")
        with self.assertRaises(Refused):
            w.observed_tree(folder,[TARGET],[MIXIN])


if __name__ == "__main__":
    unittest.main()
