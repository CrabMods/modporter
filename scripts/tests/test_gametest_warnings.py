import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_gametest_warnings as audit


class UpstreamTestWarningTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.test = dict(id="demo:negative", batch="negative", required=True, manualOnly=False,
                         source="example.Tests#negative", file="Tests.java")
        self.java = 'class Tests { void negative() { String id = "negative-test-" + Long.toUnsignedString(System.nanoTime()); } }'
        for folder in ("original", "accepted"):
            (self.root / folder).mkdir()
            (self.root / folder / "Tests.java").write_text(self.java)
        self.expected = dict(sourceRoot=str(self.root / "original"), refused=False, tests=[self.test],
                             acceptedRun=dict(matches=True, acceptedSourceRoot=str(self.root / "accepted"),
                                              log=str(self.root / "old.log"), passedCount=1))
        self.write("gametest-expected.json", json.dumps(self.expected))
        self.write("harness.json", json.dumps(dict(gameTestMode="upstream", lane="gametest", allScenariosPassed=True,
                                                   target=dict(modId="demo", jarSha256="f" * 64))))
        self.write("gametest-results.xml", '<testsuite><testcase name="demo:negative"/></testsuite>')
        prefix = "[time] [Server thread/INFO] [net.minecraft.gametest.framework."
        old = prefix + "GameTestRunner/]: Running test batch 'negative:0' (1 tests)...\n"
        current = prefix + "GameTestRunner/]: Running test environment 'demo:negative' batch 0 (1 tests)...\n"
        summary = prefix + "GameTestServer/]: All 1 required tests passed :)\n"
        self.warning = "[time] [Server thread/WARN] [example.demo.App/]: Rejected negative-test-35678: passed=0, total=1\n"
        self.original = old + self.warning.replace("35678", "12899") + summary
        self.write("old.log", self.original)
        self.write("game-latest.log", current + self.warning + summary)
        self.write("runtime.log", self.warning.replace("example.demo.App", "ex.de.App"))

    def write(self, name, text):
        (self.root / name).write_text(text, encoding="utf-8")

    def test_replay_is_bound_to_success_and_exact_occurrences(self):
        saved = audit.matches(self.root)
        self.assertEqual(len(saved), 1)
        self.assertEqual(saved[0]["evidence"]["baselineLines"], [2])
        audit.verify(dict(allowedConditions=saved), "gametest", self.root)
        with self.assertRaises(ValueError):
            audit.verify(dict(allowedConditions=saved), "server", self.root)
        for bad in [self.original.replace("total=1", "total=2"), self.original.replace("/WARN", "/ERROR"),
                    self.original.replace("Server thread", "Other thread"), self.original.replace("demo.App", "demo.Other"),
                    self.original.replace("negative:0", "other:0"), self.original.replace("1 tests", "2 tests"),
                    self.original.replace("12899", "18446744073709551616"),
                    self.original.replace("passed :)", "failed"), self.original + self.original]:
            self.write("old.log", bad)
            self.assertEqual(audit.matches(self.root), [])
            with self.assertRaises(ValueError):
                audit.verify(dict(allowedConditions=saved), "gametest", self.root)
        self.write("old.log", self.original)
        self.write("gametest-results.xml", '<testsuite><testcase name="demo:negative"><skipped/></testcase></testsuite>')
        self.assertEqual(audit.matches(self.root), [])

    def test_neither_an_unrelated_nonce_nor_a_different_test_is_proof(self):
        self.write("original/Tests.java", self.java + " ")
        self.assertEqual(audit.matches(self.root), [])
        for content in [self.java.replace("nanoTime", "currentTimeMillis"),
                        self.java.replace("void negative", "void different"),
                        self.java.replace("String id", "/* String id").replace("; }", "; */ }")]:
            for folder in ("original", "accepted"):
                self.write(folder + "/Tests.java", content)
            self.assertEqual(audit.matches(self.root), [])
