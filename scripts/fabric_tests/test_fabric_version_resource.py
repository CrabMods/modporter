"""Version-resource source and archive regression only; no fixture native attestation."""
import json
from zipfile import ZipFile

import test_fabric_handoff as archives
import test_fabric_port as base
from fabric.route import (BUILD, MOD_FILE, PROPERTIES, RECEIPT, RESOURCE_VERSION_PROJECT,
                          VERSION_TOKEN, build_template, digest, render_json)


class VersionResourceTests(base.unittest.TestCase):
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli
    h1 = archives.FabricHandoffTests.h1
    make_inputs = archives.FabricHandoffTests.make_inputs
    admission = archives.FabricHandoffTests.admission

    def template(self, *, build=None, changes=None):
        self.put(self.src, BUILD, build or build_template("1.20.1", versioned_metadata=True))
        self.put(self.src, MOD_FILE, json.dumps(self.metadata | {"version": VERSION_TOKEN} | (changes or {})))

    def test_real_cli_preserves_template_properties_project_version_and_chain(self):
        self.template(changes={"description": "Keep the exact author description"})
        props = (self.src / PROPERTIES).read_text().replace("mod_version=0.1.0", "mod_version=3.2.1-rc.2")
        self.put(self.src, PROPERTIES, props)
        mid, _ = self.h1()
        out = self.root / "stage-two"
        result = self.cli("port", mid, out, "26.1.2", self.src)
        self.assertEqual(0, result.returncode, result.stderr)
        for path, target in ((mid, "1.21.1"), (out, "26.1.2")):
            doc = json.loads((path / MOD_FILE).read_bytes())
            self.assertEqual(VERSION_TOKEN, doc["version"])
            self.assertEqual("Keep the exact author description", doc["description"])
            self.assertIn("mod_version=3.2.1-rc.2\n", (path / PROPERTIES).read_text())
            self.assertIn(f"minecraft_version={target}\n", (path / PROPERTIES).read_text())
            self.assertEqual((path / BUILD).read_text(), build_template(target, versioned_metadata=True))
            self.assertIn(RESOURCE_VERSION_PROJECT, (path / BUILD).read_text())
            self.assertEqual(json.loads((path / RECEIPT).read_bytes())["build"], "NOT_RUN")

    def test_unreviewed_template_or_build_is_not_run_or_silently_literalized(self):
        allowed = build_template("1.20.1", versioned_metadata=True)
        negatives = [
            (build_template("1.20.1"), {}, "literal version"),
            (allowed, {"version": "0.1.0"}, "sole unescaped version token"),
            (allowed, {"description": "more " + VERSION_TOKEN}, "sole unescaped version token"),
            (allowed, {"description": "$another"}, "sole unescaped version token"),
            (allowed, {"description": "<%= 'literal text' %>"}, "sole unescaped version token"),
            (allowed, {"description": "line one\nline two"}, "sole unescaped version token"),
            (allowed, {"description": "\u65e5\u672c"}, "sole unescaped version token"),
            (allowed.replace('"fabric.mod.json"', '"**/*.json"'), {}, "unreviewed Gradle build shape"),
            (allowed.replace('project.mod_version + "+mc"', 'project.version + "+mc"'), {},
             "unreviewed Gradle build shape"),
        ]
        for build, changes, diagnosis in negatives:
            with self.subTest(changes=changes, diagnosis=diagnosis):
                self.template(build=build, changes=changes)
                out = self.root / "refused"
                result = self.cli("port", self.src, out, "1.21.1")
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn(diagnosis, result.stderr)
                self.assertFalse(out.exists())

    def test_appending_second_build_suffix_or_invalid_numeric_prerelease_is_refused(self):
        self.template()
        baseline = (self.src / PROPERTIES).read_text()
        for wrong in ("0.1.0+private", "0.1.0-01", "0.01.0"):
            with self.subTest(wrong=wrong):
                self.put(self.src, PROPERTIES, baseline.replace("mod_version=0.1.0", "mod_version=" + wrong))
                out = self.root / "refused"
                result = self.cli("port", self.src, out, "1.21.1")
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn("needs a semantic version without existing build metadata", result.stderr)
                self.assertFalse(out.exists())

    def test_exact_runtime_version_and_other_metadata_bound_under_independent_receipt(self):
        self.template(changes={"description": "literal authored content"})
        mid, binding = self.h1()
        for label, version, extra, passed in (
            ("only-narrow-projection", "0.1.0+mc1.21.1", {}, True),
            ("unprocessed-source", VERSION_TOKEN, {}, False),
            ("old-game", "0.1.0+mc1.20.1", {}, False),
            ("project-version", "mc1.21.1-0.1.0", {}, False),
            ("other-metadata-mutated", "0.1.0+mc1.21.1", {"description": "replacement"}, False),
        ):
            with self.subTest(case=label):
                jar, receipt, _ = self.make_inputs(mid, binding, name=label + ".jar")
                metadata = json.loads((mid / MOD_FILE).read_bytes()) | {"version": version} | extra
                with ZipFile(jar) as old:
                    entrypoint = old.read("demo/Example.class")
                with ZipFile(jar, "w") as new:
                    new.writestr("fabric.mod.json", render_json(metadata))
                    new.writestr("demo/Example.class", entrypoint)
                raw = jar.read_bytes()
                claimed = json.loads(receipt.read_bytes())
                claimed["archive"] |= {"sha256": digest(raw), "bytes": len(raw)}
                receipt.write_bytes(render_json(claimed))
                out = self.root / ("h2-" + label)
                result = self.cli("port", mid, out, "26.1.2", self.src, handoff=self.admission(
                    jar, receipt, digest(receipt.read_bytes())))
                self.assertEqual(0 if passed else 2, result.returncode, result.stderr)
                self.assertEqual(passed, out.exists())
                if passed:
                    self.assertEqual(json.loads(result.stdout)["first_hop_build_handoff"]["archive_check"],
                                     "STRUCTURE_ONLY")
                else:
                    self.assertIn("metadata does not match replayed source", result.stderr)
