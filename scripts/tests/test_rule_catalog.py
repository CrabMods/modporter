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
        ]:
            for left, right in [(source, target), (target, source)]:
                with self.subTest(source=left, target=right):
                    rules.check_adjacent_versions({"id": "example", "from": left, "to": right})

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
        self.assertTrue(
            {"forge.transformation-extension", "minecraft.gui-renderable", "minecraft.map-color"}
            <= set(summary["contracts"])
        )
        rows = []
        rules.review(ROOT, route=route_id, emit=rows.append, action="contracts")
        backport_reverse_count = sum(
            1 for c in self.specs.values()
            if c["route"] == backport_id and c.get("reverse", {}).get("route") == route_id
        )
        self.assertEqual(len(rows), 2 * len(summary["contracts"]) + backport_reverse_count)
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
            if "reverse" in self.specs[cid]:
                self.assertEqual(self.specs[cid]["reverse"]["route"], backport_id)
        backport_result = rules.review(ROOT, route=backport_id)
        self.assertEqual(len(backport_result), 1)
        self.assertIn("minecraft.item-display-context", backport_result[0]["contracts"])
        self.assertEqual(self.specs["minecraft.item-display-context"]["reverse"]["route"], route_id)

    def test_forge1182_contracts_project_guarded_and_one_way_inverses(self):
        route = "forge-1.18.2-to-forge-1.19.2"
        rows = []
        rules.review(ROOT, route=route, emit=rows.append, action="contracts")
        by_id = {}
        for row in rows:
            by_id.setdefault(row["contract"], []).append(row)
        self.assertTrue({
            "minecraft.mutable-component",
            "forge.entity-join-level-event",
            "minecraft.structure",
            "forge.client-item-extensions",
        } <= set(by_id))
        for cid, pair in by_id.items():
            fwd, rev = pair
            self.assertTrue(fwd["reviewOnly"] and rev["reviewOnly"])
            if self.specs[cid]["operation"] == "rename-type":
                self.assertEqual(fwd["operation"], "rename-type")
                self.assertEqual(rev["operation"], "rename-type")
                self.assertEqual(fwd["match"], rev["result"])
            else:
                self.assertEqual(fwd["operation"], "merge-types")
                self.assertEqual(rev["operation"], "reject-ambiguous")
                self.assertNotIn("result", rev)

    def test_catalog_edits_do_not_invalidate_native_results(self):
        paths = ["scripts/rules.py", "scripts/rule_inventory.py", "scripts/rule_contracts.py",
                 "docs/rules/contracts/minecraft.resource-location.json"]
        plan = check_components.plan(paths, self.registry)
        self.assertEqual(plan["python"], ["test_contract_consistency.py", "test_rule_catalog.py",
                                          "test_unified_rule_v2.py"])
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

    def test_all_seven_legacy_forge_routes_have_verified_contracts_and_policies(self):
        legacy_forge_routes = (
            "forge-1.7.10-to-forge-1.8.9",
            "forge-1.8.9-to-forge-1.12.2",
            "forge-1.12.2-to-forge-1.16.5",
            "forge-1.16.5-to-forge-1.18.2",
            "forge-1.18.2-to-forge-1.19.2",
            "forge-1.19.2-to-forge-1.20.1",
            "forge-1.20.1-to-forge-1.19.2",
        )
        self.assertGreaterEqual(len(self.specs), 120)
        summary_by_route = {row["id"]: row for row in rules.review(ROOT) if "contracts" in row}
        for route_id in legacy_forge_routes:
            with self.subTest(route=route_id):
                cids = summary_by_route[route_id]["contracts"]
                self.assertTrue(cids, f"Expected reviewed contracts on {route_id}")
                for cid in cids:
                    spec = self.specs[cid]
                    fwd, rev = contracts.project(spec, self.edges)
                    self.assertTrue(fwd["reviewOnly"] and rev["reviewOnly"])
                    fwd_known = dict.fromkeys(fwd["requires"], True)
                    self.assertEqual(contracts.classify(fwd, True, fwd_known), "MATCH")
                    self.assertEqual(contracts.classify(fwd, False, fwd_known), "UNRELATED")
                    self.assertEqual(contracts.classify(fwd, None, fwd_known), "REJECT")
                    for guard in fwd_known:
                        self.assertEqual(contracts.classify(fwd, True, {**fwd_known, guard: False}), "REJECT")
                    if spec["operation"] == "merge-types":
                        self.assertEqual(rev["operation"], "reject-ambiguous")
                        self.assertNotIn("result", rev)
                        self.assertEqual(contracts.classify(rev, True, dict.fromkeys(rev["requires"], True)), "REJECT")
                    else:
                        self.assertEqual(fwd["match"], rev["result"])
                        self.assertEqual(fwd["result"], rev["match"])
                        rev_known = dict.fromkeys(rev["requires"], True)
                        self.assertEqual(contracts.classify(rev, True, rev_known), "MATCH")
                        self.assertEqual(contracts.classify(rev, False, rev_known), "UNRELATED")
                        self.assertEqual(contracts.classify(rev, None, rev_known), "REJECT")
        paired_1192_1201 = [
            c for c in self.specs.values()
            if {c["route"], c.get("reverse", {}).get("route")} == {
                "forge-1.19.2-to-forge-1.20.1", "forge-1.20.1-to-forge-1.19.2"
            }
        ]
        self.assertEqual(len(paired_1192_1201), 12)

    def test_verified_in_both_sdks_provenance_fails_closed_when_unverified(self):
        verified_row = {"from": "net.neoforged.Foo", "to": "net.minecraftforge.Foo", "verifiedInBothSdks": "true"}
        unverified_row = {"from": "net.neoforged.Bar", "to": "net.minecraftforge.Bar", "verifiedInBothSdks": "false"}
        extra_key_row = {"from": "net.neoforged.Baz", "to": "net.minecraftforge.Baz", "verifiedInBothSdks": "true", "keepNested": ["Inner"]}
        payload = {"types": [verified_row, unverified_row, extra_key_row], "methods": [], "fields": []}
        rows = list(inventory.json_records("api-types.json", payload))
        self.assertEqual([r[1] for r in rows], ["candidate", "constraints", "constraints"])

    def test_all_table_backed_routes_have_3500_plus_verified_contracts(self):
        self.assertGreaterEqual(len(self.specs), 3500)
        table_backed_routes = (
            "fabric-1.20.1-to-fabric-1.21.1",
            "fabric-1.21.1-to-fabric-26.1.2",
            "forge-1.7.10-to-forge-1.8.9",
            "forge-1.8.9-to-forge-1.12.2",
            "forge-1.12.2-to-forge-1.16.5",
            "forge-1.16.5-to-forge-1.18.2",
            "forge-1.18.2-to-forge-1.19.2",
            "forge-1.19.2-to-forge-1.20.1",
            "forge-1.20.1-to-forge-1.19.2",
            "forge-1.20.1-to-neoforge-1.21.1",
            "neoforge-1.21.1-to-forge-1.20.1",
            "neoforge-1.21.1-to-neoforge-26.1.2",
        )
        summary_by_route = {row["id"]: row for row in rules.review(ROOT) if "contracts" in row}
        self.assertGreaterEqual(len(summary_by_route["forge-1.8.9-to-forge-1.12.2"]["contracts"]), 278)
        self.assertGreaterEqual(len(summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"]), 528)
        self.assertGreaterEqual(len(summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"]), 1727)
        self.assertGreaterEqual(len(summary_by_route["forge-1.18.2-to-forge-1.19.2"]["contracts"]), 190)
        self.assertEqual(len(summary_by_route["forge-1.20.1-to-neoforge-1.21.1"]["contracts"]), 53)
        self.assertGreaterEqual(len(summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"]), 568)
        self.assertGreaterEqual(len(summary_by_route["neoforge-1.21.1-to-neoforge-26.1.2"]["contracts"]), 180)
        self.assertIn("minecraft.forge1165.brain", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.melee-attack-goal", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.ender-dragon", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.creeper", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.piglin", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.villager", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.large-fireball", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.execute-command", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.anvil-block", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.kelp-plant-block", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.block-matcher", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.enderpearl-item", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.map-item", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.mth", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.shapes", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.matrix4f", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.registry-access", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("forge.forge1122.entity-type", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.main-menu-screen", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.i-resource-manager", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.potion", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1165.connection", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.data-parameter", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.serverbound-chat-packet", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.clientbound-update-advancements-packet", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("neoforge.neo1211backport.bus-builder-impl", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.log-markers", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.loading-log-markers", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.crash-report-callables", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.chunk-render-type-set", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.render-block-screen-effect-event", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.baked-model-wrapper", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.i-texture-render-type-lookup", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.basic-item-listing", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.dummy-saved-data", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.difficulty-change-event", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.living-experience-drop-event", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.dispense-fluid-container", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.data-pack-registries-hooks", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.time-tracker", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("minecraft.forge1165.server-advancement-manager", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.inventory-change-trigger", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.command-source", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.block-pos-argument", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.loot-tables", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.set-item-count-function", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.poi-manager", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.saved-data", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1122.ender-dragon-entity", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.melee-attack-goal", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.biped-model", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.loot-table-manager", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.workbench-container", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1165.shaped-recipe", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.block-source", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.wall-climber-navigation", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.nbt-io", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.pack-repository", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.mutable-component", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge189.particle-firework", summary_by_route["forge-1.8.9-to-forge-1.12.2"]["contracts"])
        self.assertIn("minecraft.forge189.chunk-generator-end", summary_by_route["forge-1.8.9-to-forge-1.12.2"]["contracts"])
        self.assertIn("minecraft.forge189.c-packet-player-try-use-item-on-block", summary_by_route["forge-1.8.9-to-forge-1.12.2"]["contracts"])
        self.assertIn("minecraft.forge189.s-packet-chunk-data", summary_by_route["forge-1.8.9-to-forge-1.12.2"]["contracts"])
        self.assertIn("forge.forge1122.asm-event-handler", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.mob-spawner-tile-entity", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.elytra-item", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.s-chunk-data-packet", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1165.untouching-enchantment", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.anvil-menu", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.spawner-block-entity", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.potion-brewing", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1182.stronghold-small-door-type", summary_by_route["forge-1.18.2-to-forge-1.19.2"]["contracts"])
        self.assertIn("forge.forge1182.screen-event-render-pre", summary_by_route["forge-1.18.2-to-forge-1.19.2"]["contracts"])
        self.assertIn("forge.forge1182.gather-data-generator-config", summary_by_route["forge-1.18.2-to-forge-1.19.2"]["contracts"])
        self.assertIn("minecraft.neo2612.drowned", summary_by_route["neoforge-1.21.1-to-neoforge-26.1.2"]["contracts"])
        self.assertIn("minecraft.neo2612.trade-trigger", summary_by_route["neoforge-1.21.1-to-neoforge-26.1.2"]["contracts"])
        self.assertIn("neoforge.neo1211backport.item-handler-helper", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.living-attack-event", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.i-forge-level", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.deferred-register", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("forge.forge189.game-data", summary_by_route["forge-1.8.9-to-forge-1.12.2"]["contracts"])
        self.assertIn("minecraft.forge189.biome-provider", summary_by_route["forge-1.8.9-to-forge-1.12.2"]["contracts"])
        self.assertIn("minecraft.forge189.player-list", summary_by_route["forge-1.8.9-to-forge-1.12.2"]["contracts"])
        self.assertIn("forge.forge1122.fluid-tank", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.pickaxe-item", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1122.goal-selector", summary_by_route["forge-1.12.2-to-forge-1.16.5"]["contracts"])
        self.assertIn("minecraft.forge1165.food-properties", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.friendly-byte-buf", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1165.multi-buffer-source", summary_by_route["forge-1.16.5-to-forge-1.18.2"]["contracts"])
        self.assertIn("minecraft.forge1182.stronghold-pieces", summary_by_route["forge-1.18.2-to-forge-1.19.2"]["contracts"])
        self.assertIn("forge.forge1182.viewport-compute-camera-angles", summary_by_route["forge-1.18.2-to-forge-1.19.2"]["contracts"])
        self.assertIn("minecraft.neo1211backport.block-path-types", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.forge-config-spec", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("neoforge.neo1211backport.shield-block-event", summary_by_route["neoforge-1.21.1-to-forge-1.20.1"]["contracts"])
        self.assertIn("minecraft.neo2612.tag-appender", summary_by_route["neoforge-1.21.1-to-neoforge-26.1.2"]["contracts"])
        self.assertIn("minecraft.neo2612.bee", summary_by_route["neoforge-1.21.1-to-neoforge-26.1.2"]["contracts"])
        self.assertIn("minecraft.neo2612.player-trigger", summary_by_route["neoforge-1.21.1-to-neoforge-26.1.2"]["contracts"])
        for fabric_route, minimum in (("fabric-1.20.1-to-fabric-1.21.1", 3),
                                      ("fabric-1.21.1-to-fabric-26.1.2", 57)):
            self.assertTrue(self.live[fabric_route]["tables"])
            self.assertGreaterEqual(len(summary_by_route[fabric_route]["contracts"]), minimum)
        for route_id in table_backed_routes:
            for cid in summary_by_route[route_id]["contracts"]:
                spec = self.specs[cid]
                fwd, rev = contracts.project(spec, self.edges)
                self.assertTrue(fwd["reviewOnly"] and rev["reviewOnly"])
                fwd_known = dict.fromkeys(fwd["requires"], True)
                self.assertEqual(contracts.classify(fwd, True, fwd_known), "MATCH")
                self.assertEqual(contracts.classify(fwd, False, fwd_known), "UNRELATED")
                self.assertEqual(contracts.classify(fwd, None, fwd_known), "REJECT")
                if spec["operation"] == "merge-types":
                    self.assertEqual(rev["operation"], "reject-ambiguous")
                    self.assertEqual(contracts.classify(rev, True, dict.fromkeys(rev["requires"], True)), "REJECT")
                elif spec["operation"] == "rename-type":
                    self.assertEqual(fwd["match"], rev["result"])
                    self.assertEqual(fwd["result"], rev["match"])
                    rev_known = dict.fromkeys(rev["requires"], True)
                    self.assertEqual(contracts.classify(rev, True, rev_known), "MATCH")
                    self.assertEqual(contracts.classify(rev, False, rev_known), "UNRELATED")
                    self.assertEqual(contracts.classify(rev, None, rev_known), "REJECT")


if __name__ == "__main__":
    unittest.main()
