import json
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import components
import rules


class Neo1211ToForge1201BackportTest(unittest.TestCase):
    def test_hop2_route_registered_and_no_skip_edge(self):
        catalog = components.load(ROOT)
        self.assertIn("neoforge-1.21.1-to-forge-1.20.1", catalog.routes)
        edge = catalog.routes["neoforge-1.21.1-to-forge-1.20.1"]
        self.assertEqual(edge["from"], "neoforge@1.21.1")
        self.assertEqual(edge["to"], "forge@1.20.1")
        self.assertEqual(edge["status"], "EXPERIMENTAL")
        self.assertEqual(catalog.owners["neoforge-1.21.1-to-forge-1.20.1"], "backends/neoforge-1.21.1-to-forge-1.20.1")
        self.assertNotIn("neoforge-26.1.2-to-forge-1.20.1", catalog.routes)
        for route in catalog.routes.values():
            self.assertFalse(
                route["from"] == "neoforge@26.1.2" and route["to"] == "forge@1.20.1",
                "Direct 26.1.2 -> 1.20.1 skip edge is forbidden",
            )

    def test_reverse_table_excludes_ambiguous_targets(self):
        table_path = (
            ROOT
            / "backends/neoforge-1.21.1-to-forge-1.20.1/src/main/resources/rules/neoforge1211toforge1201/api-types.json"
        )
        data = json.loads(table_path.read_text(encoding="utf-8"))
        sources = {row["from"] for row in data["types"]}
        self.assertIn("net.neoforged.neoforge.common.NeoForge", sources)
        self.assertIn("net.neoforged.neoforge.common.extensions.IItemExtension", sources)
        self.assertNotIn("net.minecraft.core.component.DataComponentType", sources)
        self.assertNotIn("net.minecraft.network.protocol.common.custom.CustomPacketPayload", sources)
        ambiguous = {row["from"] for row in data["ambiguousTargets"]}
        self.assertIn("net.minecraft.core.component.DataComponentType", ambiguous)
        self.assertIn("net.minecraft.network.protocol.common.custom.CustomPacketPayload", ambiguous)
        self.assertIn("net.neoforged.neoforge.attachment.AttachmentType", ambiguous)

    def test_hop2_pipeline_promoted_from_development_with_complete_inventory(self):
        live = rules.indexed(ROOT, "pipelines")
        dev = rules.indexed(ROOT, "development")
        self.assertIn("neoforge-1.21.1-to-forge-1.20.1", live)
        self.assertNotIn("neoforge-1.21.1-to-forge-1.20.1", dev)
        spec = live["neoforge-1.21.1-to-forge-1.20.1"]
        self.assertIn("reverse-deps.json", spec["tables"])
        self.assertIn("Neo1211BackportNetworking.kt", spec["directionSpecific"])
        self.assertIn("Neo1211BackportToolComponent.kt", spec["directionSpecific"])


if __name__ == "__main__":
    unittest.main()
