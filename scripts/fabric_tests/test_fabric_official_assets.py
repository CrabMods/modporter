"""No-game controls: common/Fabric data rules, reviewed recipes and selector linkage."""
from copy import deepcopy
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fabric_official_assets as assets
import fabric_official_independent as builder
from fabric.route import Entry, Refused, digest, json_object, render_json, tree_digest


def parse(raw):
    return json_object(raw, "fixture")


class DataProjection(unittest.TestCase):
    def setUp(self):
        self.shaped = {
            "type": "minecraft:crafting_shaped", "group": "fixture:g", "pattern": ["xx ", " y "],
            "key": {"x": {"tag": "c:wooden_rods"}, "y": {"item": "fixture:stool"}},
            "result": {"item": "fixture:tall", "count": 2},
        }
        self.shapeless = {
            "type": "minecraft:crafting_shapeless",
            "ingredients": [[{"item": "fixture:red"}, {"item": "fixture:blue"}], {"tag": "c:fiber"}],
            "result": {"item": "fixture:tall"},
        }
        self.advancement = {
            "parent": "minecraft:recipes/root", "rewards": {"recipes": ["fixture:stool", "fixture:tall"]},
            "criteria": {
                "a": {"trigger": "minecraft:inventory_changed", "conditions": {"items": [
                    {"tag": "c:wooden_rods"}, {"items": ["fixture:a", "fixture:b"]}, {"items": ["fixture:c"]},
                ]}},
                "b": {"trigger": "minecraft:recipe_unlocked", "conditions": {"recipe": "fixture:tall"}},
            }, "requirements": [["b", "a"]],
        }
        self.loot = {
            "type": "minecraft:block", "pools": [
                {"rolls": 1, "conditions": [{"condition": "minecraft:survives_explosion"}], "entries": [
                    {"type": "minecraft:item", "name": "fixture:tall",
                     "functions": [{"function": "minecraft:copy_name", "source": "block_entity"}],
                     "conditions": [{"condition": "minecraft:block_state_property",
                                     "block": "fixture:tall", "properties": {"part": "head"}}]},
                ]},
            ],
        }
        self.path = "data/fixture/"
        self.records = {
            "data/c/tags/items/wooden_rods.json": {"replace": False, "values": ["minecraft:stick"]},
            "data/c/tags/blocks/seats.json": {"replace": True, "values": ["fixture:tall"]},
            self.path+"recipes/tall.json": self.shaped, self.path+"recipes/stool.json": self.shapeless,
            self.path+"advancements/food/unlock.json": self.advancement,
            self.path+"loot_tables/blocks/tall.json": self.loot,
        }

    def run_data(self):
        return assets.data_files({k: render_json(v) for k, v in self.records.items()})

    def test_namespaces_groups_and_slots_are_not_flattened(self):
        result, proof = self.run_data()
        a = parse(result[self.path + "recipe/tall.json"])
        b = parse(result[self.path + "recipe/stool.json"])
        self.assertEqual(a, self.shaped | {"result": {"id": "fixture:tall", "count": 2}})
        self.assertEqual(b, self.shapeless | {"result": {"id": "fixture:tall", "count": 1}})
        self.assertEqual(proof["directories"], {
            "recipe": 2, "tags/item": 1, "tags/block": 1, "advancement": 1, "loot_table": 1})
        self.assertEqual(proof["external_item_tags"], ["c:fiber"])
        self.assertEqual(len(proof["moved"]), 6)
        self.assertEqual(result["data/c/tags/item/wooden_rods.json"],
                         render_json(self.records["data/c/tags/items/wooden_rods.json"]))
        self.assertEqual(result[self.path + "loot_table/blocks/tall.json"], render_json(self.loot))

    def test_holder_and_tag_are_distinct_from_a_recipe_ingredient(self):
        result, _ = self.run_data()
        target = deepcopy(self.advancement)
        target["criteria"]["a"]["conditions"]["items"] = [
            {"items": "#c:wooden_rods"}, {"items": ["fixture:a", "fixture:b"]}, {"items": "fixture:c"}]
        self.assertEqual(target, parse(result[self.path + "advancement/food/unlock.json"]))
        ingredient = parse(result[self.path + "recipe/tall.json"])["key"]["x"]
        self.assertEqual(ingredient, {"tag": "c:wooden_rods"})

    def test_refuse_ambiguous_shaped_grid(self):
        self.shaped["pattern"] = ["Xx ", " y "]
        with self.assertRaises(Refused):
            self.run_data()

    def test_refuse_empty_mixed_or_nested_alternatives(self):
        for value in ([], {"item": "x:s", "tag": "c:f"}, [[{"item": "x:s"}]], {"type": "x:tool"}):
            with self.subTest(value=value), self.assertRaises(Refused):
                assets.ingredient(value, set())

    def test_refuse_data_loss_or_wrong_count(self):
        for value in ({"count": True}, {"count": 0}, {"count": 65}, {"count": 3.0},
                      {"nbt": "{}"}, {"id": "x:a"}, {"item": "x:/bad"}):
            with self.subTest(value=value), self.assertRaises(Refused):
                assets.recipe(self.shaped | {"result": {"item": "x:test"} | value}, set())

    def test_refuse_nested_condition_and_mixed_item_predicate(self):
        self.advancement["criteria"]["a"]["conditions"]["items"][0]["items"] = ["fixture:c"]
        with self.assertRaises(Refused):
            self.run_data()
        self.advancement["criteria"]["a"]["conditions"] = {"items": [{"tag": "x:y"}], "player": []}
        with self.assertRaises(Refused):
            self.run_data()

    def test_refuse_dangling_recipe_rewards(self):
        self.advancement["rewards"]["recipes"].append("fixture:other")
        with self.assertRaises(Refused):
            self.run_data()

    def test_refuse_unknown_or_already_moved_files(self):
        for path in ("data/a/tags/worldgen/x.json", "data/z/recipe/q.json", "data/../recipes/r.json",
                     "data/x/loot_tables/z.mcmeta", "data/a/advancements/../path.json"):
            with self.subTest(path=path), self.assertRaises(Refused):
                assets.data_files({path: render_json(self.shaped)})

    def test_refuse_unreviewed_loot_or_duplicate_json_keys(self):
        self.loot["pools"][0]["entries"][0]["functions"][0]["function"] = "minecraft:copy_nbt"
        with self.assertRaises(Refused):
            self.run_data()
        with self.assertRaises(Refused):
            assets.data_files({"data/v/recipes/x.json": b'{"type":1,"type":2}'})

    def test_dual_pack_does_not_silently_remove_overlays(self):
        p = {"pack": {"pack_format": 13, "description": "${mod_name} resources"}}
        current = parse(assets.pack(render_json(p), "Demo"))["pack"]
        self.assertEqual(current["description"], "Demo resources")
        self.assertEqual(current["pack_format"], 34)
        self.assertEqual(current["supported_formats"], {"min_inclusive": 34, "max_inclusive": 48})
        for unsupported in ({"overlays": {}}, {"filter": {}}, {"features": []}):
            with self.subTest(key=unsupported), self.assertRaises(Refused):
                assets.pack(render_json(p | unsupported), "Demo")


class ArtifactControls(unittest.TestCase):
    def test_shared_refmap_eligibility_counts_and_sides(self):
        owners = {}
        m = {"package": "example.mixin", "minVersion": "0.8", "compatibilityLevel": "JAVA_17",
             "client": ["Painter"], "server": [], "mixins": ["Server"],
             "required": True, "injectors": {"defaultRequire": 1}}
        result = parse(assets.mixins(render_json(m), "r.json", owners))
        self.assertEqual(result, m | {"refmap": "r.json", "compatibilityLevel": "JAVA_21"})
        self.assertEqual(owners, {"example/mixin/Painter": "client", "example/mixin/Server": "mixins"})
        with self.assertRaises(Refused):
            assets.mixins(render_json(m), "r.json", owners)
        for change in ({"refmap": "other.json"}, {"required": False}, {"plugin": "x.P"},
                       {"injectors": {"defaultRequire": 0}}, {"injectors": {"defaultRequire": True}}):
            with self.subTest(change=change), self.assertRaises(Refused):
                assets.mixins(render_json(m | change), "r.json", {})

    def test_shadow_and_handler_must_agree_with_independent_records(self):
        records = "FIELD\tx/Y\tI\ta\tfield_19\nx/Y\tfoo\tLnet/minecraft/class_13;method_30()V\n"
        table = {"x/Y": {"foo": "Lnet/minecraft/class_13;method_30()V"}}
        ref = render_json({"mappings": table, "data": {"named:intermediary": table}})
        tiny = b"v1\tnamed\tintermediary\nFIELD\tx/Y\tI\ta\tfield_19\n"
        def check(rows):
            return builder.verify_selectors({"x/Y": "server"}, rows, ref, tiny)
        self.assertEqual(check(records)["selectors"], 1)
        for altered in (records.replace("field_19", "field_20"), records.replace("foo", "bar"),
                        records.replace("()V", "(I)V"), records + records, records.replace("x/Y", "x/Z"),
                        records.splitlines()[0]):
            with self.subTest(rows=altered), self.assertRaises(Refused):
                check(altered)

    def test_approved_scope_binds_rule_and_projection(self):
        tree = {"fixture": Entry(b"author", 0o644)}
        raw = {"projection": b"private review"}
        recipe = {"kind": builder.KIND, "schema": 1, "source_tree_sha256": tree_digest(tree),
                  "projection_sha256": digest(raw["projection"]), "rules_sha256": builder.identity(),
                  "source_date_epoch": 1750000000, "resource_review_sha256": "1"*64,
                  "modules": dict.fromkeys(builder.MODULES), "tools": dict.fromkeys(builder.TOOLS)}
        self.assertEqual(builder.package_inputs(recipe, tree, raw), 1750000000)
        for change in ({"modules": {}}, {"rules_sha256": "0"*64}, {"unknown": 0}, {"schema": True},
                       {"projection_sha256": "1"*64}, {"resource_review_sha256": None}, {"source_date_epoch": False}):
            with self.subTest(change=change), self.assertRaises(Refused):
                builder.package_inputs(recipe | change, tree, raw)

    def test_reuse_verifies_every_output_and_cannot_promote(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            receipt = root / "independent-build.json"
            name = "example.jar"
            (root / name).write_bytes(b"archive")
            (root / "logs").mkdir()
            expected = {}
            for path in builder.LOGS:
                blob = path.encode()
                (root / path).write_bytes(blob)
                expected[path] = digest(blob)
            inputs = {"source": "abc"}
            pin = digest(render_json(inputs))
            archive = {"name": name, "bytes": 7, "sha256": digest(b"archive")}
            checked = {"kind": builder.KIND, "status": builder.independent.LABEL, "inputs": inputs,
                       "inputs_sha256": pin, "logs_sha256": expected, "archive": archive, **builder.PROTECTED}
            def check(update):
                receipt.write_bytes(render_json(checked | update))
                return builder.cached(root, digest(receipt.read_bytes()), root / "outside", pin, name)
            self.assertEqual(check({}), archive)
            for update in ({"loom_primary": "PASS"}, {"handoff": "ADMITTED"}, {"knot": "PASS"},
                           {"linux_headless": "PASS"}, {"inputs": {"source": "other"}}):
                with self.subTest(change=update), self.assertRaises(Refused):
                    check(update)
            for path in (*builder.LOGS, name):
                old = (root / path).read_bytes()
                (root / path).write_bytes(b"changed")
                with self.subTest(path=path), self.assertRaises(Refused):
                    check({})
                (root / path).write_bytes(old)


if __name__ == "__main__":
    unittest.main()
