"""The reviewed exact Minecraft predicate, not a general dependency rewrite."""
import json

import test_fabric_port as fixture
from fabric.route import MOD_FILE, RECEIPT, render_json


class FabricExactGameTests(fixture.unittest.TestCase):
    setUp = fixture.FabricPortTests.setUp
    put = staticmethod(fixture.FabricPortTests.put)
    cli = fixture.FabricPortTests.cli

    def written(self, depends):
        return self.put(self.src, MOD_FILE, render_json(self.metadata | {"depends": depends}))

    def test_both_exact_spellings_replay_without_normalizing_or_adding_dependencies(self):
        for style in ("", "="):
            depends = self.metadata["depends"] | {"minecraft": style + "1.20.1"}
            f = self.written(depends)
            old = f.read_bytes()
            seen = self.cli("inspect")
            self.assertEqual(0, seen.returncode, seen.stderr)
            self.assertFalse(any("minecraft dependency" in r for r in json.loads(seen.stdout)["known_blockers"]))
            middle = self.root / ("middle-equals" if style else "middle-bare")
            end = self.root / ("end-equals" if style else "end-bare")
            for src, out, target in ((self.src, middle, "1.21.1"), (middle, end, "26.1.2")):
                result = self.cli("port", src=src, out=out, target=target,
                                  original=None if src == self.src else self.src)
                self.assertEqual(0, result.returncode, result.stderr)
                doc = json.loads((out / MOD_FILE).read_bytes())
                self.assertEqual(style + target, doc["depends"]["minecraft"])
                self.assertEqual(set(depends), set(doc["depends"]))
                self.assertEqual("NOT_RUN", json.loads((out / RECEIPT).read_bytes())["build"])
            self.assertEqual(old, f.read_bytes())

    def test_other_coordinates_unreviewed_suffixes_ranges_and_missing_still_refuse(self):
        for predicate in (None, "1.20.0", "=1.20.2", "=1.20.1-pre.1", "=1.20.1+tag",
                          "=1.20.1.0", " =1.20.1", "==1.20.1", ">=1.20.1", "=1.20.1 <1.21",
                          ["=1.20.1", "=1.20.2"], "*"):
            with self.subTest(predicate=predicate):
                depends = self.metadata["depends"].copy()
                if predicate is None:
                    del depends["minecraft"]
                else:
                    depends["minecraft"] = predicate
                f = self.written(depends)
                old = f.read_bytes()
                out = self.root / "refusal"
                result = self.cli("port", out=out, target="1.21.1")
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn("explicit reviewed minecraft dependency", result.stderr)
                self.assertFalse(out.exists())
                self.assertEqual(old, f.read_bytes())
