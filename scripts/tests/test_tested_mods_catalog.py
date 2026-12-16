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


    def test_forge_189_acceptance_uses_the_shared_mod_catalog(self):
        catalog = json.loads(CATALOG.read_text(encoding="utf-8"))
        self.assertNotIn("legacyForge", catalog)
        path = "docs/strict-0.5.5.json"
        receipt = json.loads((CATALOG.parent / "strict-0.5.5.json").read_text(encoding="utf-8"))
        self.assertEqual(receipt["routeStatus"], "EXPERIMENTAL")
        self.assertEqual(receipt["status"], "strict")
        by_input = {c["inventorySha256"]: c for c in receipt["cases"]}
        self.assertEqual(len(by_input), 7)
        seen = set()
        for mod in catalog["mods"]:
            for route in mod["routes"]:
                source = route.get("inputEvidence", {})
                if source.get("receiptPath") != path:
                    continue
                self.assertEqual((route["loaderFrom"], route["from"]), ("Forge", "1.7.10"))
                self.assertEqual((route["loaderTo"], route["to"]), ("Forge", "1.8.9"))
                key = source["inventorySha256"]
                self.assertNotIn(key, seen)
                seen.add(key)
                row = by_input[key]
                self.assertEqual(row["name"], mod["name"]["en"])
                self.assertEqual(row["origin"], source["origin"])
                pins = [source[k] for k in ("revision", "binarySha256", "archiveSha256") if k in source]
                self.assertEqual(pins, [row["source"]])
                self.assertEqual(row["inputs"], 6 * row["items"])
                self.assertTrue(row["windowsNative"] and row["linuxServer"])
        self.assertEqual(seen, set(by_input))

    def test_forge_1122_acceptance_uses_the_shared_mod_catalog(self):
        catalog = json.loads(CATALOG.read_text(encoding="utf-8"))
        path = "docs/strict-0.5.8.json"
        receipt = json.loads((CATALOG.parent / "strict-0.5.8.json").read_text(encoding="utf-8"))
        self.assertEqual((receipt["from"], receipt["to"]), ("forge@1.8.9", "forge@1.12.2"))
        self.assertEqual(receipt["routeStatus"], "EXPERIMENTAL")
        self.assertEqual(receipt["status"], "strict")
        self.assertRegex(receipt["producerSha256"], r"^[0-9a-f]{64}$")
        self.assertEqual(receipt["totals"]["inputs"], sum(c["inputs"] for c in receipt["cases"]))
        self.assertEqual(receipt["totals"]["otherItems"], sum(c["items"] for c in receipt["cases"]))
        self.assertEqual(receipt["totals"]["blocks"], sum(c["blocks"] for c in receipt["cases"]))
        self.assertEqual(receipt["totals"]["creatures"], sum(c["creatures"] for c in receipt["cases"]))
        by_input = {c["inventorySha256"]: c for c in receipt["cases"]}
        self.assertEqual(len(by_input), 13)
        seen = set()
        for mod in catalog["mods"]:
            for route in mod["routes"]:
                source = route.get("inputEvidence", {})
                if source.get("receiptPath") != path:
                    continue
                self.assertEqual((route["loaderFrom"], route["from"]), ("Forge", "1.8.9"))
                self.assertEqual((route["loaderTo"], route["to"]), ("Forge", "1.12.2"))
                key = source["inventorySha256"]
                self.assertNotIn(key, seen)
                seen.add(key)
                row = by_input[key]
                self.assertEqual(row["name"], mod["name"]["en"])
                self.assertEqual(row["origin"], source["origin"])
                pins = [source[k] for k in ("revision", "binarySha256", "archiveSha256") if k in source]
                self.assertEqual(pins, [row["source"]])
                self.assertEqual(row["inputs"], 6 * (row["items"] - len(row["selfClearingItems"])))
                self.assertIn(row["verification"], ("fresh", "reused"))
                self.assertEqual(row["jarContents"], row["testedJarContents"])
                if row["verification"] == "fresh":
                    self.assertEqual(row["windowsJar"], row["testedJar"])
                self.assertTrue(row["windowsDedicated"] and row["windowsNative"])
        self.assertEqual(seen, set(by_input))


    def test_forge_1182_catalog_matches_paired_evidence(self):
        catalog = json.loads(CATALOG.read_bytes())
        path = "docs/strict-0.5.8-forge1182.json"
        receipt = json.loads((ROOT / path).read_bytes())
        self.assertEqual((receipt["from"], receipt["to"]), ("forge@1.16.5", "forge@1.18.2"))
        self.assertEqual(receipt["producerSha256"], json.loads(
            (ROOT / "docs/strict-0.5.8.json").read_bytes())["producerSha256"])
        rows = {row["id"]: row for row in receipt["cases"]}
        seen = set()
        for mod in catalog["mods"]:
            for route in mod["routes"]:
                if (route["from"], route["to"]) != ("1.16.5", "1.18.2"):
                    continue
                row = rows[mod["slug"]]
                self.assertNotIn(row["id"], seen)
                seen.add(row["id"])
                self.assertEqual(mod["name"]["en"], row["name"])
                self.assertIn(row["source"], mod["upstreamUrl"])
                self.assertEqual(route["inputEvidence"], dict(
                    origin="upstream", revision=row["source"], inventorySha256=row["inventorySha256"],
                    receiptPath=path))
                self.assertEqual((route["loaderFrom"], route["loaderTo"]), ("Forge", "Forge"))
        self.assertEqual(seen, set(rows))
        self.assertEqual(len(seen), 10)


if __name__ == "__main__":
    unittest.main()
