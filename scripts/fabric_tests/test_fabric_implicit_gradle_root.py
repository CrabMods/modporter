"""Maintain archive identity while retaining the author's implicit Gradle root."""
import json
from zipfile import ZipFile

import test_fabric_handoff as af
import test_fabric_port as base
from fabric.route import (ARCHIVE_NAME, BUILD, LEGACY_ARCHIVE_NAME, MOD_FILE, NAMED_REPOSITORY_SETTINGS, PROPERTIES,
                          RECEIPT, SETTINGS, VERSION_TOKEN, build_template, digest, render_json)


class ImplicitGradleRootTests(base.unittest.TestCase):
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli
    h1 = af.FabricHandoffTests.h1
    make_inputs = af.FabricHandoffTests.make_inputs
    admission = af.FabricHandoffTests.admission

    def author(self, *, base_name="stable-fixture", assignment=LEGACY_ARCHIVE_NAME,
               settings=NAMED_REPOSITORY_SETTINGS, extra=""):
        self.put(self.src, MOD_FILE, render_json(self.metadata | {"version": VERSION_TOKEN}))
        self.put(self.src, BUILD, build_template("1.20.1", versioned_metadata=True,
                                                 archive_assignment=assignment) + extra)
        self.put(self.src, SETTINGS, settings)
        path = self.src / PROPERTIES
        original = "\n".join(x for x in path.read_text().splitlines() if not x.startswith("archives_base_name"))
        prop = "" if base_name is None else "archives_base_name = " + base_name + "\n"
        self.put(self.src, PROPERTIES, original + "\n" + prop)

    def test_formal_route_keeps_exact_settings_and_archives_property_across_replay(self):
        self.author()
        mid, _ = self.h1()
        end = self.root / "other-generated-directory"
        h2 = self.cli("port", mid, end, "26.1.2", self.src)
        self.assertEqual(0, h2.returncode, h2.stderr)
        for out in (mid, end):
            self.assertEqual((out / SETTINGS).read_bytes(), (self.src / SETTINGS).read_bytes())
            self.assertIn(ARCHIVE_NAME, (out / BUILD).read_text())
            self.assertNotIn(LEGACY_ARCHIVE_NAME, (out / BUILD).read_text())
            self.assertIn("archives_base_name = stable-fixture", (out / PROPERTIES).read_text())
            scan = json.loads(self.cli("inspect", out).stdout)
            self.assertEqual(scan["gradle_root_identity"], {"root_name": "DIRECTORY_NAME",
                "declared_archive_base": "stable-fixture", "stable_archive_role": True})
            self.assertEqual(json.loads((out / RECEIPT).read_bytes())["strict"], "NOT_VERIFIED")

    def test_refuse_ambiguous_settings_or_archive_identity_without_writing(self):
        for args, error in (
            ({"base_name":None}, "implicit Gradle root requires"),
            ({"base_name":"../elsewhere"}, "implicit Gradle root requires"),
            ({"base_name":"con"}, "implicit Gradle root requires"),
            ({"assignment":""}, "implicit Gradle root requires"),
            ({"assignment":"base.archivesName = project.name"}, "implicit Gradle root requires"),
            ({"extra":"\npublishing { }\n"}, "unreviewed Gradle build shape"),
            ({"extra":"\napply from: 'other.gradle'\n"}, "unreviewed Gradle build shape"),
            ({"settings":NAMED_REPOSITORY_SETTINGS + "include('extra')\n"}, "unreviewed Gradle settings"),
            ({"settings":NAMED_REPOSITORY_SETTINGS.replace("mavenCentral()", "mavenLocal()")},
             "unreviewed Gradle settings"),
            ({"settings":NAMED_REPOSITORY_SETTINGS.replace("name = 'Fabric'", "name = 'Fabric2'")},
             "unreviewed Gradle settings"),
            ({"settings":NAMED_REPOSITORY_SETTINGS.replace("https://maven.fabricmc.net/",
                 "https://maven.fabricmc.net/other")}, "unreviewed Gradle settings"),
        ):
            with self.subTest(args=args):
                self.author(**args)
                out = self.root / "unreviewed"
                result = self.cli("port", out=out, target="1.21.1")
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn(error, result.stderr)
                self.assertFalse(out.exists())

    def test_independent_h1_archive_receipt_binds_canonical_archive_name(self):
        self.author()
        f = self.src / PROPERTIES
        f.write_text(f.read_text().replace("mod_version=0.1.0", "mod_version=0.1.0-api"))
        mid, binding = self.h1()
        for name, accepted in (("stable-fixture-mc1.21.1-0.1.0-api.jar", True),
                               ("stable-fixture-mc1.21.1-0.1.0-api-api.jar", False),
                               ("depends-on-directory-mc1.21.1-0.1.0-api.jar", False)):
            with self.subTest(name=name):
                j, r, _ = self.make_inputs(mid, binding, name=name)
                with ZipFile(j) as z:
                    cls = z.read("demo/Example.class")
                doc = json.loads((mid / MOD_FILE).read_bytes())
                doc["version"] = "0.1.0-api+mc1.21.1"
                with ZipFile(j, "w") as z:
                    z.writestr("fabric.mod.json", render_json(doc))
                    z.writestr("demo/Example.class", cls)
                claim = json.loads(r.read_bytes())
                claim["archive"] |= {"sha256": digest(j.read_bytes()), "bytes": j.stat().st_size}
                r.write_bytes(render_json(claim))
                out = self.root / name.replace(".jar", "-tree")
                result = self.cli("port", mid, out, "26.1.2", self.src,
                                  handoff=self.admission(j, r, digest(r.read_bytes())))
                self.assertEqual(0 if accepted else 2, result.returncode, result.stderr)
                self.assertEqual(out.exists(), accepted)
                if not accepted:
                    self.assertIn("disagrees with the reviewed Gradle archive identity", result.stderr)
