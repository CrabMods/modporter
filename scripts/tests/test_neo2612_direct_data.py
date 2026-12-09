import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from verify_neo2612_direct_data import compare, data_payload


LOOT = "data/example/loot_table/blocks/itemless.json"
RECIPE = "data/example/recipe/pressing/example.json"


class DirectDataTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def jar(self, name, entries):
        path = self.root / name
        with zipfile.ZipFile(path, "w") as archive:
            for entry, payload in entries.items():
                archive.writestr(entry, json.dumps(payload))
        return path

    @staticmethod
    def loot(entry):
        return {"pools": [{"rolls": 1, "entries": [
            {"type": "minecraft:alternatives", "children": [entry]},
        ]}]}

    def test_regeneration_cannot_mask_legacy_air_in_direct_jar(self):
        direct = self.jar("direct.jar", {LOOT: self.loot({"type": "item", "name": "air", "weight": 3})})
        generated = self.jar("generated.jar", {LOOT: self.loot({"type": "example:modporter_legacy_air", "weight": 3})})
        self.assertFalse(data_payload(generated)[2])
        count, findings = compare(direct, generated)
        self.assertEqual(count, 1)
        self.assertTrue(any("rejects the vanilla AIR item" in finding for finding in findings), findings)

    def test_missing_recipe_or_changed_weight_fails(self):
        direct = self.jar("direct.jar", {LOOT: self.loot({"type": "example:modporter_legacy_air", "weight": 2})})
        generated = self.jar("generated.jar", {
            LOOT: self.loot({"type": "example:modporter_legacy_air", "weight": 3}),
            RECIPE: {"type": "example:pressing"},
        })
        _, findings = compare(direct, generated)
        self.assertEqual(findings, [
            f"Missing from direct candidate: {RECIPE}",
            f"Direct candidate data differs: {LOOT}#/pools/0/entries/0/children/0/weight",
        ])

    def test_json_object_order_and_numeric_spelling_do_not_change_data(self):
        direct = self.jar("direct.jar", {RECIPE: {"type": "example:pressing", "duration": 1}})
        generated = self.jar("generated.jar", {RECIPE: {"duration": 1.0, "type": "example:pressing"}})
        self.assertEqual(compare(direct, generated), (1, []))


if __name__ == "__main__":
    unittest.main()
