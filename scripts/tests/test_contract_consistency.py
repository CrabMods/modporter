"""Offline invariants for live, inverse and pinned contract evidence."""
from collections import Counter
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import components
import rule_contracts as contracts
import rule_inventory as inventory
import rules


class ContractConsistencyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.catalog = components.load(ROOT)
        cls.live = rules.indexed(ROOT, "pipelines")
        cls.dev = rules.indexed(ROOT, "development")
        cls.edges = {**cls.catalog.routes, **cls.dev}
        cls.specs = rules.indexed(ROOT, "contracts")

    def test_every_contract_has_one_owner_two_projections_and_real_sources(self):
        rows = []
        report = rules.review(ROOT, action="contracts", emit=rows.append)
        owned = Counter(cid for route in report for cid in route.get("contracts", ()))
        self.assertEqual(owned, Counter(self.specs.keys()))
        self.assertEqual(Counter(r["contract"] for r in rows), Counter({k: 2 for k in owned}))
        for fwd, rev in zip(rows[::2], rows[1::2]):
            cid = fwd["contract"]
            spec = self.specs[cid]
            with self.subTest(contract=cid):
                self.assertEqual(rev["contract"], cid)
                self.assertEqual((fwd["from"], fwd["to"]), (rev["to"], rev["from"]))
                self.assertEqual(fwd["result"], rev["match"])
                self.assertEqual(fwd["sources"], rev["sources"])
                self.assertEqual({Path(x["path"]).name for x in fwd["sources"]},
                                 {spec["table"], *spec.get("additionalTables", [])})
                for src in fwd["sources"]:
                    self.assertTrue(src["location"])
                    self.assertRegex(src["sha256"], "^[0-9a-f]{64}$")
                if spec["kind"] == "ONE_WAY":
                    self.assertEqual(rev["operation"], "reject-ambiguous")
                    self.assertNotIn("result", rev)
                    self.assertIsNone(rev["reverseReference"])
                else:
                    self.assertEqual(fwd["match"], rev["result"])
                    if fwd["operation"] == "rename-type":
                        self.assertEqual(fwd["requires"], rev["requires"])
                        self.assertEqual(fwd["reject"], rev["reject"])
                for row in (fwd, rev):
                    self.assertTrue(row["reviewOnly"])
                    known = dict.fromkeys(row["requires"], True)
                    literal = row.get("literal")
                    expected = "REJECT" if row["operation"] == "reject-ambiguous" else "MATCH"
                    self.assertEqual(contracts.classify(row, True, known, trailing_literal=literal), expected)
                    self.assertEqual(contracts.classify(row, None, known, trailing_literal=literal), "REJECT")
                    self.assertEqual(contracts.classify(row, False, known), "UNRELATED")
                    for guard in known:
                        missing = known.copy()
                        del missing[guard]
                        self.assertEqual(contracts.classify(row, True, missing, trailing_literal=literal), "REJECT")
                    for reason in row["reject"]:
                        proof = {**known, reason: True}
                        self.assertEqual(contracts.classify(row, True, proof, trailing_literal=literal), "REJECT")

    def test_duplicate_id_forward_or_inverse_and_orphans_block_review(self):
        spec = self.specs["minecraft.atlas-set"]
        rev = spec["reverse"]
        for change, error in [
            ({}, "Duplicate contract ID"),
            ({"id": "duplicate"}, "Competing contract"),
            ({"id": "other", "from": "other.Source"}, "Competing contract"),
            ({"id": "copied", "route": rev["route"], "from": spec["to"], "to": spec["from"],
              "reverse": {**rev, "route": spec["route"]}}, "Competing contract"),
            ({"id": "orphan", "route": "missing"}, "Unregistered forward"),
            ({"id": "orphan", "table": "missing.tsv"}, "unregistered contract table"),
            ({"id": "orphan", "reverse": {**rev, "route": "missing"}}, "unknown reverse route"),
            ({"id": "orphan", "reverse": {**rev, "table": "missing.tsv"}}, "unknown live reverse table"),
            ({"id": "wrong", "reverse": {**rev, "route": spec["route"]}}, "reverse endpoints"),
        ]:
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, error):
                rules.check_contract_owners([spec, {**spec, **change}], self.live, self.edges)

    def test_all_paired_forge_rows_bind_both_tables_independently(self):
        pairs = [s for s in self.specs.values() if s["route"] == "forge-1.19.2-to-forge-1.20.1"
                 and "reverse" in s]
        self.assertEqual(len(pairs), 11)
        route = "forge-1.20.1-to-forge-1.19.2"
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
        for spec in pairs:
            self.assertEqual(spec["reverse"]["route"], route)
            self.assertEqual(spec["reverse"]["table"], "class-renames.tsv")
            inverse = {**spec, "route": route, "from": spec["to"], "to": spec["from"]}
            self.assertEqual(len(rel.bind(inverse)), 1)
            with self.assertRaisesRegex(ValueError, "ambiguous type"):
                rel.bind({**inverse, "to": "other.Target"})
        # Neither the forward registry split nor the Kotlin-only backport has a paired row.
        for cid in ("minecraft.builtin-registries", "minecraft.forge1201backport.bamboo-block"):
            self.assertNotIn("reverse", self.specs[cid])

    def test_source_table_cannot_mask_another_origin_or_conflicting_target(self):
        spec = {**self.specs["minecraft.atlas-set"], "table": "a.tsv", "from": "a.A", "to": "b.B"}
        for extra in (b"other.C\tb.B", b"a.A\tother.C", b"a.A\tb.B", b"a.A\tb.B\na.A\tother.C"):
            rel = contracts.Relations()
            for item in inventory.inventory([("a.tsv", b"a.A\tb.B"), ("b.tsv", extra)], spec["route"],
                                            {"a.tsv": "type-pairs", "b.tsv": "type-pairs"}):
                rel.observe(item)
            with self.subTest(extra=extra), self.assertRaisesRegex(ValueError, "ambiguous type"):
                rel.bind(spec)

    def test_cross_table_merges_require_all_origins_and_refuse_the_inverse(self):
        for cid, arity in (("minecraft.forge189.baked-model", 4), ("minecraft.mutable-component", 7),
                           ("minecraft.forge1165.jigsaw-placement-placer", 2),
                           ("minecraft.forge1165.dirt-path-block", 2)):
            spec = self.specs[cid]
            self.assertEqual(len(spec["from"]), arity)
            self.assertEqual(spec["operation"], "merge-types")
            route = spec["route"]
            rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
            self.assertEqual(len(rel.bind(spec)), arity)
            for change in ({"from": spec["from"][:-1]}, {"additionalTables": []},
                           {"additionalTables": ["wrong.tsv"]}, {"additionalTables": [spec["table"]]}):
                with self.subTest(cid=cid, change=change), self.assertRaises(ValueError):
                    bad = {**spec, **change}
                    contracts.project(bad, self.edges)
                    rel.bind(bad)
            with self.assertRaises(ValueError):
                contracts.project({**spec, "reverse": self.specs["minecraft.atlas-set"]["reverse"]}, self.edges)

    def test_nested_type_keys_keep_their_own_table_spelling(self):
        for cid, owner, alternate in (
            ("forge.forge1710.gui-config-entries-boolean-entry",
             "cpw.mods.fml.client.config.GuiConfigEntries.BooleanEntry",
             "cpw.mods.fml.client.config.GuiConfigEntries$BooleanEntry"),
            ("forge.forge1710.fml-handshake-message-client-hello",
             "cpw.mods.fml.common.network.handshake.FMLHandshakeMessage.ClientHello",
             "cpw.mods.fml.common.network.handshake.FMLHandshakeMessage$ClientHello"),
            ("minecraft.forge189.particle-spell-witch-factory",
             "net.minecraft.client.particle.EntitySpellParticleFX$WitchFactory",
             "net.minecraft.client.particle.EntitySpellParticleFX.WitchFactory"),
            ("minecraft.forge189.cartesian-product-product-iterator",
             "net.minecraft.util.Cartesian$Product$ProductIterator",
             "net.minecraft.util.Cartesian.Product.ProductIterator"),
        ):
            with self.subTest(contract=cid):
                spec = self.specs[cid]
                self.assertEqual(spec["from"], owner)
                rel, _ = rules.check_backend(ROOT, self.catalog, self.live[spec["route"]])
                self.assertEqual(len(rel.bind(spec)), 1)
                with self.assertRaisesRegex(ValueError, "ambiguous type"):
                    rel.bind({**spec, "from": alternate})

    def test_similar_names_cannot_cross_type_owners(self):
        route = "forge-1.16.5-to-forge-1.18.2"
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
        for left_id, right_id, left_target, right_target in (
            ("world-item-properties", "item-properties",
             "net.minecraft.world.item.Item$Properties", "net.minecraft.client.renderer.item.ItemProperties"),
            ("click-event-action", "hover-event-action",
             "net.minecraft.network.chat.ClickEvent$Action", "net.minecraft.network.chat.HoverEvent$Action"),
            ("layer-light-engine", "level-light-engine",
             "net.minecraft.world.level.lighting.LayerLightEngine", "net.minecraft.world.level.lighting.LevelLightEngine"),
        ):
            with self.subTest(target=left_target):
                left = self.specs["minecraft.forge1165." + left_id]
                right = self.specs["minecraft.forge1165." + right_id]
                self.assertEqual((left["to"], right["to"]), (left_target, right_target))
                for spec, other in ((left, right), (right, left)):
                    self.assertEqual(len(rel.bind(spec)), 1)
                    with self.assertRaisesRegex(ValueError, "ambiguous type"):
                        rel.bind({**spec, "to": other["to"]})

    def test_unresolved_tag_override_has_no_reviewed_projection(self):
        # The registered TSV says Tag, but the later Kotlin class map selects TagKey.
        # Its identity entries for Tag$... also need review before binding nested owners.
        for spec in self.specs.values():
            if spec["route"] == "forge-1.16.5-to-forge-1.18.2":
                sources = spec["from"] if spec["operation"] == "merge-types" else [spec["from"]]
                for source in sources:
                    self.assertNotEqual(source.partition("$")[0], "net.minecraft.tags.ITag", spec["id"])

    def test_forge_key_mapping_requires_mcp_evidence_and_excludes_both_yarn_spellings(self):
        spec = self.specs["minecraft.forge1165.key-mapping"]
        self.assertEqual(spec["from"], "net.minecraft.client.settings.KeyBinding")
        self.assertEqual(spec["to"], "net.minecraft.client.KeyMapping")
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[spec["route"]])
        self.assertEqual(len(rel.bind(spec)), 1)
        for package in ("option", "options"):
            with self.subTest(package=package), self.assertRaisesRegex(ValueError, "ambiguous type"):
                rel.bind({**spec, "from": f"net.minecraft.client.{package}.KeyBinding"})
        for row in contracts.project(spec, self.edges):
            proof = dict.fromkeys(row["requires"], True)
            self.assertEqual(contracts.classify(row, True, proof), "MATCH")
            del proof["source-namespace"]
            self.assertEqual(contracts.classify(row, True, proof), "REJECT")

    def test_backport_choices_do_not_replace_forward_owners(self):
        registry = self.specs["forge.forge1122.registries"]
        self.assertEqual(set(registry["from"]), {
            "net.minecraftforge.fml.common.registry." + name
            for name in ("GameRegistry", "EntityRegistry", "ForgeRegistries")
        })
        _, reverse = contracts.project(registry, self.edges)
        self.assertEqual(reverse["operation"], "reject-ambiguous")
        self.assertNotIn("result", reverse)
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[registry["route"]])
        for cid, forward, backport in (
            ("i-world-info", "net.minecraft.world.storage.IWorldInfo", "net.minecraft.world.storage.IServerWorldInfo"),
            ("render-system", "com.mojang.blaze3d.systems.RenderSystem", "com.mojang.blaze3d.platform.GlStateManager"),
        ):
            with self.subTest(contract=cid):
                spec = self.specs["minecraft.forge1122." + cid]
                self.assertEqual(spec["to"], forward)
                self.assertNotIn("reverse", spec)
                with self.assertRaisesRegex(ValueError, "ambiguous type"):
                    rel.bind({**spec, "to": backport})

    def test_variant_owners_and_mixed_namespace_jigsaw_aliases(self):
        model = self.specs["minecraft.forge1165.block-model-variant"]
        data = self.specs["minecraft.forge1165.blockstate-variant"]
        self.assertEqual(model["to"], "net.minecraft.client.renderer.block.model.Variant")
        self.assertEqual(data["to"], "net.minecraft.data.models.blockstates.Variant")
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[model["route"]])
        with self.assertRaisesRegex(ValueError, "ambiguous type"):
            rel.bind({**model, "to": data["to"]})

        alias = self.specs["minecraft.forge1165.jigsaw-placement-placer"]
        self.assertEqual([Path(row["path"]).name for row in rel.bind(alias)],
                         ["class-renames.tsv", "official-1165-to-1182-classes.tsv"])
        forward, reverse = contracts.project(alias, self.edges)
        proof = dict.fromkeys(forward["requires"], True)
        self.assertEqual(contracts.classify(forward, True, proof), "MATCH")
        self.assertEqual(contracts.classify(reverse, True, proof), "REJECT")
        del proof["source-namespace"]
        self.assertEqual(contracts.classify(forward, True, proof), "REJECT")

    def test_fml_retained_owner_rows_exclude_packages_and_require_loader_proof(self):
        spec = self.specs["forge.forge1710.mod-event-handler"]
        rel = contracts.Relations()
        data = b"# retained\ncommon.Mod.EventHandler\ncommon.event.*\n"
        for item in inventory.inventory([(spec["table"], data)], spec["route"], {spec["table"]: "fml-owners"}):
            rel.observe(item)
        self.assertEqual(list(rel.types), ["cpw.mods.fml.common.Mod.EventHandler"])
        self.assertEqual(rel.bind(spec)[0]["location"], "2")
        with self.assertRaisesRegex(ValueError, "FML owner guard"):
            rel.bind({**spec, "requires": ["resolved-owner", "target-sdk", "type-reference-only"]})
        with self.assertRaisesRegex(ValueError, "Invalid FML owner"):
            list(inventory.records(spec["table"], b"common.*.Mod", "fml-owners"))
        with patch.object(rules, "backend_files", return_value=[
                ("Forge1710To189FmlImports.kt", b'private const val oldPrefix = "other."')]):
            with self.assertRaisesRegex(ValueError, "FML owner relocation drift"):
                rules.check_backend(ROOT, self.catalog, self.live[spec["route"]])

    def test_kotlin_map_is_named_literal_only_and_preserves_source_locations(self):
        row = r'    "a.Old\$Nested" to "b.New\$Nested",'
        source = 'val other = mapOf(\n    "a.Old" to "b.No",\n)\nval names = linkedMapOf(\n' + row + '\n)'
        def read(text):
            return list(inventory.kotlin_type_pairs("Pass.kt", text, "names"))
        self.assertEqual(read(source), [("5", "type-pairs", ["a.Old$Nested", "b.New$Nested"])])
        for invalid in (source + "\n" + source, source.replace("names", "unrelated"), source[:-1],
                        source.replace(row, row + "\n" + row), source.replace(row, '"a.Old" to calculate(),'),
                        source.replace(row, '"a.Old" to "$dynamic.New",'), source.replace(row, "")):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                read(invalid)

    def test_fabric_namespaces_and_pass_boundaries(self):
        first = self.specs["fabric.fabric1201.food-component"]
        second = self.specs["fabric.fabric1211.food-properties"]
        self.assertEqual(first["to"], second["from"])
        self.assertEqual(self.edges[first["route"]]["to"], self.edges[second["route"]]["from"])
        self.assertEqual(second["to"], "net.minecraft.world.food.FoodProperties")
        route = second["route"]
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
        for spec in self.specs.values():
            if spec["route"].startswith("fabric-"):
                self.assertIn("source-namespace", spec["requires"])
                self.assertNotIn("reverse", spec)
        with self.assertRaisesRegex(ValueError, "namespace guard"):
            rel.bind({**second, "requires": ["type-reference-only", "resolved-owner", "target-sdk"]})
        with self.assertRaisesRegex(ValueError, "intermediate Fabric"):
            rel.bind({**second, "from": "net.minecraft.util.Identifier",
                      "to": "net.minecraft.resources.ResourceLocation"})
        self.assertNotIn("net.minecraft.util.Identifier",
                         [s["from"] for s in self.specs.values() if s["route"] == route])
        for a, b in (("1.18.2", "1.19.2"), ("1.19.2", "1.20.1"), ("26.1.2", "26.2")):
            for left, right in ((a, b), (b, a)):
                self.assertNotIn(f"fabric-{left}-to-fabric-{right}", self.edges)

    def test_pending_drift_is_exact_and_cannot_bind_either_answer(self):
        key = "forge-1.18.2-to-forge-1.19.2"
        desc = self.live[key]
        rel, summary = rules.check_backend(ROOT, self.catalog, desc)
        conflicts = summary["pendingTypeConflicts"]
        self.assertEqual(len(conflicts), 1)
        source, targets = next(iter(conflicts.items()))
        for table, target in targets.items():
            with self.assertRaisesRegex(ValueError, "ambiguous type"):
                rel.bind({**self.specs["forge.entity-join-level-event"], "table": table,
                          "from": source, "to": target})
        with self.assertRaisesRegex(ValueError, "type conflict declaration"):
            rules.check_backend(ROOT, self.catalog, {**desc, "pendingTypeConflicts": {}})

    def test_filtered_live_check_also_checks_its_pinned_inverse_without_emitting_it(self):
        spec = self.specs["minecraft.resource-location"]
        with patch.object(rules, "check_snapshot", return_value=2) as check:
            report = rules.review(ROOT, route=spec["route"], snapshots=True)
        self.assertEqual([r["id"] for r in report], [spec["route"]])
        check.assert_called_once()
        _, edge, refs, visit = check.call_args.args
        self.assertEqual(edge, self.dev[spec["reverse"]["route"]])
        self.assertCountEqual(refs, [s["reverse"] for s in self.specs.values() if s["route"] == spec["route"]
                                     and s.get("reverse", {}).get("route") == edge["id"]])
        self.assertIsNone(visit)

    def test_pinned_registry_and_source_must_agree_on_the_same_revision(self):
        ref = self.specs["minecraft.resource-location"]["reverse"]
        edge = self.dev[ref["route"]]
        row = {k: edge[k] for k in ("id", "from", "to", "status")}
        row["rulePacks"] = edge["packs"]
        body = "\n".join(ref["evidence"]).encode()
        files = [(edge["entry"], b"class Developer"), (ref["source"], body)]

        def check(rows, sources=files, binding=ref, pinned=edge):
            with patch.object(rules.subprocess, "check_output", return_value=json.dumps(rows).encode()) as git, \
                    patch.object(rules, "snapshot_files", return_value=sources) as read:
                n = rules.check_snapshot(ROOT, pinned, [binding])
                self.assertEqual(git.call_args.args[0][-1], edge["commit"] + ":" + components.ROUTES)
                read.assert_called_once_with(ROOT, edge["commit"], edge["roots"])
                return n

        self.assertEqual(check([row]), 2)
        for wrong in ([], [row, row], [{**row, "from": "fabric@26.1.2"}],
                      [{**row, "rulePacks": []}], [{**row, "status": "EXPERIMENTAL"}]):
            with self.subTest(wrong=wrong), self.assertRaisesRegex(ValueError, "Snapshot drift"):
                check(wrong)
        for bad in (files[:1], files[1:], files + [("other/" + ref["source"], body)],
                    [files[0], (ref["source"], body + body)], [files[0], (ref["source"], b"stale")]):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                check([row], bad)
        with self.assertRaisesRegex(ValueError, "Unverified"):
            check([row], binding={**ref, "route": "other"})
        with self.assertRaisesRegex(ValueError, "pinned commit"):
            check([row], pinned={**edge, "commit": "HEAD"})

    def test_1181_and_1182_share_a_version_step_but_never_a_contract(self):
        dev = self.dev["forge-1.18.1-to-forge-1.19.2"]
        live = self.specs["forge.entity-join-level-event"]
        edge = self.edges[live["route"]]
        self.assertEqual(dev["to"], edge["to"])
        self.assertNotEqual(dev["from"], edge["from"])
        with self.assertRaisesRegex(ValueError, "Unregistered forward"):
            rules.check_contract_owners([{**live, "route": dev["id"]}], self.live, self.edges)
        inverse = {**dev, "from": dev["to"], "to": dev["from"]}
        ref = {"route": "wrong-sdk", "source": "Reverse.kt", "evidence": ["token"]}
        with self.assertRaisesRegex(ValueError, "reverse endpoints"):
            contracts.project({**live, "reverse": ref}, {**self.edges, "wrong-sdk": inverse})

    def test_sibling_observation_needs_live_pair_entry_and_source_at_one_pin(self):
        edge = self.dev["forge-1.18.1-to-forge-1.19.2"]
        ref, = edge["typeObservations"]
        spec = self.specs[ref["contract"]]
        self.assertEqual(rules.observation_routes(edge, self.specs, self.edges), {spec["route"]})
        for change in ({"typeObservations": [ref, ref]}, {"typeObservations": [{**ref, "contract": "missing"}]},
                       {"typeObservations": [{**ref, "pairEvidence": "other"}]}, {"from": "fabric@1.18.1"},
                       {"from": "forge@1.18.2"}, {"from": "forge@1.16.5"}, {"to": "forge@1.20.1"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                rules.observation_routes({**edge, **change}, self.specs, self.edges)
        with self.assertRaisesRegex(ValueError, "live pair"):
            rules.observation_routes(edge, {spec["id"]: {**spec, "to": "drifted.Target"}}, self.edges)

        row = {k: edge[k] for k in ("id", "from", "to", "status")}
        row["rulePacks"] = edge["packs"]
        entry = (edge["entry"], ref["entryEvidence"].encode())
        pair = (ref["source"], ref["pairEvidence"].encode())
        with patch.object(rules.subprocess, "check_output", return_value=json.dumps([row]).encode()), \
                patch.object(rules, "snapshot_files") as read:
            read.return_value = [entry, pair]
            self.assertEqual(rules.check_snapshot(ROOT, edge, []), 2)
            for files in ([entry], [(edge["entry"], b"other pass"), pair],
                          [entry, (ref["source"], b"other pair")], [entry, pair, ("other/" + pair[0], pair[1])]):
                read.return_value = files
                with self.assertRaisesRegex(ValueError, "unverified snapshot observation"):
                    rules.check_snapshot(ROOT, edge, [])


if __name__ == "__main__":
    unittest.main()
