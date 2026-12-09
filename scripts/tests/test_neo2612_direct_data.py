import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from verify_neo2612_direct_data import data_payload, source_coverage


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
        files, _, findings = data_payload(direct)
        self.assertEqual(len(files), 1)
        self.assertTrue(any("rejects the vanilla AIR item" in finding for finding in findings), findings)

    def test_missing_recipe_is_found_from_the_original_input_tree(self):
        root = self.root / "input"
        recipe = root / RECIPE.replace("/recipe/", "/recipes/")
        recipe.parent.mkdir(parents=True)
        recipe.write_text('{"type":"example:pressing"}', encoding="utf-8")
        required, excluded, missing = source_coverage([root], {}, lambda _: False)
        self.assertEqual(required, {RECIPE})
        self.assertEqual(excluded, [])
        self.assertEqual(missing, [RECIPE])

    def test_source_coverage_only_accepts_an_explicit_exclusion(self):
        recipe = self.root / RECIPE
        recipe.parent.mkdir(parents=True)
        recipe.touch()
        self.assertEqual(source_coverage([self.root], {}, lambda name: name == RECIPE), ({RECIPE}, [RECIPE], []))

    def test_legacy_biome_codecs_cannot_reach_the_direct_jar(self):
        name = "data/example/worldgen/biome/forest.json"
        jar = self.jar("direct.jar", {name: {"carvers": {}, "effects": {"sky_color": 0}}})
        files, _, findings = data_payload(jar)
        self.assertEqual(set(files), {name})
        self.assertEqual(findings, [
            f"Removed per-step biome carver map in {name}",
            f"Legacy biome effects must be carried as environment attributes in {name}",
        ])


if __name__ == "__main__":
    unittest.main()
