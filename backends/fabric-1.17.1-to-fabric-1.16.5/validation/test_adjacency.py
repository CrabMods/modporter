"""Check both directions of this route's shared Fabric and Forge boundary."""
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
from rules import check_adjacent_versions


class AdjacencyTest(unittest.TestCase):
    def test_fabric_intermediate_step_preserves_direct_forge_step(self):
        for left, right, supported in (("1.16.5", "1.17.1", "fabric"),
                                       ("1.17.1", "1.18.2", "fabric"),
                                       ("1.16.5", "1.18.2", "forge")):
            for loader in ("fabric", "forge"):
                for source, target in ((left, right), (right, left)):
                    edge = {"id": f"{loader}-{source}-to-{loader}-{target}",
                            "from": f"{loader}@{source}", "to": f"{loader}@{target}"}
                    with self.subTest(route=edge["id"]):
                        if loader == supported:
                            check_adjacent_versions(edge)
                        else:
                            with self.assertRaisesRegex(ValueError, "adjacent"):
                                check_adjacent_versions(edge)
