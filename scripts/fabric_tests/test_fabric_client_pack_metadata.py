"""Fabric client pack projection, no game or other loader build."""
from io import BytesIO
import json
from zipfile import ZipFile
import unittest

import test_fabric_handoff as existing
from fabric.route import BUILD, RECEIPT, digest, render_json, scan


class ClientPackTests(unittest.TestCase):
    setUp = existing.FabricHandoffTests.setUp
    put = staticmethod(existing.FabricHandoffTests.put)
    cli = existing.FabricHandoffTests.cli
    h1 = existing.FabricHandoffTests.h1
    make_inputs = existing.FabricHandoffTests.make_inputs
    admission = existing.FabricHandoffTests.admission
    pack = "owned/resources/pack.mcmeta"
    description = "作者のパック \"%1$s\" literal"

    def source_pack(self, document=None, with_assets=True):
        build = self.src / BUILD
        build.write_bytes(build.read_bytes() + b"sourceSets.main.resources.srcDirs += 'owned/resources'\n")
        if with_assets:
            self.put(self.src, "src/main/resources/assets/fixturemod/lang/en_us.json",
                     '{"gui.fixturemod.hello":"Hello"}')
        if document is None:
            document = {"pack": {"description": self.description, "pack_format": 15}}
        self.put(self.src, self.pack, document if isinstance(document, str) else json.dumps(document))

    def test_two_hop_profiles_only_touch_authored_integer_then_exact_tuple(self):
        self.source_pack()
        old = scan(self.src)
        folder = self.root / "chain-with-pack"
        run = self.cli("chain", self.src, folder)
        self.assertEqual(run.returncode, 0, run.stderr)
        h1, h2 = [scan(folder / ("fabric-" + release)) for release in ("1.21.1", "26.1.2")]
        self.assertEqual(json.loads(h1[self.pack].contents),
                         {"pack": {"description": self.description, "pack_format": 34}})
        self.assertEqual(json.loads(h2[self.pack].contents),
                         {"pack": {"description": self.description, "min_format": [84, 0], "max_format": [84, 0]}})
        self.assertEqual(h1[self.pack].mode, old[self.pack].mode)
        self.assertEqual(h2[self.pack].mode, old[self.pack].mode)
        self.assertEqual(scan(self.src), old)
        for tree, previous in ((h1, old), (h2, h1)):
            change = json.loads(tree[RECEIPT].contents)["changes"][self.pack]
            self.assertEqual((change["before_sha256"], change["after_sha256"]),
                             (digest(previous[self.pack].contents), digest(tree[self.pack].contents)))

    def test_with_no_pack_no_synthesis(self):
        out = self.root / "no-pack"
        run = self.cli("chain", self.src, out)
        self.assertEqual(run.returncode, 0, run.stderr)
        for tag in ("fabric-1.21.1", "fabric-26.1.2"):
            self.assertFalse(any(name.endswith("pack.mcmeta") for name in scan(out / tag)))

    def test_author_legacy_format_and_unproven_schema_refuse(self):
        self.source_pack()
        path = self.src / self.pack
        dest = self.root / "not-written"
        for doc, why in (
            ('{"pack":{"description":"Old standalone compatibility","pack_format":1}}', "does not match the 1.20.1"),
            ('{"pack":{"description":"Other input","pack_format":34}}', "does not match the 1.20.1"),
            ('{"pack":{"description":"ss","pack_format":true}}', "does not match the 1.20.1"),
            ('{"pack":{"description":{"text":"rich"},"pack_format":15}}', "literal description"),
            ('{"pack":{"description":"ss","pack_format":15,"supported_formats":[15,34]}}', "single-format"),
            ('{"pack":{"description":"ss","pack_format":15},"overlays":{"entries":[]}}', "single-format"),
            ('{"pack":{"description":"ss","pack_format":15},"filter":{"block":[]}}', "single-format"),
            ('{"pack":{"description":"ss","pack_format":15,"pack_format":16}}', "duplicate JSON key"),
        ):
            with self.subTest(doc=doc):
                path.write_text(doc)
                run = self.cli("port", self.src, dest, "1.21.1")
                self.assertEqual(run.returncode, 2, run.stderr)
                self.assertIn(why, run.stderr)
                self.assertFalse(dest.exists())

    def test_no_pack_if_data_model_case_alias_or_unowned_active_resource(self):
        self.source_pack()
        dest = self.root / "not-written"
        for path, raw, why in (
            ("src/main/resources/data/fixturemod/recipe/a.json", "{}", "reviewed client assets only"),
            ("owned/resources/assets/fixturemod/models/gui.json", "{}", "reviewed client assets only"),
            ("src/main/resources/Pack.mcmeta", "{}", "one uniquely spelled"),
            ("owned/resources/pack.png", "an unproven pack icon", "unreviewed files"),
        ):
            with self.subTest(path=path):
                unexpected = self.put(self.src, path, raw)
                run = self.cli("port", self.src, dest, "1.21.1")
                self.assertEqual(run.returncode, 2, run.stderr)
                self.assertIn(why, run.stderr)
                self.assertFalse(dest.exists())
                unexpected.unlink()

    def test_no_assets_do_not_claim_kind(self):
        self.source_pack(with_assets=False)
        dest = self.root / "not-written"
        run = self.cli("port", self.src, dest, "1.21.1")
        self.assertEqual(run.returncode, 2, run.stderr)
        self.assertIn("reviewed client assets only", run.stderr)
        self.assertFalse(dest.exists())

    def archive(self, mid, binding, root_members):
        jar, rec, _ = self.make_inputs(mid, binding)
        out = BytesIO()
        with ZipFile(jar) as source, ZipFile(out, "w") as result:
            for name in source.namelist():
                result.writestr(name, source.read(name))
            result.writestr("assets/fixturemod/lang/en_us.json",
                            (mid / "src/main/resources/assets/fixturemod/lang/en_us.json").read_bytes())
            for name, data in root_members:
                result.writestr(name, data)
        raw = out.getvalue()
        jar.write_bytes(raw)
        receipt = json.loads(rec.read_bytes())
        receipt["archive"].update(sha256=digest(raw), bytes=len(raw))
        rec.write_bytes(render_json(receipt))
        return self.admission(jar, rec, digest(rec.read_bytes()))

    def test_handoff_admits_exact_root_not_missing_alias_or_rehashed_change(self):
        self.source_pack()
        mid, binding = self.h1()
        desired = (mid / self.pack).read_bytes()
        for members, reason in (
            ((("pack.mcmeta", desired),), None),
            ((), "missing or ambiguous root pack.mcmeta"),
            ((("Pack.mcmeta", desired),), "missing or ambiguous root pack.mcmeta"),
            ((("pack.mcmeta", desired), ("pack.mcmeta/", b"")), "missing or ambiguous root pack.mcmeta"),
            ((("pack.mcmeta", desired.replace(b"34", b"48")),), "do not match"),
        ):
            with self.subTest(reason=reason):
                proof = self.archive(mid, binding, members)
                attempt = self.cli("plan", mid, target="26.1.2", original=self.src, handoff=proof)
                self.assertEqual(attempt.returncode, 0 if reason is None else 2, attempt.stderr)
                if reason is not None:
                    self.assertIn(reason, attempt.stderr)
                else:
                    self.assertEqual(json.loads(attempt.stdout)["first_hop_build_handoff"]["archive_check"], "STRUCTURE_ONLY")


if __name__ == "__main__":
    unittest.main()
