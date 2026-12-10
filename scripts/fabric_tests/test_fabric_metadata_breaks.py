"""Keep the original hard-negative policy; fixture receipts never attest a native build."""
import json
from zipfile import ZipFile

import test_fabric_handoff as archive_fixtures
import test_fabric_port as source_fixtures
from fabric.route import BUILD, MOD_FILE, RECEIPT, VERSION_TOKEN, build_template, digest, render_json


class FabricBreaksTests(source_fixtures.unittest.TestCase):
    setUp = source_fixtures.FabricPortTests.setUp
    put = staticmethod(source_fixtures.FabricPortTests.put)
    cli = source_fixtures.FabricPortTests.cli
    h1 = archive_fixtures.FabricHandoffTests.h1
    make_inputs = archive_fixtures.FabricHandoffTests.make_inputs
    admission = archive_fixtures.FabricHandoffTests.admission

    def manifest(self, fields):
        self.put(self.src, MOD_FILE, render_json(self.metadata | fields))

    def test_preserve_exact_author_predicate_on_both_hops_without_adding_dependencies(self):
        clauses = {"optional-panel": "<2.3.4-alpha", "visual-hooks": "<5.4.0"}
        self.manifest({"breaks": clauses})
        observed = self.cli("inspect")
        self.assertEqual(0, observed.returncode, observed.stderr)
        self.assertEqual(clauses, json.loads(observed.stdout)["declared_breaks"])
        out = self.root / "route"
        done = self.cli("chain", out=out)
        self.assertEqual(0, done.returncode, done.stderr)
        for target in ("1.21.1", "26.1.2"):
            path = out / ("fabric-" + target)
            doc = json.loads((path / MOD_FILE).read_bytes())
            self.assertEqual(clauses, doc["breaks"])
            self.assertEqual({"minecraft", "java", "fabricloader"}, set(doc["depends"]))
            rc = json.loads((path / RECEIPT).read_bytes())
            self.assertEqual(rc["strict"], "NOT_VERIFIED")

    def test_unreviewed_bounds_or_targets_refuse_without_writing_any_output(self):
        for clauses, error in (
            (["<2.3.4-alpha"], "must be a nonempty, bounded dependency map"),
            (None, "must be a nonempty, bounded dependency map"),
            ({}, "must be a nonempty, bounded dependency map"),
            ({"optional-panel": "<=2.3.4-alpha"}, "needs one strict semantic version upper bound"),
            ({"optional-panel": "<2.3.4 >1.2.0"}, "needs one strict semantic version upper bound"),
            ({"optional-panel": ["<2.3.4-alpha"]}, "needs one strict semantic version upper bound"),
            ({"optional-panel": "<2.3.x"}, "needs one strict semantic version upper bound"),
            ({"optional-panel": "<2.3.4-01"}, "needs one strict semantic version upper bound"),
            ({"optional-panel": "<2147483648.3.4"}, "needs one strict semantic version upper bound"),
            ({"fixturemod": "<2.3.4"}, "must be a distinct optional third-party mod"),
            ({"minecraft": "<2.3.4"}, "must be a distinct optional third-party mod"),
            ({"fabric-api": "<2.3.4"}, "must be a distinct optional third-party mod"),
        ):
            with self.subTest(clauses=clauses):
                self.manifest({"breaks": clauses})
                out = self.root / "refusal"
                result = self.cli("port", out=out, target="1.21.1")
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn(error, result.stderr)
                self.assertFalse(out.exists())

    def test_provenance_rejects_dropped_widened_or_softened_hard_bound(self):
        self.put(self.src, BUILD, build_template("1.20.1", versioned_metadata=True))
        clauses = {"optional-panel": "<2.3.4-alpha"}
        self.manifest({"breaks": clauses, "version": VERSION_TOKEN})
        mid, binding = self.h1()
        for name, replacement in (
            ("hard-unchanged", {"breaks": clauses}),
            ("removed", {}),
            ("weakened", {"breaks": {"optional-panel": "<2.3.3"}}),
            ("softened", {"conflicts": clauses}),
        ):
            with self.subTest(name=name):
                jar, receipt, _ = self.make_inputs(mid, binding, name=name + ".jar")
                doc = json.loads((mid / MOD_FILE).read_bytes())
                doc["version"] = "0.1.0+mc1.21.1"
                doc.pop("breaks")
                doc.update(replacement)
                with ZipFile(jar) as old:
                    cls = old.read("demo/Example.class")
                with ZipFile(jar, "w") as new:
                    new.writestr("fabric.mod.json", render_json(doc))
                    new.writestr("demo/Example.class", cls)
                claim = json.loads(receipt.read_bytes())
                claim["archive"] |= {"sha256": digest(jar.read_bytes()), "bytes": jar.stat().st_size}
                receipt.write_bytes(render_json(claim))
                out = self.root / name
                result = self.cli("port", mid, out, "26.1.2", self.src, handoff=self.admission(
                    jar, receipt, digest(receipt.read_bytes())))
                accepted = name == "hard-unchanged"
                self.assertEqual(0 if accepted else 2, result.returncode, result.stderr)
                self.assertEqual(accepted, out.exists())
                if not accepted:
                    self.assertIn("metadata does not match replayed source", result.stderr)
