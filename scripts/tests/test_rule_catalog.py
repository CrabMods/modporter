import copy
import gzip
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import check_components
import ci_scope
import components
import rule_contracts as contracts
import rule_inventory as inventory
import rules


class RuleCatalogTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.registry = components.load(ROOT)
        cls.live = rules.indexed(ROOT, "pipelines")
        cls.dev = rules.indexed(ROOT, "development")
        cls.edges = {**cls.registry.routes, **cls.dev}
        cls.specs = rules.indexed(ROOT, "contracts")
        cls.nbt = cls.specs["minecraft.nbt.compound.read-string"]
        cls.neo = cls.nbt["route"]

    def test_component_coverage_and_report_only_boundary(self):
        serial = json.dumps(self.registry.registry(), sort_keys=True)
        result = rules.review(ROOT)
        main = [x for x in result if "providers" in x]
        self.assertEqual({x["id"] for x in main}, self.registry.routes.keys())
        self.assertEqual(serial, json.dumps(components.load(ROOT).registry(), sort_keys=True))
        self.assertTrue(all(x["files"] and x["providers"] for x in main))
        self.assertEqual([v for r in main for v in r["existingFallback"]], ["legacy-enchantment-post-hurt"])
        counts = next(x["entries"] for x in main if x["id"] == self.neo)
        self.assertEqual([counts[k] for k in ("candidate", "generated-helper", "collision", "constraints")],
                         [187, 138, 4, 6])
        self.assertNotIn(self.nbt["reverse"]["route"], self.registry.routes)

    def test_missing_descriptor_or_duplicate_snapshot_fails(self):
        partial = dict(self.live)
        del partial[self.neo]
        with self.assertRaisesRegex(ValueError, "Missing or obsolete"):
            rules.validate_layout(self.registry, partial, self.dev)
        with self.assertRaisesRegex(ValueError, "promote"):
            rules.validate_layout(self.registry, self.live, {self.neo: dict(
                next(iter(self.dev.values())), id=self.neo)})

    def test_single_edge_cannot_skip_a_minecraft_version(self):
        # Check the endpoints, even if the id still names a valid adjacent pair.
        registry = copy.deepcopy(self.registry)
        registry.routes[self.neo]["from"] = "forge@1.20.1"
        with self.assertRaisesRegex(ValueError, "adjacent"):
            rules.validate_layout(registry, self.live, self.dev)
        for source, target in [
            ("fabric@1.20.1", "fabric@26.1.2"),
            ("neoforge@26.1.2", "forge@1.20.1"),
            ("forge@1.20.1", "forge@1.18.2"),
            ("forge@1.19.2", "forge@1.22.0"),
        ]:
            key = "-to-".join(x.replace("@", "-") for x in (source, target))
            row = {"id": key, "from": source, "to": target, "status": "PLANNED",
                   "commit": "a" * 40, "packs": [], "roots": [], "entry": None}
            with self.subTest(route=key), self.assertRaisesRegex(ValueError, "adjacent"):
                rules.validate_layout(self.registry, self.live, {key: row})

    def test_adjacent_versions_accept_each_direction_independently(self):
        for source, target in [
            ("forge@1.18.1", "forge@1.19.2"),
            ("forge@1.18.2", "forge@1.19.2"),
            ("forge@1.19.2", "forge@1.20.1"),
            ("forge@1.20.1", "neoforge@1.21.1"),
            ("neoforge@1.21.1", "neoforge@26.1.2"),
            ("fabric@1.20.1", "fabric@1.21.1"),
            ("fabric@1.21.1", "fabric@26.1.2"),
            ("neoforge@26.1.2", "fabric@26.1.2"),
        ]:
            for left, right in [(source, target), (target, source)]:
                with self.subTest(source=left, target=right):
                    rules.check_adjacent_versions({"id": "example", "from": left, "to": right})

    def test_cross_loader_requires_exact_same_or_adjacent_version(self):
        for source, target in [
            ("forge@1.18.1", "forge@1.18.2"),
            ("neoforge@26.1.2", "neoforge@26.1.2"),
            ("neoforge@1.20.1", "fabric@26.1.2"),
            ("neoforge@26.1.2", "fabric@1.20.1"),
        ]:
            with self.subTest(source=source, target=target), self.assertRaisesRegex(ValueError, "adjacent"):
                rules.check_adjacent_versions({"id": "example", "from": source, "to": target})

    def test_bidirectional_contracts_are_inspectable_not_executable(self):
        rows = []
        rules.review(ROOT, route=self.neo, emit=rows.append, action="contracts")
        nbt = [r for r in rows if r["contract"] == self.nbt["id"]]
        self.assertEqual([r["operation"] for r in nbt], ["append-literal", "remove-proven-literal"])
        self.assertTrue(all(r["reviewOnly"] for r in rows))
        self.assertEqual(nbt[0]["match"], nbt[1]["result"])
        self.assertEqual(nbt[0]["to"], nbt[1]["from"])
        self.assertEqual(nbt[1]["parameters"], ["java.lang.String"] * 2)
        self.assertEqual(nbt[0]["literal"], nbt[1]["literal"])

    def test_unknown_is_never_unrelated_or_a_default(self):
        _, reverse = contracts.project(self.nbt, self.edges)
        known = dict.fromkeys(reverse["requires"], True)
        def classify(owner=True, proof=known, value=""):
            return contracts.classify(reverse, owner, proof,
                                      trailing_literal={"type": "java.lang.String", "value": value})
        self.assertEqual(classify(), "MATCH")
        self.assertEqual(classify(False), "UNRELATED")
        self.assertEqual(classify(None), "REJECT")
        self.assertEqual(classify(value="Alex"), "REJECT")
        self.assertEqual(contracts.classify(reverse, True, known), "REJECT")
        for guard in known:
            self.assertEqual(classify(proof={**known, guard: False}), "REJECT")
            self.assertEqual(classify(proof={k: True for k in known if k != guard}), "REJECT")

    def test_ambiguity_has_no_generated_inverse(self):
        _, inverse = contracts.project(self.specs["minecraft.tool-material"], self.edges)
        self.assertNotIn("result", inverse)
        self.assertEqual(contracts.classify(inverse, True, dict.fromkeys(inverse["requires"], True)), "REJECT")
        relations = contracts.Relations()
        for source in ["Tier", "Tiers"]:
            relations.observe({"role": "api", "kind": "collision", "value": {"from": source, "to": "ToolMaterial"}})
        self.assertEqual(relations.origins["ToolMaterial"], ["Tier", "Tiers"])
        with self.assertRaisesRegex(ValueError, "ambiguous type"):
            relations.bind(dict(id="test", operation="rename-type", **{"from": "Tier", "to": "ToolMaterial"}))

    def test_legacy_member_index_does_not_invent_a_reverse_signature(self):
        rel = contracts.Relations(include_members=True)
        item = {"route": "sample", "path": "old-renames.tsv", "role": "mapping", "kind": "mapping",
                "value": ["M", "owner", "old", "(I)V", "new"], "location": "1", "sha256": "digest"}
        rel.observe(item)
        rel.observe({**item, "path": "method-renames.json", "value": {
            "forgeClass": "owner", "forgeMethod": "gone", "neoForgeClass": "", "neoForgeMethod": ""}})
        renamed, removed = rel.candidates()
        self.assertEqual(renamed["signatureHint"], "(I)V")
        self.assertEqual(renamed["category"], "constraints")
        self.assertIsNone(removed["target"])
        self.assertEqual(removed["category"], "removed")
        with self.assertRaises(ValueError):
            rel.observe({**item, "value": ["M", "owner", "old", "new"]})

    def test_reverse_lookup_is_scoped_to_its_own_direction(self):
        rows = []
        key = self.nbt["reverse"]["route"]
        rules.review(ROOT, route=key, emit=rows.append, action="contracts")
        self.assertTrue(rows)
        self.assertEqual({x["from"] for x in rows}, {self.dev[key]["from"]})
        self.assertEqual({x["to"] for x in rows}, {self.dev[key]["to"]})
        self.assertTrue(all(x["reverseReference"]["route"] == key for x in rows))

    def test_unknown_guards_and_weakening_are_blocked(self):
        for change in ({"fallback": "retry"}, {"kind": "EXACT"}, {"operation": "substitute"},
                       {"requires": self.nbt["requires"] + ["best-effort"]}, {"reject": []},
                       {"literal": {"type": "java.lang.String", "value": "guessed"}},
                       {"reverse": {**self.nbt["reverse"], "route": self.neo}}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                contracts.project({**self.nbt, **change}, self.edges)

    def test_changed_binding_does_not_ignore_a_new_argument_or_default(self):
        call = {"owner": self.nbt["owner"], "name": "getString", "parameters": self.nbt["parameters"],
                "targetName": "getStringOr", "appendArguments": ['""']}
        for change in ({"appendArguments": ['"x"']}, {"targetArguments": ["$0"]}, {"parameters": ["int"]}):
            rel = contracts.Relations()
            rel.observe({"kind": "method", "role": "api", "value": {**call, **change}})
            with self.assertRaises(ValueError):
                rel.bind(self.nbt)

    def test_dsl_duplicate_headers_and_compressed_tables_keep_locations(self):
        data = b"# doc\n== call C#a()\nx()\n== call C#a()\ny()\n"
        rows = list(inventory.records("a.rules", data, "dsl"))
        self.assertEqual([r[0] for r in rows], ["2", "4"])
        self.assertEqual([r[2]["body"] for r in rows], ["x()", "y()"])
        rows = list(inventory.records("a.tsv.gz", gzip.compress(b"a\tb\nc\tb\n"), "type-pairs"))
        self.assertEqual(rows, [("1", "type-pairs", ["a", "b"]), ("2", "type-pairs", ["c", "b"])])
        with self.assertRaises(ValueError):
            list(inventory.records("a.tsv", b"unknown", "mapping"))
        with self.assertRaises(ValueError):
            list(inventory.records("a.rules", b"no header", "dsl"))
        with self.assertRaises(ValueError):
            list(inventory.inventory([], "test", {"missing.rules": "dsl"}))

    def test_lookup_keeps_api_names_inside_handwritten_visitors(self):
        java = b'var calls = nodes.filter(c -> c.getNameAsString().equals("getStringOr"));'
        rows = list(inventory.records("Compound.java", java, "unclassified"))
        self.assertIn(("1", "literal", ["getStringOr"]), rows)

    def test_sensitive_inputs_do_not_get_a_lenient_json_parser(self):
        path = next(ROOT.glob("backends/*/src/main/resources/**/text-replacements.json"))
        raw = path.read_bytes()
        self.assertEqual(len(inventory.table_data(path.name, raw)["replacements"]), 488)
        with self.assertRaises(ValueError):
            inventory.table_data(path.name, b'{"id":"x" "replacement":"x"}')
        with self.assertRaises(ValueError):
            inventory.read_json('{"a":1,"a":2}')

    def test_directional_code_remains_local_and_no_new_runtime_fallback(self):
        spec = copy.deepcopy(self.live[self.neo])
        with patch.object(rules, "backend_files", return_value=[("NewPass.kt", b"match.acceptFallback (reason)")]):
            with self.assertRaisesRegex(ValueError, "New fallback"):
                rules.check_backend(ROOT, self.registry, spec)

    def test_forge1201_pipeline_and_contracts_are_registered_cleanly(self):
        route_id = "forge-1.19.2-to-forge-1.20.1"
        backport_id = "forge-1.20.1-to-forge-1.19.2"
        self.assertIn(route_id, self.live)
        self.assertIn(backport_id, self.live)
        self.assertNotIn(backport_id, self.dev)
        self.assertNotIn(route_id, rules.indexed(ROOT, "intake"))
        result = rules.review(ROOT, route=route_id)
        self.assertEqual(len(result), 1)
        summary = result[0]
        self.assertEqual(summary["existingFallback"], [])
        self.assertEqual(summary["ambiguousDestinations"], 0)
        self.assertEqual(
            sorted(summary["contracts"]),
            ["forge.transformation-extension", "minecraft.gui-renderable", "minecraft.map-color"],
        )
        rows = []
        rules.review(ROOT, route=route_id, emit=rows.append, action="contracts")
        self.assertEqual(len(rows), 6)
        self.assertTrue(all(r["reviewOnly"] for r in rows))
        for cid in summary["contracts"]:
            fwd, rev = contracts.project(self.specs[cid], self.edges)
            known = dict.fromkeys(fwd["requires"], True)
            self.assertEqual(contracts.classify(fwd, True, known), "MATCH")
            self.assertEqual(contracts.classify(fwd, False, known), "UNRELATED")
            self.assertEqual(contracts.classify(fwd, None, known), "REJECT")
            for guard in known:
                self.assertEqual(contracts.classify(fwd, True, {**known, guard: False}), "REJECT")
            self.assertEqual(rev["from"], fwd["to"])
            self.assertEqual(rev["to"], fwd["from"])
            self.assertEqual(self.specs[cid]["reverse"]["route"], backport_id)

    def test_forge1182_contracts_project_guarded_and_one_way_inverses(self):
        route = "forge-1.18.2-to-forge-1.19.2"
        rows = []
        rules.review(ROOT, route=route, emit=rows.append, action="contracts")
        by_id = {}
        for row in rows:
            by_id.setdefault(row["contract"], []).append(row)
        self.assertEqual(set(by_id), {
            "minecraft.mutable-component",
            "forge.entity-join-level-event",
            "minecraft.structure",
            "forge.client-item-extensions",
        })
        for guarded_id in ("minecraft.mutable-component", "forge.entity-join-level-event"):
            fwd, rev = by_id[guarded_id]
            self.assertEqual(fwd["operation"], "rename-type")
            self.assertEqual(rev["operation"], "rename-type")
            self.assertEqual(fwd["match"], rev["result"])
            self.assertTrue(fwd["reviewOnly"] and rev["reviewOnly"])
        for one_way_id in ("minecraft.structure", "forge.client-item-extensions"):
            fwd, rev = by_id[one_way_id]
            self.assertEqual(fwd["operation"], "merge-types")
            self.assertEqual(rev["operation"], "reject-ambiguous")
            self.assertNotIn("result", rev)
            self.assertTrue(fwd["reviewOnly"] and rev["reviewOnly"])

    def test_catalog_edits_do_not_invalidate_native_results(self):
        paths = ["scripts/rules.py", "scripts/rule_inventory.py", "scripts/rule_contracts.py",
                 "docs/rules/contracts/minecraft.resource-location.json"]
        plan = check_components.plan(paths, self.registry)
        self.assertEqual(plan["python"], ["test_rule_catalog.py"])
        self.assertEqual(plan["tasks"], [])
        self.assertEqual(check_components.native_routes(plan), [])
        self.assertTrue(ci_scope.unchanged_package(paths))
        self.assertFalse(ci_scope.unchanged_package(paths + ["src/main/kotlin/A.kt"]))

    def test_forge1122_to_1165_pipeline_and_contracts_are_registered(self):
        route_id = "forge-1.12.2-to-forge-1.16.5"
        self.assertIn(route_id, self.live)
        self.assertNotIn(route_id, self.dev)
        rows = []
        rules.review(ROOT, route=route_id, emit=rows.append, action="contracts")
        by_contract = {}
        for row in rows:
            by_contract.setdefault(row["contract"], []).append(row)
        for guarded_id in ("minecraft.block-state", "minecraft.nbt-tag-compound"):
            pair = by_contract[guarded_id]
            self.assertEqual([r["operation"] for r in pair], ["rename-type", "rename-type"])
            self.assertTrue(all(r["reviewOnly"] for r in pair))
            self.assertEqual(pair[0]["match"], pair[1]["result"])
            self.assertEqual(pair[0]["result"], pair[1]["match"])
        one_way = by_contract["minecraft.rotated-pillar-block"]
        self.assertEqual([r["operation"] for r in one_way], ["merge-types", "reject-ambiguous"])
        self.assertNotIn("result", one_way[1])
        self.assertEqual(contracts.classify(one_way[1], True, dict.fromkeys(one_way[1]["requires"], True)), "REJECT")


if __name__ == "__main__":
    unittest.main()
