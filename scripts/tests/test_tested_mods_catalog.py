import json
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[2]
CATALOG = ROOT / "docs/tested-mods.json"


class TestedModsCatalogTest(unittest.TestCase):
    def test_catalog_separates_generated_inputs_and_upstream_checkouts(self):
        catalog = json.loads(CATALOG.read_text(encoding="utf-8"))
        entries = {mod["slug"]: mod for mod in catalog["mods"]}
        self.assertEqual(len(entries), len(catalog["mods"]))
        self.assertEqual(entries["instantworldmirror"]["chainEvidence"]["intermediateInput"], "modporter-output")
        for slug, mod in entries.items():
            with self.subTest(mod=slug):
                chain = mod.get("chainEvidence")
                prepared = mod.get("preparedInputEvidence")
                if chain:
                    self.assertIsNone(prepared)
                    self.assertEqual(chain["intermediateInput"], "modporter-output")
                    self.assertEqual(mod["chain"], " → ".join(chain["versions"]))
                    self.assertRegex(chain["sourceRevision"], r"^[0-9a-f]{40}$")
                    self.assertTrue(chain["sourceRevision"].startswith(mod["commit"]))
                if prepared:
                    self.assertEqual(prepared["inputOrigin"], "prepared-benchmark")
                    self.assertIsNone(mod["chain"])
                for evidence in (chain, prepared):
                    if evidence:
                        self.assertTrue((ROOT / evidence["evidencePath"]).is_file())
                scopes = set()
                for run in mod.get("verifiedRuns", []):
                    self.assertEqual(run["schema"], "modporter.public-benchmark-acceptance.v1")
                    self.assertEqual(run["modId"], slug)
                    self.assertEqual(run["status"], "strict")
                    self.assertEqual(set(run["lanes"]), {"server", "gametest", "client"})
                    self.assertIn(run["input"]["kind"], {"upstream", "prepared-benchmark"})
                    self.assertRegex(run["input"]["revision"], r"^[0-9a-f]{40}$")
                    self.assertRegex(run["input"]["inventorySha256"], r"^[0-9a-f]{64}$")
                    for key in ("producerSha256", "candidateSha256", "acceptanceSha256"):
                        self.assertRegex(run[key], r"^[0-9a-f]{64}$")
                    scope = (run["from"], run["to"], run["input"]["kind"])
                    self.assertNotIn(scope, scopes)
                    scopes.add(scope)
                for route in mod["routes"]:
                    if (route["from"], route["to"]) != ("1.21.1", "26.1.2"):
                        continue
                    # The website renders routes as standalone checks. Adding a second-stage
                    # badge therefore needs separate evidence from an upstream input.
                    source = route["inputEvidence"]
                    self.assertEqual(source["origin"], "upstream")
                    self.assertRegex(source["revision"], r"^[0-9a-f]{40}$")
                    proof_path = (ROOT / source["receiptPath"]).resolve()
                    self.assertTrue(proof_path.is_relative_to(ROOT / "docs"))
                    proof = json.loads(proof_path.read_text(encoding="utf-8"))
                    self.assertIs(proof["passed"], True)
                    self.assertEqual(proof["sourceRevision"], source["revision"])
                    self.assertEqual((proof["from"], proof["to"]), ("neoforge@1.21.1", "neoforge@26.1.2"))
                    for key in ("producerSha256", "candidateSha256", "acceptanceSha256"):
                        self.assertRegex(proof[key], r"^[0-9a-f]{64}$")


if __name__ == "__main__":
    unittest.main()
