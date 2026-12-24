import json
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
from release_scope import verify_forge_backport_publication


class BackportPublicationTest(unittest.TestCase):
    def setUp(self):
        self.back = json.loads((ROOT / "docs/verification-0.5.13-forge1192-backport.json").read_bytes())
        self.forward = json.loads((ROOT / "docs/verification-0.5.13-forge1201.json").read_bytes())

    def verify(self):
        verify_forge_backport_publication(self.back, self.forward, self.forward["producerSha256"], "v0.5.13")

    def test_bound_directions(self):
        self.verify()

    def test_foreign_forward_tree(self):
        next(r for r in self.back["cases"] if r["kind"] == "chain")["source"] = "a" * 64
        with self.assertRaises(ValueError):
            self.verify()

    def test_foreign_backport_tree(self):
        next(r for r in self.back["cases"] if r["kind"] == "roundtrip")["source"] = "a" * 64
        with self.assertRaises(ValueError):
            self.verify()

    def test_swapped_producer(self):
        self.back["producerSha256"] = "0" * 64
        with self.assertRaises(ValueError):
            self.verify()

    def test_missing_case(self):
        self.back["cases"].pop()
        with self.assertRaises(ValueError):
            self.verify()

    def test_replayed_logs(self):
        self.back["cases"][0]["rawLogSha256"] = self.back["cases"][1]["rawLogSha256"]
        with self.assertRaises(ValueError):
            self.verify()

    def test_lost_client_reopen(self):
        next(r for r in self.forward["cases"] if r["id"] == "rsgauges")["clientReopenVerified"] = False
        with self.assertRaises(ValueError):
            self.verify()

    def test_omitted_refusal(self):
        self.back["refusals"].pop()
        with self.assertRaises(ValueError):
            self.verify()
