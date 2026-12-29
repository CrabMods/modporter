import json
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import components
import rules


class Neo2612To1211BackportTest(unittest.TestCase):
    def test_hop1_route_registered_and_no_skip_edge(self):
        catalog = components.load(ROOT)
        self.assertIn("neoforge-26.1.2-to-neoforge-1.21.1", catalog.routes)
        edge = catalog.routes["neoforge-26.1.2-to-neoforge-1.21.1"]
        self.assertEqual(edge["from"], "neoforge@26.1.2")
        self.assertEqual(edge["to"], "neoforge@1.21.1")
        self.assertEqual(edge["status"], "EXPERIMENTAL")
        self.assertNotIn("neoforge-26.1.2-to-forge-1.20.1", catalog.routes)
        for route in catalog.routes.values():
            self.assertFalse(
                route["from"] == "neoforge@26.1.2" and route["to"] == "forge@1.20.1",
                "Direct 26.1.2 -> 1.20.1 skip edge is forbidden",
            )

    def test_reverse_table_excludes_ambiguous_targets(self):
        table_path = (
            ROOT
            / "backends/neoforge-26.1.2-to-neoforge-1.21.1/src/main/resources/rules/neoforge2612to1211/api-types.json"
        )
        data = json.loads(table_path.read_text(encoding="utf-8"))
        sources = {row["from"] for row in data["types"]}
        self.assertIn("net.minecraft.resources.Identifier", sources)
        self.assertNotIn("net.minecraft.world.item.ToolMaterial", sources)
        self.assertNotIn("net.minecraft.data.tags.TagAppender", sources)
        ambiguous = {row["from"] for row in data["ambiguousTargets"]}
        self.assertEqual(
            ambiguous,
            {
                "net.minecraft.world.item.ToolMaterial",
                "net.minecraft.data.tags.TagAppender",
                "net.minecraft.world.level.block.state.properties.EnumProperty",
            },
        )

    def test_hop1_pipeline_promoted_from_development(self):
        live = rules.indexed(ROOT, "pipelines")
        dev = rules.indexed(ROOT, "development")
        self.assertIn("neoforge-26.1.2-to-neoforge-1.21.1", live)
        self.assertNotIn("neoforge-26.1.2-to-neoforge-1.21.1", dev)


if __name__ == "__main__":
    unittest.main()
