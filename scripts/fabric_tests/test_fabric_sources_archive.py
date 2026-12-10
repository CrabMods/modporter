"""The author-declared sources variant does not replace the primary build."""
import json

import test_fabric_handoff as handoff
import test_fabric_port as fixture
import test_fabric_root_license as lic
from fabric.route import BUILD, RECEIPT, build_template


class FabricSourcesArchiveTests(fixture.unittest.TestCase):
    setUp = fixture.FabricPortTests.setUp
    put = staticmethod(fixture.FabricPortTests.put)
    cli = fixture.FabricPortTests.cli
    h1 = handoff.FabricHandoffTests.h1
    make_inputs = handoff.FabricHandoffTests.make_inputs
    admission = handoff.FabricHandoffTests.admission
    author = lic.RootLicenseTests.author
    project = lic.RootLicenseTests.project
    sample = lic.RootLicenseTests.sample

    def requested(self, supported=True):
        text = (self.src / BUILD).read_text()
        before = "toolchain.languageVersion = JavaLanguageVersion.of(17)"
        self.assertEqual(1, text.count(before))
        extra = "withSourcesJar()" if supported else "withSourcesJar('alternate')"
        self.put(self.src, BUILD, text.replace(before, before + "\n    " + extra))

    def test_author_variant_survives_two_hops_with_other_source_and_archive_rules(self):
        self.project()
        self.requested()
        mid, _ = self.h1()
        end = self.root / "h2"
        result = self.cli("port", mid, end, "26.1.2", self.src)
        self.assertEqual(0, result.returncode, result.stderr)
        for root in (mid, end):
            self.assertIn("    withSourcesJar()\n", (root / BUILD).read_text())
            self.assertEqual(self.sample, (root / "LICENSE").read_bytes())
            status = self.cli("inspect", root)
            self.assertEqual(0, status.returncode, status.stderr)
            self.assertEqual("AUTHOR_DECLARED_DEVELOPMENT_ONLY", json.loads(status.stdout)["sources_archive"])
            self.assertEqual("NOT_RUN", json.loads((root / RECEIPT).read_bytes())["build"])

    def test_no_implicit_variant_and_unreviewed_project_tasks_fail(self):
        initial = (self.src / BUILD).read_text()
        for text in (
            build_template("1.20.1", with_sources=True).replace("withSourcesJar()", "withSourcesJar('other')"),
            build_template("1.20.1", with_sources=True) + "\ntasks.named('sourcesJar') { from('tmp') }\n",
            build_template("1.20.1", with_sources=True) + "\npublishing { }\n",
        ):
            with self.subTest(text=text):
                self.put(self.src, BUILD, text)
                out = self.root / "refusion"
                refused = self.cli("port", out=out, target="1.21.1")
                self.assertEqual(2, refused.returncode, refused.stderr)
                self.assertIn("unreviewed Gradle build shape", refused.stderr)
                self.assertFalse(out.exists())
        self.put(self.src, BUILD, initial)
        normal = self.root / "old-default"
        result = self.cli("chain", out=normal)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("withSourcesJar", (normal / "fabric-1.21.1" / BUILD).read_text())

    def test_source_archive_and_renamed_source_archive_still_cannot_stand_for_runtime(self):
        self.requested()
        mid, binding = self.h1()
        for name, wanted in (("example-sources.jar", "not the primary JAR"),
                             ("example-main.jar", "missing Fabric runtime metadata")):
            with self.subTest(name=name):
                j, r, h = self.make_inputs(mid, binding, variant="source", name=name)
                out = self.root / name.replace(".jar", "-tree")
                failure = self.cli("port", mid, out, "26.1.2", self.src, handoff=self.admission(j,r,h))
                self.assertEqual(2, failure.returncode, failure.stderr)
                self.assertIn(wanted, failure.stderr)
                self.assertFalse(out.exists())
