"""Independent source facts and target guard for the narrow Loader release subset."""
import json

import test_fabric_port as base
from fabric.route import MOD_FILE, PROPERTIES, loader_release_parts, render_json


class LoaderFloorTests(base.unittest.TestCase):
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli

    def original(self, build, author, *, omit=()):
        text = (self.src / PROPERTIES).read_text()
        before = next(row for row in text.splitlines() if row.startswith("loader_version="))
        self.put(self.src, PROPERTIES, text.replace(before, f"loader_version={build}", 1))
        depends = self.metadata["depends"] | {"fabricloader": author}
        for key in omit:
            depends.pop(key)
        self.put(self.src, MOD_FILE, render_json(self.metadata | {"depends": depends}))

    def pin(self, target, build):
        table = json.loads(self.lock.read_bytes())
        table["targets"][target]["loader"] = build
        self.lock.write_bytes(render_json(table))

    def test_actual_inspect_calls_independent_source_floor_review_not_sdk_mismatch(self):
        self.original("0.16.10", ">=0.14.21", omit=("minecraft", "java"))
        before = (self.src / MOD_FILE).read_bytes()
        result = self.cli("inspect")
        self.assertEqual(0, result.returncode, result.stderr)
        info = json.loads(result.stdout)
        self.assertEqual(info["loader_requirement"], {
            "build_pin": "0.16.10",
            "authored_predicate": ">=0.14.21",
            "source_assessment": "SEPARATE_AUTHORED_MINIMUM_REQUIRES_TARGET_REVIEW",
        })
        blockers = "\n".join(info["known_blockers"])
        reasons = ("independent authored Fabric Loader minimum", "explicit reviewed minecraft dependency",
                   "explicit reviewed java dependency")
        for text in reasons:
            self.assertIn(text, blockers)
        plan = self.cli("plan", target="1.21.1")
        self.assertEqual(2, plan.returncode, plan.stderr)
        for text in reasons:
            self.assertIn(text, plan.stderr)
        self.assertEqual(before, (self.src / MOD_FILE).read_bytes())

    def test_source_below_minimum_and_unreviewed_predicate_are_distinct(self):
        for author, status in ((">=0.16.11", "SOURCE_PIN_BELOW_AUTHORED_MINIMUM"),
                               (">=0.16.9 <0.20.0", "UNREVIEWED"),
                               ([">=0.16.9"], "UNREVIEWED"),
                               (">=2147483648.0", "UNREVIEWED"),
                               (">=0.000000000000000000000000000000000000000000000001", "UNREVIEWED")):
            with self.subTest(author=author):
                self.original("0.16.10", author)
                scan = self.cli("inspect")
                self.assertEqual(0, scan.returncode, scan.stderr)
                self.assertEqual(status, json.loads(scan.stdout)["loader_requirement"]["source_assessment"])
                out = self.root / "refused"
                self.assertEqual(2, self.cli("port", out=out, target="1.21.1").returncode)
                self.assertFalse(out.exists())

    def test_already_supported_shape_refuses_h1_or_h2_loader_downgrade(self):
        self.pin("1.21.1", "0.14.20")
        out = self.root / "refused"
        first = self.cli("port", out=out, target="1.21.1")
        self.assertEqual(2, first.returncode, first.stderr)
        self.assertIn("target Loader is below the authored minimum", first.stderr)
        self.assertFalse(out.exists())
        self.pin("1.21.1", "0.16.14")
        self.pin("26.1.2", "0.16.13")
        chain = self.cli("chain", out=out)
        self.assertEqual(2, chain.returncode, chain.stderr)
        self.assertIn("26.1.2: target Loader is below the authored minimum", chain.stderr)
        self.assertFalse(out.exists())

    def test_padded_numeric_release_boundary_and_no_new_target_compatibility_claim(self):
        self.assertEqual(loader_release_parts("0.16"), loader_release_parts("0.16.0.0"))
        self.assertLess(loader_release_parts("0.16"), loader_release_parts("0.16.1"))
        self.assertIsNone(loader_release_parts("0.2147483648"))
        self.pin("1.21.1", "0.14.21.0")
        mid = self.root / "same-floor"
        result = self.cli("port", out=mid, target="1.21.1")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(">=0.14.21.0", json.loads((mid / MOD_FILE).read_bytes())["depends"]["fabricloader"])
        self.assertEqual("NOT_VERIFIED", json.loads(result.stdout)["strict"])
