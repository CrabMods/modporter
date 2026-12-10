"""Test scoped author license packaging preservation, not legal interpretation."""
import json
from zipfile import ZipFile

import test_fabric_implicit_gradle_root as root_fixture
import test_fabric_port as base
from fabric.route import (BUILD, LEGACY_LICENSE_COPY, LICENSE_COPY, MOD_FILE, RECEIPT, digest, render_json)


class RootLicenseTests(base.unittest.TestCase):
    setUp = root_fixture.ImplicitGradleRootTests.setUp
    put = staticmethod(root_fixture.ImplicitGradleRootTests.put)
    cli = root_fixture.ImplicitGradleRootTests.cli
    author = root_fixture.ImplicitGradleRootTests.author
    h1 = root_fixture.ImplicitGradleRootTests.h1
    make_inputs = root_fixture.ImplicitGradleRootTests.make_inputs
    admission = root_fixture.ImplicitGradleRootTests.admission
    sample = b"original fixture terms\r\nretain all bytes.\n"

    def project(self, *, rule=LEGACY_LICENSE_COPY, source_terms=sample):
        self.author(extra=rule)
        m = self.src / MOD_FILE
        m.write_bytes(render_json(json.loads(m.read_bytes()) | {"license": "fixture original label"}))
        if source_terms is not None:
            self.put(self.src, "LICENSE", source_terms)

    def test_real_cli_keeps_authored_license_and_copies_only_authored_rule(self):
        self.project()
        mid, _ = self.h1()
        end = self.root / "end"
        done = self.cli("port", mid, end, "26.1.2", self.src)
        self.assertEqual(0, done.returncode, done.stderr)
        for project in (mid, end):
            self.assertEqual(self.sample, (project / "LICENSE").read_bytes())
            self.assertEqual("fixture original label", json.loads((project / MOD_FILE).read_bytes())["license"])
            self.assertIn(LICENSE_COPY, (project / BUILD).read_text())
            self.assertNotIn(LEGACY_LICENSE_COPY, (project / BUILD).read_text())
            proof = json.loads((project / RECEIPT).read_bytes())
            self.assertEqual(proof["build"], "NOT_RUN")
        self.project(rule="")
        out = self.root / "no-copy-requested"
        no_copy = self.cli("port", out=out, target="1.21.1")
        self.assertEqual(0, no_copy.returncode, no_copy.stderr)
        self.assertEqual(self.sample, (out / "LICENSE").read_bytes())
        self.assertNotIn(LICENSE_COPY, (out / BUILD).read_text())

    def test_bad_license_inputs_or_custom_copy_refuse(self):
        for terms, rule, error in (
            (None, LEGACY_LICENSE_COPY, "requires a nonempty root LICENSE"),
            (b"", LEGACY_LICENSE_COPY, "requires a nonempty root LICENSE"),
            (b"x" * (256 * 1024 + 1), LEGACY_LICENSE_COPY, "within the size limit"),
            (self.sample, LEGACY_LICENSE_COPY.replace('from("LICENSE")', 'from("COPYING")'),
             "unreviewed Gradle build shape"),
        ):
            with self.subTest(error=error):
                (self.src / "LICENSE").unlink(missing_ok=True)
                self.project(rule=rule, source_terms=terms)
                out = self.root / "refused"
                result = self.cli("port", out=out, target="1.21.1")
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn(error, result.stderr)
                self.assertFalse(out.exists())
        self.project()
        self.put(self.src, "src/main/resources/license_STABLE-fixture/sibling.txt", "ambiguous")
        out = self.root / "ambiguous"
        result = self.cli("port", out=out, target="1.21.1")
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("resource conflicts with the reviewed root license", result.stderr)
        self.assertFalse(out.exists())

    def test_exact_h1_archive_copy_required_even_with_a_changed_fixture_receipt(self):
        self.project()
        mid, binding = self.h1()
        canonical = "LICENSE_stable-fixture"
        for name, entries, expected in (
            ("original", [(canonical, self.sample)], None),
            ("missing", [], "missing LICENSE_stable-fixture"),
            ("different", [(canonical, self.sample.replace(b"\r\n", b"\n"))], "license bytes do not match"),
            ("directory-alias", [(canonical, self.sample), (canonical.lower() + "/e.txt", b"")], "nonportable alias"),
            ("case-alias", [(canonical, self.sample), (canonical.lower(), self.sample)], "nonportable alias"),
            ("duplicate", [(canonical, self.sample), (canonical, self.sample)], "invalid, duplicate"),
        ):
            with self.subTest(name=name):
                j, r, _ = self.make_inputs(mid, binding, name="stable-fixture-mc1.21.1-0.1.0.jar")
                with ZipFile(j) as z:
                    cls = z.read("demo/Example.class")
                doc = json.loads((mid / MOD_FILE).read_bytes())
                doc["version"] = "0.1.0+mc1.21.1"
                import warnings
                with warnings.catch_warnings(), ZipFile(j, "w") as z:
                    warnings.filterwarnings("ignore", message="Duplicate name:", category=UserWarning)
                    z.writestr("fabric.mod.json", render_json(doc))
                    z.writestr("demo/Example.class", cls)
                    for member, data in entries:
                        z.writestr(member, data)
                claim = json.loads(r.read_bytes())
                claim["archive"] |= {"sha256": digest(j.read_bytes()), "bytes": j.stat().st_size}
                r.write_bytes(render_json(claim))
                out = self.root / name
                result = self.cli("port", mid, out, "26.1.2", self.src,
                                  handoff=self.admission(j, r, digest(r.read_bytes())))
                self.assertEqual(0 if expected is None else 2, result.returncode, result.stderr)
                self.assertEqual(out.exists(), expected is None)
                if expected:
                    self.assertIn(expected, result.stderr)
